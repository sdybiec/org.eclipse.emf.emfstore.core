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
package org.eclipse.emf.emfstore.internal.server.web;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.InvocationTargetException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPOutputStream;
import java.util.concurrent.Semaphore;

import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.admin.ServerCalls;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.connection.http.HttpEndpoint;
import org.eclipse.emf.emfstore.internal.server.connection.http.HttpWebServer;
import org.eclipse.emf.emfstore.internal.server.connection.http.ProjectEvents;
import org.eclipse.emf.emfstore.internal.server.core.subinterfaces.LeaseSubInterfaceImpl;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidProjectIdException;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidVersionSpecException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SessionTimedOutException;
import org.eclipse.emf.emfstore.internal.server.exceptions.UnknownSessionException;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLease;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict;
import org.eclipse.emf.emfstore.internal.server.model.AuthenticationInformation;
import org.eclipse.emf.emfstore.internal.server.model.ClientVersionInfo;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.ProjectInfo;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.LogMessage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.internal.server.web.WebVersion.InvalidEditException;
import org.eclipse.emf.emfstore.internal.server.web.WebVersion.OtherModelException;
import org.eclipse.emf.emfstore.server.exceptions.ESAccessDeniedException;
import org.eclipse.emf.emfstore.server.exceptions.ESDifferentBaseVersionException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESHistoryTrimmedException;
import org.eclipse.emf.emfstore.server.exceptions.ESLockTimeoutException;
import org.eclipse.emf.emfstore.server.exceptions.ESServerMaintenanceException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.Fields;
import org.eclipse.jetty.util.thread.QueuedThreadPool;

/**
 * Lets programs in a browser read and edit projects: over HTTPS, as JSON, on a port of its own. It only runs if that port is set.
 * Users, rights, sessions and the counting of calls are those of EMFStore's own protocol, whose server methods it calls.
 * <p>
 * docs/web-clients.md describes the requests.
 */
public final class WebServer {

	private static final String PREFIX = "/web/v1/"; //$NON-NLS-1$
	private static final String BEARER = "Bearer "; //$NON-NLS-1$
	private static final String ERROR = "error"; //$NON-NLS-1$
	private static final String VERSION = "version"; //$NON-NLS-1$
	private static final String CHECKSUM = "checksum"; //$NON-NLS-1$
	private static final String GZIP = "gzip"; //$NON-NLS-1$
	private static final int MAX_THREADS = 50;
	private static final int MAX_BODY = 64 * 1024;
	private static final int MAX_COMMIT = 32 * 1024 * 1024;
	/** How many commits may run or wait for others. The rest of the threads is for everything else. */
	private static final int MAX_COMMITS = MAX_THREADS / 2;
	/** How often a commit is merged again because its lease ran out and others were faster. */
	private static final int MAX_ATTEMPTS = 10;

	private final HttpEndpoint emfStore;
	private final List<String> origins;
	private final AccessControl accessControl;
	private final ProjectLeaseManager leases;
	private final Semaphore commits = new Semaphore(MAX_COMMITS);
	private Server server;
	private int port;

	private WebServer(HttpEndpoint emfStore, AccessControl accessControl, ProjectLeaseManager leases) {
		this.emfStore = emfStore;
		this.accessControl = accessControl;
		this.leases = leases;
		origins = Arrays.stream(ServerConfiguration.getAdminSetting(ServerConfiguration.WEB_ORIGINS, "").split(",")) //$NON-NLS-1$ //$NON-NLS-2$
			.map(String::trim).filter(origin -> !origin.isEmpty()).toList();
	}

