/*******************************************************************************
 * Copyright (c) 2026 Contributors to this EMFStore fork.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors: see the git history
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server.connection.http;

import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.authentication.ACUserContainer;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.impl.api.ESSessionIdImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.ESSessionId;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;

/**
 * Tells connected clients about new versions of a project and about its deletion, as server-sent events. An event only
 * names the version: a client fetches the changes with an ordinary call, which checks what the user may read. So a lost
 * event does no harm, and a newer version replaces an older one that a slow client has not received yet.
 * <p>
 * An open stream holds no thread. One thread checks the access of the clients and starts the writes, which go on
 * without it.
 * </p>
 */
public final class ProjectEvents {

	/** The last part of the path of a stream, after the name of the interface. */
	public static final String PATH = "events"; //$NON-NLS-1$
	/** The query parameter with the id of the project. */
	public static final String PROJECT = "project"; //$NON-NLS-1$
	/** The event that names a new version. */
	public static final String VERSION_EVENT = "version"; //$NON-NLS-1$
	/** The event that says that the project was deleted. */
	public static final String DELETED_EVENT = "deleted"; //$NON-NLS-1$
	/** The field of a version event with the number of the version. */
	public static final String VERSION = "version"; //$NON-NLS-1$
	/** The field of a version event with the name of the branch. */
	public static final String BRANCH = "branch"; //$NON-NLS-1$
	/** The field of a version event with the name of the user who made the version. */
	public static final String AUTHOR = "author"; //$NON-NLS-1$

	private static final ProjectEvents INSTANCE = new ProjectEvents();
	private static final String COMMENT = ":\n\n"; //$NON-NLS-1$

	private final List<Stream> streams = new CopyOnWriteArrayList<Stream>();
	/** The ids of projects that are being deleted. */
	private final Set<String> deleting = ConcurrentHashMap.newKeySet();
	private ScheduledExecutorService executor;
	private AccessControl accessControl;

	private ProjectEvents() {
	}

	/**
	 * @return the only instance
	 */
	public static ProjectEvents getInstance() {
		return INSTANCE;
	}

	/**
	 * Begins to accept clients.
	 *
	 * @param newAccessControl decides who may read a project
	 */
	synchronized void start(AccessControl newAccessControl) {
		stop();
		accessControl = newAccessControl;
		executor = Executors.newSingleThreadScheduledExecutor(task -> {
			final Thread thread = new Thread(task, "emfstore-events"); //$NON-NLS-1$
			thread.setDaemon(true);
			return thread;
		});
		final long heartbeat = ServerConfiguration.getEventHeartbeat();
		executor.scheduleWithFixedDelay(() -> forEach(null, Stream::beat), heartbeat, heartbeat, TimeUnit.MILLISECONDS);
		newAccessControl.getLoginService().addLogoutListener(this::sessionEnded);
	}

	/**
	 * Ends all streams. Doesn't wait for the clients.
	 */
	synchronized void stop() {
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
		for (final Stream stream : streams) {
			stream.end();
		}
		accessControl = null;
		deleting.clear();
	}

	/**
	 * @return how many clients are connected
	 */
	public int getCount() {
		return streams.size();
	}

	/**
	 * Announces a stored version. Returns at once.
	 *
	 * @param projectId the project
	 * @param version the new version
	 * @param author the name of the user who made it
	 */
	public void versionCreated(ProjectId projectId, PrimaryVersionSpec version, String author) {
		final String event = "event: " + VERSION_EVENT + "\ndata: " + VERSION + '=' + version.getIdentifier() + '&' //$NON-NLS-1$ //$NON-NLS-2$
			+ BRANCH + '=' + encode(version.getBranch()) + '&' + AUTHOR + '=' + encode(author) + "\n\n"; //$NON-NLS-1$
		final String branch = version.getBranch();
		submit(projectId.getId(), stream -> {
			if (stream.checkAccess()) {
				stream.offer(branch, event);
			}
		});
	}

	/**
	 * A project is about to be deleted. Its roles go before {@link #projectDeleted} announces it, and until then that must
	 * not end the streams of those who could read it. Call {@link #projectDeleted} or {@link #projectKept} afterwards.
	 *
	 * @param projectId the project
	 */
	public void projectDeleting(ProjectId projectId) {
		deleting.add(projectId.getId());
	}

