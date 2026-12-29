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
package org.eclipse.emf.emfstore.internal.client.model.impl;

import java.io.IOException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESProjectWatch;
import org.eclipse.emf.emfstore.client.ESServerChangeListener;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceBinding;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.Usersession;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ProjectEventStream;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidProjectIdException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SessionTimedOutException;
import org.eclipse.emf.emfstore.internal.server.exceptions.UnknownSessionException;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.server.exceptions.ESAccessDeniedException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * Learns from the server that a project changed there. It listens to the server's events. It also asks for the newest
 * version whenever it has connected, because it may have missed events, and now and then, which keeps the session alive
 * and works with servers and networks that don't let events through.
 * <p>
 * It uses the session of the project. If the server doesn't know that session any more, for example because it was
 * restarted, the watch signs in again if it can do so without asking the user.
 * </p>
 */
final class ProjectWatch implements ESProjectWatch {

	/** System property: how often to ask the server for the newest version, in milliseconds. */
	static final String POLL_PROPERTY = "emfstore.watch.pollInterval"; //$NON-NLS-1$
	private static final long POLL_DEFAULT_MS = TimeUnit.MINUTES.toMillis(5);
	private static final long FIRST_RETRY_MS = 1000;
	private static final long LAST_RETRY_MS = TimeUnit.MINUTES.toMillis(1);
	/** How often to look whether the user has signed in. That costs no call. */
	private static final long SESSION_CHECK_MS = 2000;

	private final WatchedProject project;
	private final long pollInterval;
	/** Held while the listener is called, so that it hears one thing at a time. */
	private final Object delivery = new Object();

	private ProjectEventStream stream;
	private boolean connected;
	private boolean closed;
	private long lastAsked;
	private News news;

	/** A version on the server. */
	private record News(PrimaryVersionSpec version, String author, PrimaryVersionSpec baseWhenAsked) {
	}

	ProjectWatch(ProjectSpaceBase projectSpace, ESServerChangeListener listener) {
		this(new LocalProject(projectSpace, listener));
	}

	ProjectWatch(WatchedProject project) {
		this.project = project;
		pollInterval = Math.max(1, Long.getLong(POLL_PROPERTY, POLL_DEFAULT_MS));
		lastAsked = System.nanoTime();
	}

	void start() {
		final Thread thread = new Thread(this::run, "EMFStore project watch"); //$NON-NLS-1$
		thread.setDaemon(true);
		thread.start();
	}

	/**
	 * {@inheritDoc}
	 */
	public synchronized boolean isConnected() {
		return connected && !closed;
	}

	/**
	 * {@inheritDoc}
	 */
	public void close() {
		final ProjectEventStream current;
		synchronized (this) {
			closed = true;
			current = stream;
			notifyAll();
		}
		project.closed(this);
		if (current != null) {
			current.close();
		}
	}

	private synchronized boolean isClosed() {
		return closed;
	}

	private void run() {
		long retry = FIRST_RETRY_MS;
		while (!isClosed()) {
			long pause;
			final SessionId session = getSession();
			if (session == null) {
				pause = SESSION_CHECK_MS;
				retry = FIRST_RETRY_MS;
			} else {
				try {
					if (listen(session)) {
						retry = FIRST_RETRY_MS;
					}
					pause = jitter(retry);
				} catch (final UnknownSessionException | SessionTimedOutException ex) {
					project.signInAgain(session);
					pause = jitter(retry);
				} catch (final ProjectEventStream.NotOfferedException ex) {
					pause = pollInterval;
				} catch (final ESException | IOException ex) {
					// the server can't be reached, or refuses; the next attempt may do better
					pause = jitter(retry);
				} catch (final RuntimeException ex) {
					// SUPPRESS CHECKSTYLE IllegalCatch: the watch must go on
					logUnlessClosed(ex);
					pause = jitter(retry);
				}
				retry = Math.min(LAST_RETRY_MS, 2 * retry);
			}
			pause(pause);
		}
	}

	private void logUnlessClosed(RuntimeException ex) {
		if (!isClosed()) {
			WorkspaceUtil.logException("Watching a project failed", ex); //$NON-NLS-1$
		}
	}