	/**
	 * Starts the interface if its port is set.
	 *
	 * @param emfStore the server's methods
	 * @param accessControl who may do what
	 * @param leases the leases of the projects
	 * @return the interface, or <code>null</code> if it doesn't run
	 */
	public static WebServer start(HttpEndpoint emfStore, AccessControl accessControl, ProjectLeaseManager leases) {
		final String configured = ServerConfiguration.getAdminSetting(ServerConfiguration.WEB_PORT, null);
		if (configured == null) {
			return null;
		}
		final WebServer result = new WebServer(emfStore, accessControl, leases);
		// BEGIN SUPRESS CATCH EXCEPTION
		try {
			result.start(Integer.parseInt(configured));
			return result;
		} catch (final Exception ex) {
			// END SUPRESS CATCH EXCEPTION
			ModelUtil.logException("The interface for web clients did not start on port " + configured //$NON-NLS-1$
				+ ". The server runs without it.", ex); //$NON-NLS-1$
			result.stop();
			return null;
		}
	}

	// BEGIN SUPRESS CATCH EXCEPTION
	private void start(int requestedPort) throws Exception {
		final String address = ServerConfiguration.getAdminSetting(ServerConfiguration.WEB_ADDRESS,
			ServerConfiguration.WEB_ADDRESS_DEFAULT);
		final QueuedThreadPool threads = new QueuedThreadPool(MAX_THREADS);
		threads.setName("emfstore-web"); //$NON-NLS-1$
		server = new Server(threads);
		final ServerConnector connector = HttpWebServer.createBrowserConnector(server);
		connector.setHost(address);
		connector.setPort(requestedPort);
		server.addConnector(connector);
		server.setHandler(new RequestHandler());
		server.start();
		port = connector.getLocalPort();
		ModelUtil.logInfo("Interface for web clients listening on " + address + ':' + port); //$NON-NLS-1$
	}
	// END SUPRESS CATCH EXCEPTION

	/**
	 * Stops the interface.
	 */
	public void stop() {
		// BEGIN SUPRESS CATCH EXCEPTION
		try {
			if (server != null) {
				server.stop();
			}
		} catch (final Exception ex) {
			// END SUPRESS CATCH EXCEPTION
			ModelUtil.logException("Stopping the interface for web clients failed", ex); //$NON-NLS-1$
		}
	}

	/**
	 * Uses the certificate that the key store has now.
	 *
	 * @throws ESException if that fails
	 */
	public void reloadCertificate() throws ESException {
		HttpWebServer.reloadCertificate(server);
	}

	/**
	 * @return the port the interface listens on
	 */
	public int getPort() {
		return port;
	}

	/** An answer that is no result. */
	private static final class Refusal extends Exception {
		private static final long serialVersionUID = 1L;
		private final int status;

		Refusal(int status, String message) {
			super(message);
			this.status = status;
		}
	}

	/** Writes an answer's body. */
	private interface Body {
		void write(Writer out) throws IOException;
	}

	private final class RequestHandler extends Handler.Abstract {