	/**
	 * A project could not be deleted.
	 *
	 * @param projectId the project
	 */
	public void projectKept(ProjectId projectId) {
		deleting.remove(projectId.getId());
	}

	/**
	 * Announces that a project is gone, and ends its streams. Returns at once.
	 *
	 * @param projectId the project
	 */
	public void projectDeleted(ProjectId projectId) {
		final String event = "event: " + DELETED_EVENT + "\ndata:\n\n"; //$NON-NLS-1$ //$NON-NLS-2$
		submit(projectId.getId(), stream -> {
			// who could read the project may know, although its roles are gone with it
			stream.offer(null, event);
			stream.end();
		});
		// after the event, on the thread that checks the streams
		if (!submit(() -> projectKept(projectId))) {
			projectKept(projectId);
		}
	}

	private void sessionEnded(ESSessionId ended) {
		final String id = ESSessionIdImpl.class.cast(ended).toInternalAPI().getId();
		submit(null, stream -> {
			if (stream.sessionId.getId().equals(id)) {
				stream.end();
			}
		});
	}

	private void submit(String projectId, java.util.function.Consumer<Stream> action) {
		if (!streams.isEmpty()) {
			submit(() -> forEach(projectId, action));
		}
	}

	private synchronized boolean submit(Runnable task) {
		if (executor == null) {
			return false;
		}
		try {
			executor.execute(task);
			return true;
		} catch (final RejectedExecutionException ex) {
			// the server is stopping
			return false;
		}
	}

	private void forEach(String projectId, java.util.function.Consumer<Stream> action) {
		for (final Stream stream : streams) {
			if (projectId == null || projectId.equals(stream.projectId.getId())) {
				try {
					action.accept(stream);
				} catch (final RuntimeException ex) {
					// SUPPRESS CHECKSTYLE IllegalCatch: one client must not cost the others their events
					ModelUtil.logException("Could not send an event to a client", ex); //$NON-NLS-1$
					stream.end();
				}
			}
		}
	}

	/**
	 * Answers a request for a stream.
	 *
	 * @param request the request
	 * @param response its response
	 * @param callback ends the request
	 * @param sessionId the session, already checked
	 */
	void open(Request request, Response response, Callback callback, SessionId sessionId) {
		open(request, response, callback, sessionId, Request.extractQueryParameters(request).getValue(PROJECT));
	}

	/**
	 * Answers a request with events, until the client leaves or the project goes.
	 *
	 * @param request the request
	 * @param response the answer
	 * @param callback called when the answer ends
	 * @param sessionId the session of the client, which has to be valid
	 * @param project the id of the project
	 */
	public void open(Request request, Response response, Callback callback, SessionId sessionId, String project) {
		final AccessControl access;
		synchronized (this) {
			access = accessControl;
		}
		final int maximum = ServerConfiguration.getMaxEventStreams();
		if (access == null) {
			refuseWhileStopping(request, response, callback);
			return;
		}
		if (maximum == 0) {
			Response.writeError(request, response, callback, HttpStatus.NOT_FOUND_404, "No events"); //$NON-NLS-1$
			return;
		}
		if (project == null || project.isEmpty()) {
			Response.writeError(request, response, callback, HttpStatus.BAD_REQUEST_400, "No project"); //$NON-NLS-1$
			return;
		}
		final ProjectId projectId = ModelFactory.eINSTANCE.createProjectId();
		projectId.setId(project);
		final Stream stream = new Stream(access, sessionId, projectId, response, callback);
		if (!stream.mayRead()) {
			Response.writeError(request, response, callback, HttpStatus.FORBIDDEN_403);
			return;
		}
		final boolean accepted;
		synchronized (this) {
			accepted = executor != null && streams.size() < maximum;
			if (accepted) {
				// before the answer begins: the client asks for the newest version when it does, and hears of later ones
				streams.add(stream);
			}
		}
		if (!accepted) {
			response.getHeaders().put(HttpHeader.RETRY_AFTER, 60);
			Response.writeError(request, response, callback, HttpStatus.SERVICE_UNAVAILABLE_503,
				"Too many clients wait for events"); //$NON-NLS-1$
			return;
		}
		request.addFailureListener(stream::failed);
		response.setStatus(HttpStatus.OK_200);
		response.getHeaders().put(HttpHeader.CONTENT_TYPE, "text/event-stream; charset=utf-8"); //$NON-NLS-1$
		response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store"); //$NON-NLS-1$
		// a common proxy collects answers otherwise
		response.getHeaders().put("X-Accel-Buffering", "no"); //$NON-NLS-1$ //$NON-NLS-2$
		stream.beat();
	}