	/* clients that lost the same server don't all come back at the same moment */
	private static long jitter(long time) {
		return time / 2 + ThreadLocalRandom.current().nextLong(time / 2 + 1);
	}

	/** Waits, and asks for the newest version when it is time to. */
	private void pause(long time) {
		final long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(time);
		while (true) {
			askIfDue();
			final long left = Math.min(TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()), untilDue());
			synchronized (this) {
				if (closed || end - System.nanoTime() <= 0) {
					return;
				}
				try {
					wait(Math.max(1, left));
				} catch (final InterruptedException ex) {
					Thread.currentThread().interrupt();
					closed = true;
				}
			}
		}
	}

	private long untilDue() {
		return pollInterval - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastAsked);
	}

	private void askIfDue() {
		if (untilDue() > 0 || isClosed()) {
			return;
		}
		lastAsked = System.nanoTime();
		final SessionId session = getSession();
		if (session == null) {
			return;
		}
		try {
			try {
				ask(session);
			} catch (final UnknownSessionException | SessionTimedOutException ex) {
				project.signInAgain(session);
				final SessionId next = getSession();
				if (next != null) {
					ask(next);
				}
			}
		} catch (final ESException ex) {
			// the next time may do better
			return;
		} catch (final RuntimeException ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: the watch must go on
			logUnlessClosed(ex);
		}
	}

	private SessionId getSession() {
		return project.getBaseVersion() == null ? null : project.getSession();
	}

	private ConnectionManager getConnectionManager() {
		return project.getConnectionManager();
	}

	private void ask(SessionId session) throws ESException {
		lastAsked = System.nanoTime();
		final PrimaryVersionSpec base = ModelUtil.clone(project.getBaseVersion());
		try {
			final PrimaryVersionSpec head = getConnectionManager().resolveVersionSpec(session,
				project.getProjectId(), Versions.createHEAD(base));
			learned(new News(head, null, base));
			project.contact();
		} catch (final InvalidProjectIdException ex) {
			deleted();
		}
	}

	/*
	 * The roles in a project go before its deletion is announced, so the server may refuse the question for a project that
	 * is being deleted. The stream then still brings the event. If only the right is gone, the server ends the stream.
	 */
	private boolean askUnlessRefused(SessionId session) throws ESException {
		try {
			ask(session);
			return true;
		} catch (final UnknownSessionException | SessionTimedOutException ex) {
			throw ex;
		} catch (final ESAccessDeniedException ex) {
			return false;
		}
	}

	/* returns whether the connection lasted */
	private boolean listen(SessionId session) throws ESException, IOException {
		boolean lasted = false;
		final ProjectEventStream opened = getConnectionManager().openEvents(session, project.getProjectId());
		try {
			synchronized (this) {
				if (closed) {
					return false;
				}
				stream = opened;
				connected = true;
			}
			final boolean refused = !askUnlessRefused(session);
			boolean first = true;
			for (ProjectEventStream.Event event = opened.next(); event != null; event = opened.next()) {
				// the first sign of life comes at once
				lasted = !first;
				first = false;
				if (event.kind() == ProjectEventStream.Kind.DELETED) {
					deleted();
				} else if (event.kind() == ProjectEventStream.Kind.VERSION
					&& project.getBaseVersion().getBranch().equals(event.branch())) {
					learned(new News(Versions.createPRIMARY(event.branch(), event.version()), event.author(), null));
				}
				if (isClosed()) {
					return lasted;
				}
				if (!refused) {
					project.contact();
				}
				askIfDue();
			}
			return lasted;
		} catch (final IOException ex) {
			if (lasted) {
				return true;
			}
			throw ex;
		} finally {
			synchronized (this) {
				connected = false;
				stream = null;
			}
			opened.close();
		}
	}

	private void learned(News learned) {
		synchronized (this) {
			news = learned;
		}
		deliver();
	}

	/**
	 * Reports the latest news, unless the project is being committed or updated: that may be where the version comes
	 * from, or bring it in. The project calls this again when it has finished.
	 */
	void deliver() {
		synchronized (delivery) {
			final PrimaryVersionSpec base = project.getBaseVersion();
			final News current;
			synchronized (this) {
				if (closed || news == null || project.isServerActionRunning() || base == null) {
					return;
				}
				current = news;
				news = null;
			}
			if (isNewFor(base, current)) {
				project.newVersion(current.version(), current.author());
			}
		}
	}

	private boolean isNewFor(PrimaryVersionSpec base, News current) {
		if (current.version().getIdentifier() > base.getIdentifier()) {
			return true;
		}
		// an older head means that the project was restored from a backup; an event may just be late
		return base.equals(current.baseWhenAsked()) && !project.isSame(current.version(), base);
	}

	/** The project was committed or updated. Reports what came in meanwhile, on another thread than the caller's. */
	void serverActionEnded() {
		synchronized (this) {
			if (closed || news == null) {
				return;
			}
		}
		final Thread thread = new Thread(this::deliver, "EMFStore project news"); //$NON-NLS-1$
		thread.setDaemon(true);
		thread.start();
	}

	private void deleted() {
		if (isClosed()) {
			return;
		}
		close();
		synchronized (delivery) {
			project.deleted();
		}
	}

	/** A project of the workspace, which uses the session of the user. */
	private static final class LocalProject implements WatchedProject {

		private final ProjectSpaceBase projectSpace;
		private final ESWorkspaceProviderImpl provider;
		private final ESServerChangeListener listener;
		/** A session that the server refuses and that could not be replaced. */
		private String refusedSession;
		private PrimaryVersionSpec reported;

		LocalProject(ProjectSpaceBase projectSpace, ESServerChangeListener listener) {
			this.projectSpace = projectSpace;
			this.listener = listener;
			provider = projectSpace.getWorkspaceProvider();
		}

		public ConnectionManager getConnectionManager() {
			return provider.getConnectionManager();
		}

		public ProjectId getProjectId() {
			return projectSpace.getProjectId();
		}

		public PrimaryVersionSpec getBaseVersion() {
			return projectSpace.getBaseVersion();
		}

		public SessionId getSession() {
			final Usersession usersession = projectSpace.getUsersession();
			final SessionId session = usersession == null ? null : usersession.getSessionId();
			return session != null && !session.getId().equals(refusedSession)
				&& getConnectionManager().isLoggedIn(session) ? session : null;
		}

		/* one attempt for each lost session, so that a changed password doesn't lock the user out */
		public void signInAgain(SessionId lost) {
			final Usersession usersession = projectSpace.getUsersession();
			if (usersession == null || usersession.getSessionId() == null
				|| !lost.getId().equals(usersession.getSessionId().getId())) {
				// somebody has signed in or out meanwhile
				return;
			}
			if (usersession.getUsername() == null || usersession.getPassword() == null) {
				refusedSession = lost.getId();
				return;
			}
			final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(provider);
			try {
				usersession.logIn();
			} catch (final ESAccessDeniedException ex) {
				refusedSession = lost.getId();
			} catch (final ESException ex) {
				// the server can't be reached; the next attempt may do better
				return;
			} finally {
				binding.close();
			}
		}

		@Override
		public boolean isServerActionRunning() {
			return projectSpace.isServerActionRunning();
		}

		public void newVersion(PrimaryVersionSpec version, String author) {
			if (version.equals(reported)) {
				return;
			}
			reported = version;
			tell(project -> listener.newVersion(project, version.toAPI(), author));
		}

		public void deleted() {
			tell(listener::projectDeleted);
		}

		@Override
		public void closed(ProjectWatch watch) {
			projectSpace.removeWatch(watch);
		}

		private void tell(Consumer<ESLocalProject> event) {
			final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(provider);
			try {
				event.accept(projectSpace.toAPI());
			} catch (final RuntimeException ex) {
				// SUPPRESS CHECKSTYLE IllegalCatch: code of the application
				WorkspaceUtil.logException("A listener for changes on the server failed", ex); //$NON-NLS-1$
			} finally {
				binding.close();
			}
		}
	}
}