		@Override
		public boolean handle(Request request, Response response, Callback callback) throws Exception {
			response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store"); //$NON-NLS-1$
			response.getHeaders().put("X-Content-Type-Options", "nosniff"); //$NON-NLS-1$ //$NON-NLS-2$
			allowOrigin(request, response);
			final String path = Request.getPathInContext(request);
			if ("OPTIONS".equals(request.getMethod())) { //$NON-NLS-1$
				// a browser asks this way whether a page of another site may send the actual request
				response.setStatus(HttpStatus.NO_CONTENT_204);
				callback.succeeded();
				return true;
			}
			// BEGIN SUPRESS CATCH EXCEPTION
			try {
				if (!path.startsWith(PREFIX)) {
					throw new Refusal(HttpStatus.NOT_FOUND_404, "No such path."); //$NON-NLS-1$
				}
				final String[] parts = path.substring(PREFIX.length()).split("/"); //$NON-NLS-1$
				if (parts.length == 1 && "login".equals(parts[0])) { //$NON-NLS-1$
					requireMethod(request, "POST"); //$NON-NLS-1$
					send(request, response, callback, HttpStatus.OK_200, text(logIn(request)));
					return true;
				}
				if (parts.length == 3 && "projects".equals(parts[0]) && ("commits".equals(parts[2]) //$NON-NLS-1$ //$NON-NLS-2$
					|| "merges".equals(parts[2]) //$NON-NLS-1$
					|| "changes".equals(parts[2]) && "POST".equals(request.getMethod()))) { //$NON-NLS-1$ //$NON-NLS-2$
					requireMethod(request, "POST"); //$NON-NLS-1$
					// before the body is read
					final SessionId editor = getSession(request);
					final Map<String, Object> sent = readJson(request, MAX_COMMIT);
					final ProjectId projectId = projectId(parts[1]);
					send(request, response, callback, HttpStatus.OK_200,
						"commits".equals(parts[2]) ? commit(editor, projectId, sent) //$NON-NLS-1$
							: "merges".equals(parts[2]) ? merge(editor, projectId, sent) //$NON-NLS-1$
								: readChanges(editor, projectId, sent));
					return true;
				}
				requireMethod(request, "GET"); //$NON-NLS-1$
				final SessionId session = getSession(request);
				if (parts.length == 3 && "events".equals(parts[2]) && "projects".equals(parts[0])) { //$NON-NLS-1$ //$NON-NLS-2$
					ProjectEvents.getInstance().open(request, response, callback, session,
						URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
					return true;
				}
				send(request, response, callback, HttpStatus.OK_200, read(parts, session, request));
			} catch (final Refusal ex) {
				refuse(request, response, callback, ex.status, ex.getMessage());
			} catch (final OtherModelException ex) {
				refuse(request, response, callback, HttpStatus.UNPROCESSABLE_ENTITY_422, ex.getMessage());
			} catch (final InvalidEditException ex) {
				refuse(request, response, callback, HttpStatus.BAD_REQUEST_400, ex.getMessage());
			} catch (final ESException ex) {
				refuse(request, response, callback, getStatus(ex), ex.getMessage());
			} catch (final Exception ex) {
				// END SUPRESS CATCH EXCEPTION
				ModelUtil.logException("Web client: " + path + " failed", ex); //$NON-NLS-1$ //$NON-NLS-2$
				refuse(request, response, callback, HttpStatus.INTERNAL_SERVER_ERROR_500,
					"The server could not answer. Its log says why."); //$NON-NLS-1$
			}
			return true;
		}
	}

	private Body read(String[] parts, SessionId session, Request request) throws Exception {
		if (parts.length == 1 && "projects".equals(parts[0])) { //$NON-NLS-1$
			return text(listProjects(session));
		} else if (parts.length == 3 && "projects".equals(parts[0])) { //$NON-NLS-1$
			final ProjectId projectId = projectId(parts[1]);
			switch (parts[2]) {
			case "metamodel": //$NON-NLS-1$
				return readMetamodel(session, projectId);
			case "model": //$NON-NLS-1$
				return readModel(session, projectId);
			case "version": //$NON-NLS-1$
				final PrimaryVersionSpec head = getHead(session, projectId);
				return text(Json.object("version", head.getIdentifier(), //$NON-NLS-1$
					"checksum", String.valueOf(head.getProjectStateChecksum()))); //$NON-NLS-1$
			case "changes": //$NON-NLS-1$
				return readChanges(session, projectId, Request.extractQueryParameters(request));
			default:
				break;
			}
		}
		throw new Refusal(HttpStatus.NOT_FOUND_404, "No such path."); //$NON-NLS-1$
	}

	private static ProjectId projectId(String part) {
		final ProjectId projectId = ModelFactory.eINSTANCE.createProjectId();
		projectId.setId(URLDecoder.decode(part, StandardCharsets.UTF_8));
		return projectId;
	}