	/**
	 * Answers a request for a stream while the server stops or starts. Not with 404: a client takes that for a server
	 * without events, and then asks only every few minutes.
	 *
	 * @param request the request
	 * @param response its response
	 * @param callback ends the request
	 */
	static void refuseWhileStopping(Request request, Response response, Callback callback) {
		Response.writeError(request, response, callback, HttpStatus.SERVICE_UNAVAILABLE_503, "The server is stopping"); //$NON-NLS-1$
	}

	private static String encode(String text) {
		return text == null ? "" : URLEncoder.encode(text, StandardCharsets.UTF_8); //$NON-NLS-1$
	}

	/** One client that waits for events of one project. */
	private final class Stream implements Callback {

		private final AccessControl access;
		private final SessionId sessionId;
		private final ProjectId projectId;
		private final Response response;
		private final Callback callback;
		/** What the client has not received, by branch. */
		private final Map<String, String> waiting = new LinkedHashMap<String, String>();
		private boolean writing;
		private boolean stuck;
		private boolean ending;
		private boolean ended;

		Stream(AccessControl access, SessionId sessionId, ProjectId projectId, Response response, Callback callback) {
			this.access = access;
			this.sessionId = sessionId;
			this.projectId = projectId;
			this.response = response;
			this.callback = callback;
		}

		/* a waiting client is no active user, so this doesn't prolong the session */
		boolean mayRead() {
			ACUserContainer.setCountsAsActivity(false);
			try {
				access.getAuthorizationService().checkReadAccess(sessionId.toAPI(), projectId.toAPI(), null);
				return true;
			} catch (final ESException ex) {
				return false;
			} finally {
				ACUserContainer.setCountsAsActivity(true);
			}
		}

		boolean checkAccess() {
			// in this order: a project is marked before its roles go
			if (mayRead() || deleting.contains(projectId.getId())) {
				return true;
			}
			end();
			return false;
		}

		void beat() {
			if (!checkAccess()) {
				return;
			}
			final boolean abort;
			synchronized (this) {
				// the client has not taken the last event for a whole interval
				abort = writing && stuck;
				stuck = writing;
			}
			if (abort) {
				failed(new java.io.IOException("The client does not read its events")); //$NON-NLS-1$
			} else {
				write(true);
			}
		}

		void offer(String branch, String event) {
			synchronized (this) {
				if (ending) {
					return;
				}
				waiting.put(branch, event);
			}
			write(false);
		}

		/** Lets the client have what is waiting for it, and then ends its stream. */
		void end() {
			streams.remove(this);
			synchronized (this) {
				ending = true;
			}
			write(false);
		}

		private void write(boolean heartbeat) {
			final String text;
			final boolean last;
			synchronized (this) {
				if (writing || ended || waiting.isEmpty() && !heartbeat && !ending) {
					return;
				}
				text = waiting.isEmpty() ? ending ? "" : COMMENT : String.join("", waiting.values()); //$NON-NLS-1$ //$NON-NLS-2$
				waiting.clear();
				last = ending;
				ended = last;
				writing = true;
			}
			final ByteBuffer bytes = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
			response.write(last, bytes, last ? callback : this);
		}

		@Override
		public void succeeded() {
			synchronized (this) {
				writing = false;
				stuck = false;
			}
			write(false);
		}

		@Override
		public void failed(Throwable failure) {
			streams.remove(this);
			synchronized (this) {
				if (ended) {
					return;
				}
				ended = true;
			}
			callback.failed(failure);
		}
	}
}