	private static Map<String, Object> readJson(Request request, int limit) throws IOException, Refusal {
		final String type = request.getHeaders().get(HttpHeader.CONTENT_TYPE);
		if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) { //$NON-NLS-1$
			throw new Refusal(HttpStatus.UNSUPPORTED_MEDIA_TYPE_415, "Send application/json."); //$NON-NLS-1$
		}
		final byte[] sent;
		try (InputStream in = Content.Source.asInputStream(request)) {
			sent = in.readNBytes(limit + 1);
			if (sent.length > limit) {
				skipRest(in);
				throw new Refusal(HttpStatus.PAYLOAD_TOO_LARGE_413, "The request is too large."); //$NON-NLS-1$
			}
		}
		try {
			return Json.parseObject(new String(sent, StandardCharsets.UTF_8));
		} catch (final IllegalArgumentException ex) {
			throw new Refusal(HttpStatus.BAD_REQUEST_400, ex.getMessage());
		}
	}

	// ---- who asks

	private void allowOrigin(Request request, Response response) {
		if (origins.isEmpty()) {
			return;
		}
		// the answer differs by this header, which a cache has to know
		response.getHeaders().put(HttpHeader.VARY, "Origin"); //$NON-NLS-1$
		final String origin = request.getHeaders().get(HttpHeader.ORIGIN);
		if (origin != null && origins.contains(origin)) {
			response.getHeaders().put(HttpHeader.ACCESS_CONTROL_ALLOW_ORIGIN, origin);
			response.getHeaders().put(HttpHeader.ACCESS_CONTROL_ALLOW_METHODS, "GET, POST"); //$NON-NLS-1$
			response.getHeaders().put(HttpHeader.ACCESS_CONTROL_ALLOW_HEADERS, "Authorization, Content-Type"); //$NON-NLS-1$
			response.getHeaders().put(HttpHeader.ACCESS_CONTROL_MAX_AGE, "3600"); //$NON-NLS-1$
		}
	}

	private static void requireMethod(Request request, String method) throws Refusal {
		if (!method.equals(request.getMethod())) {
			throw new Refusal(HttpStatus.METHOD_NOT_ALLOWED_405, "Use " + method + '.'); //$NON-NLS-1$
		}
	}

	private Object logIn(Request request) throws Exception {
		final Map<String, Object> body = readJson(request, MAX_BODY);
		if (!(body.get("user") instanceof String) || !(body.get("password") instanceof String)) { //$NON-NLS-1$ //$NON-NLS-2$
			throw new Refusal(HttpStatus.BAD_REQUEST_400, "Send user and password."); //$NON-NLS-1$
		}
		final ClientVersionInfo version = ModelFactory.eINSTANCE.createClientVersionInfo();
		version.setName("web"); //$NON-NLS-1$
		version.setVersion(ServerConfiguration.getServerVersion());
		final AuthenticationInformation information;
		try {
			information = (AuthenticationInformation) call("logIn", null, body.get("user"), //$NON-NLS-1$ //$NON-NLS-2$
				ServerKeyStoreManager.getInstance().encryptForLogin((String) body.get("password")), version); //$NON-NLS-1$
		} catch (final ESException ex) {
			throw new Refusal(HttpStatus.UNAUTHORIZED_401, ex.getMessage());
		}
		return Json.object("session", information.getSessionId().getId(), //$NON-NLS-1$
			"user", information.getResolvedACUser().getName()); //$NON-NLS-1$
	}

	private SessionId getSession(Request request) throws Refusal {
		final String authorization = request.getHeaders().get(HttpHeader.AUTHORIZATION);
		if (authorization == null || !authorization.startsWith(BEARER)) {
			throw new Refusal(HttpStatus.UNAUTHORIZED_401, "Log in first."); //$NON-NLS-1$
		}
		final SessionId session = ModelFactory.eINSTANCE.createSessionId();
		session.setId(authorization.substring(BEARER.length()).trim());
		try {
			emfStore.validateSession(session);
		} catch (final ESException ex) {
			throw new Refusal(HttpStatus.UNAUTHORIZED_401, ex.getMessage());
		}
		return session;
	}

	private Object call(String method, SessionId session, Object... arguments) throws ESException {
		try {
			return ServerCalls.getInstance().invoke(emfStore, method, session, Arrays.asList(arguments));
		} catch (final InvocationTargetException ex) {
			if (ex.getCause() instanceof ESException) {
				throw (ESException) ex.getCause();
			}
			throw new IllegalStateException(ex.getCause());
		}
	}

	private static int getStatus(ESException problem) {
		if (problem instanceof SessionTimedOutException || problem instanceof UnknownSessionException) {
			return HttpStatus.UNAUTHORIZED_401;
		} else if (problem instanceof InvalidProjectIdException || problem instanceof InvalidVersionSpecException) {
			return HttpStatus.NOT_FOUND_404;
		} else if (problem instanceof ESAccessDeniedException) {
			return HttpStatus.FORBIDDEN_403;
		} else if (problem instanceof ESHistoryTrimmedException || problem instanceof ESDifferentBaseVersionException) {
			// the client's copy can't be brought up to date, but it can load the model again
			return HttpStatus.GONE_410;
		} else if (problem instanceof ESLockTimeoutException) {
			return HttpStatus.LOCKED_423;
		} else if (problem instanceof ESServerMaintenanceException) {
			return HttpStatus.SERVICE_UNAVAILABLE_503;
		}
		return HttpStatus.INTERNAL_SERVER_ERROR_500;
	}

	// ---- what the client reads

	private Object listProjects(SessionId session) throws ESException {
		final List<Object> result = new ArrayList<Object>();
		for (final Object project : (Collection<?>) call("getProjectList", session)) { //$NON-NLS-1$
			final ProjectInfo info = (ProjectInfo) project;
			result.add(Json.object("id", info.getProjectId().getId(), "name", info.getName(), //$NON-NLS-1$ //$NON-NLS-2$
				"description", info.getDescription(), VERSION, info.getVersion().getIdentifier())); //$NON-NLS-1$
		}
		return result;
	}

	private PrimaryVersionSpec getHead(SessionId session, ProjectId projectId) throws ESException {
		return (PrimaryVersionSpec) call("resolveVersionSpec", session, projectId, Versions.createHEAD()); //$NON-NLS-1$
	}

	private Body readMetamodel(SessionId session, ProjectId projectId) throws ESException {
		final Project project = (Project) call("getProject", session, projectId, getHead(session, projectId)); //$NON-NLS-1$
		return out -> {
			synchronized (project) {
				out.write(Json.write(WebMetamodel.write(WebMetamodel.getPackages(project))));
			}
		};
	}

	private Body readModel(SessionId session, ProjectId projectId) throws ESException {
		final PrimaryVersionSpec head = getHead(session, projectId);
		final Project project = (Project) call("getProject", session, projectId, head); //$NON-NLS-1$
		return out -> {
			synchronized (project) {
				final WebModel model = new WebModel(project);
				write(head, project, model, model.getAllIds(), out);
			}
		};
	}

	private Body readChanges(SessionId session, ProjectId projectId, Fields query) throws ESException, Refusal {
		final PrimaryVersionSpec since;
		try {
			since = Versions.createPRIMARY(Integer.parseInt(query.getValue("since"))); //$NON-NLS-1$
			since.setProjectStateChecksum(Long.parseLong(query.getValue(CHECKSUM)));
		} catch (final NumberFormatException ex) {
			throw new Refusal(HttpStatus.BAD_REQUEST_400, "Send the version and checksum of the copy."); //$NON-NLS-1$
		}
		return answer(session, projectId, since, Set.of(), null);
	}

	/* For a client that gives up its edits: the elements it changed are part of the answer, too. */
	private Body readChanges(SessionId session, ProjectId projectId, Map<String, Object> request)
		throws ESException, Refusal {
		final Set<String> edited = new LinkedHashSet<String>();
		if (request.get("elements") instanceof Collection<?>) { //$NON-NLS-1$
			((Collection<?>) request.get("elements")).forEach(each -> edited.add(String.valueOf(each))); //$NON-NLS-1$
		}
		final PrimaryVersionSpec since;
		try {
			since = Versions.createPRIMARY(Integer.parseInt(String.valueOf(request.get(VERSION))));
			since.setProjectStateChecksum(Long.parseLong(String.valueOf(request.get(CHECKSUM))));
		} catch (final NumberFormatException ex) {
			throw new Refusal(HttpStatus.BAD_REQUEST_400, "Send the version and checksum of the copy."); //$NON-NLS-1$
		}
		return answer(session, projectId, since, edited, null);
	}

	private List<AbstractChangePackage> getChanges(SessionId session, ProjectId projectId, PrimaryVersionSpec since,
		PrimaryVersionSpec head) throws ESException, Refusal {
		if (since.getIdentifier() > head.getIdentifier()) {
			// the server was restored from a backup
			throw new Refusal(HttpStatus.GONE_410, "The server doesn't know version " + since.getIdentifier() + '.'); //$NON-NLS-1$
		}
		@SuppressWarnings("unchecked")
		final List<AbstractChangePackage> changes = (List<AbstractChangePackage>) call("getChanges", session, projectId, //$NON-NLS-1$
			since, head);
		return changes;
	}

	/* What brings a copy up to date that has a version, and maybe edits of its own. */
	private Body answer(SessionId session, ProjectId projectId, PrimaryVersionSpec since, Collection<String> edited,
		Collection<String> overwritten) throws ESException, Refusal {
		final PrimaryVersionSpec head = getHead(session, projectId);
		final List<AbstractChangePackage> changes = getChanges(session, projectId, since, head);
		final Project project = (Project) call("getProject", session, projectId, head); //$NON-NLS-1$
		return out -> {
			synchronized (project) {
				final WebModel model = new WebModel(project);
				final Set<String> ids = new LinkedHashSet<String>(model.getAffectedIds(changes));
				ids.addAll(edited);
				if (overwritten != null) {
					out.write("{\"overwritten\":" + Json.write(new ArrayList<String>(overwritten)) + ",\"state\":"); //$NON-NLS-1$ //$NON-NLS-2$
				}
				write(head, project, model, ids, out);
				if (overwritten != null) {
					out.write('}');
				}
			}
		};
	}

	private static void write(PrimaryVersionSpec version, Project project, WebModel model, Collection<String> ids,
		Writer out) throws IOException {
		out.write("{\"version\":" + version.getIdentifier()); //$NON-NLS-1$
		// as text, because it has more digits than a number in a browser
		out.write(",\"checksum\":\"" + version.getProjectStateChecksum() + "\",\"packages\":"); //$NON-NLS-1$ //$NON-NLS-2$
		out.write(Json.write(WebMetamodel.getPackages(project).stream().map(EPackage::getNsURI).toList()));
		out.write(',');
		model.write(ids, out);
		out.write('}');
	}

	// ---- what the client writes

	private Body commit(SessionId session, ProjectId projectId, Map<String, Object> request) throws Exception {
		final WebCommit commit = new WebCommit(request);
		final PrimaryVersionSpec base = Versions.createPRIMARY(commit.getVersion());
		base.setProjectStateChecksum(commit.getChecksum());
		// who may not commit, or asks for a project that isn't there, doesn't get into the line
		getHead(session, projectId);
		accessControl.getAuthorizationService().checkWriteAccess(session.toAPI(), projectId.toAPI(), null);
		if (!commits.tryAcquire()) {
			throw new Refusal(HttpStatus.SERVICE_UNAVAILABLE_503, "Too many others commit. Try again."); //$NON-NLS-1$
		}
		final Set<String> overwritten;
		try {
			final ProjectLease lease = leases.acquireForThread(projectId.getId(), session.getId(),
				LeaseSubInterfaceImpl.getCommitWaitMs());
			try {
				overwritten = store(session, projectId, request, commit, base);
			} finally {
				leases.release(projectId.getId(), session.getId(), lease.getToken());
			}
		} catch (final InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new Refusal(HttpStatus.SERVICE_UNAVAILABLE_503, "The server stops. Try again later."); //$NON-NLS-1$
		} finally {
			commits.release();
		}
		return answer(session, projectId, base, commit.getSentIds(), overwritten);
	}

	/*
	 * Merges the edits with the newest version and stores the result. Nobody else commits meanwhile, unless this takes longer
	 * than the lease lasts. Then the merge is done again.
	 */
	private Set<String> store(SessionId session, ProjectId projectId, Map<String, Object> request, WebCommit commit,
		PrimaryVersionSpec base) throws Exception {
		for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
			final PrimaryVersionSpec head = getHead(session, projectId);
			final List<AbstractChangePackage> incoming = getChanges(session, projectId, base, head);
			if (commit.isIn(incoming)) {
				return Set.of();
			}
			if (!incoming.isEmpty() && Boolean.TRUE.equals(request.get("onlyNewest"))) { //$NON-NLS-1$
				throw new Refusal(HttpStatus.CONFLICT_409, "There is a newer version."); //$NON-NLS-1$
			}
			final Project baseProject = (Project) call("getProject", session, projectId, base); //$NON-NLS-1$
			final Project headProject = (Project) call("getProject", session, projectId, head); //$NON-NLS-1$
			final WebCommit.Merged merged = commit.merge(baseProject, copyOf(headProject), incoming,
				conflict -> SlotConflict.Side.MINE);
			if (merged.changes() == null) {
				return Set.of();
			}
			final LogMessage message = VersioningFactory.eINSTANCE.createLogMessage();
			message.setMessage(commit.getMessage());
			message.setClientDate(new Date());
			try {
				call("createVersion", session, projectId, head, merged.changes(), null, null, message); //$NON-NLS-1$
				return merged.overwritten();
			} catch (final ESUpdateRequiredException ex) {
				continue;
			}
		}
		throw new Refusal(HttpStatus.SERVICE_UNAVAILABLE_503, "Others commit all the time. Try again."); //$NON-NLS-1$
	}

	/*
	 * Merges a client's edits as a commit does, but stores nothing: the client goes on from the newest version, with what
	 * is left of its edits.
	 */
	private static Set<String> ids(Object value) {
		final Set<String> ids = new HashSet<String>();
		if (value instanceof Collection<?>) {
			((Collection<?>) value).forEach(each -> ids.add(String.valueOf(each)));
		}
		return ids;
	}

	private Body merge(SessionId session, ProjectId projectId, Map<String, Object> request) throws Exception {
		final WebCommit edits = WebCommit.forMerge(request);
		final Set<String> theirs = ids(request.get("theirs")); //$NON-NLS-1$
		final Set<String> mine = ids(request.get("mine")); //$NON-NLS-1$
		final boolean isAsking = Boolean.TRUE.equals(request.get("ask")); //$NON-NLS-1$
		final PrimaryVersionSpec base = Versions.createPRIMARY(edits.getVersion());
		base.setProjectStateChecksum(edits.getChecksum());
		final PrimaryVersionSpec head = getHead(session, projectId);
		final List<AbstractChangePackage> incoming = getChanges(session, projectId, base, head);
		edits.noteUnanswered(incoming);
		final Project baseProject = (Project) call("getProject", session, projectId, base); //$NON-NLS-1$
		final Project headProject = (Project) call("getProject", session, projectId, head); //$NON-NLS-1$
		final Project mergedProject = copyOf(headProject);
		final WebCommit.Merged merged = edits.merge(baseProject, mergedProject, incoming,
			conflict -> Collections.disjoint(conflict.elements(), theirs) ? SlotConflict.Side.MINE
				: SlotConflict.Side.THEIRS);
		final List<Object> conflicts = new ArrayList<Object>();
		final Set<String> undecided = new LinkedHashSet<String>();
		for (final SlotConflict conflict : merged.conflicts()) {
			final boolean isDecided = !Collections.disjoint(conflict.elements(), theirs)
				|| !Collections.disjoint(conflict.elements(), mine);
			if (!isAsking || !isDecided) {
				conflicts.add(new ArrayList<String>(conflict.elements()));
				undecided.addAll(conflict.elements());
			}
		}
		return out -> {
			out.write("{\"conflicts\":" + Json.write(conflicts)); //$NON-NLS-1$
			if (isAsking && !undecided.isEmpty()) {
				out.write(",\"theirs\":{"); //$NON-NLS-1$
				synchronized (headProject) {
					new WebModel(headProject).write(undecided, out);
				}
				out.write('}');
			} else {
				final WebModel mergedModel = new WebModel(mergedProject);
				final Collection<String> edited = merged.changes() == null ? Set.<String> of()
					: mergedModel.getAffectedIds(List.of(merged.changes()));
				synchronized (headProject) {
					final WebModel model = new WebModel(headProject);
					final Set<String> ids = new LinkedHashSet<String>(model.getAffectedIds(incoming));
					ids.addAll(edits.getSentIds());
					ids.addAll(edited);
					out.write(",\"state\":"); //$NON-NLS-1$
					write(head, headProject, model, ids, out);
				}
				out.write(",\"edits\":{"); //$NON-NLS-1$
				mergedModel.write(edited, out);
				out.write('}');
			}
			out.write('}');
		};
	}

	private static Project copyOf(Project project) {
		synchronized (project) {
			return ModelUtil.clone(project);
		}
	}

	// ---- answers

	private static Body text(Object value) {
		return out -> out.write(Json.write(value));
	}

	/**
	 * Reads what is left of a request without keeping it. An answer to a request that wasn't read cancels it, and the
	 * client may then see a lost connection in place of the reason. Much more than a commit may have isn't worth reading.
	 */
	private static void skipRest(InputStream in) throws IOException {
		final byte[] buffer = new byte[8192];
		for (int left = MAX_COMMIT; left > 0;) {
			final int read = in.read(buffer, 0, Math.min(buffer.length, left));
			if (read < 0) {
				return;
			}
			left -= read;
		}
	}

	private static void refuse(Request request, Response response, Callback callback, int status, String message)
		throws IOException {
		try (InputStream in = Content.Source.asInputStream(request)) {
			skipRest(in);
		} catch (final IOException ex) {
			// the rest can't be read, which doesn't matter for the answer
			ModelUtil.logInfo("Web client: the rest of a refused request is missing: " + ex.getMessage()); //$NON-NLS-1$
		}
		send(request, response, callback, status, text(Json.object(ERROR, message == null ? "Refused." : message))); //$NON-NLS-1$
	}

	/* The whole answer is built first: a failure can still be reported then, and a slow client holds no lock. */
	private static void send(Request request, Response response, Callback callback, int status, Body body)
		throws IOException {
		final String accept = request.getHeaders().get(HttpHeader.ACCEPT_ENCODING);
		final boolean gzip = accept != null && accept.contains(GZIP);
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		final OutputStream encoded = gzip ? new GZIPOutputStream(bytes) : bytes;
		try (Writer out = new OutputStreamWriter(new BufferedOutputStream(encoded), StandardCharsets.UTF_8)) {
			body.write(out);
		}
		response.setStatus(status);
		response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json; charset=utf-8"); //$NON-NLS-1$
		if (gzip) {
			response.getHeaders().put(HttpHeader.CONTENT_ENCODING, GZIP);
		}
		response.write(true, ByteBuffer.wrap(bytes.toByteArray()), callback);
	}
}
