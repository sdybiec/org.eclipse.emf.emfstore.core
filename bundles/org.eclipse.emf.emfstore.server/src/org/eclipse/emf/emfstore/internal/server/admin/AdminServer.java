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
package org.eclipse.emf.emfstore.internal.server.admin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;

import org.eclipse.emf.emfstore.internal.admin.AdminClient;
import org.eclipse.emf.emfstore.internal.admin.BackupArchive;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.AdminEmfStore;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.connection.http.HttpWebServer;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.core.helper.ACHelper;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.internal.server.exceptions.ServerKeyStoreException;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;
import org.eclipse.emf.emfstore.internal.server.model.ClientVersionInfo;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.ServerAdmin;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.ESUser;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.thread.QueuedThreadPool;

/**
 * The interface for operators and administrators: JSON over HTTPS on a port of its own, which by default only this
 * machine can reach.
 */
public final class AdminServer {

	private static final String BEARER = "Bearer "; //$NON-NLS-1$
	private static final String BASIC = "Basic "; //$NON-NLS-1$
	private static final String SESSION = "Session "; //$NON-NLS-1$
	private static final int TOKEN_BYTES = 32;
	private static final int MAX_THREADS = 16;
	private static final int MAX_BODY = 64 * 1024;
	private static final int DEFAULT_AUDIT = 100;

	private final AccessControl accessControl;
	private final AuditLog audit;
	private final Path home;
	private final Backups backups;
	private final ProjectLeaseManager leases;
	private final AdminOperations operations;
	private final String token;
	private Server server;
	private int port;

	private AdminServer(EMFStoreController controller, AdminEmfStore adminEmfStore, ProjectLeaseManager leases,
		AuditLog audit) {
		this.audit = audit;
		this.leases = leases;
		accessControl = controller.getAccessControl();
		home = Path.of(ServerConfiguration.getServerHome()).toAbsolutePath().normalize();
		backups = new Backups(home, Backups.getFolder(home), controller.getServerSpace());
		operations = new AdminOperations(controller, adminEmfStore, leases, audit, backups, home, this::reloadCertificate);
		final byte[] random = new byte[TOKEN_BYTES];
		new SecureRandom().nextBytes(random);
		token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
	}

	/**
	 * Starts the interface if a port is configured. Clients are served even if this fails.
	 *
	 * @param controller the server
	 * @param adminEmfStore the server's user administration
	 * @param leases the leases of the projects
	 * @param audit where to record what is done
	 * @return the interface, or <code>null</code>
	 */
	public static AdminServer start(EMFStoreController controller, AdminEmfStore adminEmfStore,
		ProjectLeaseManager leases, AuditLog audit) {
		final String configured = ServerConfiguration.getAdminSetting(ServerConfiguration.ADMIN_PORT, null);
		if (configured == null) {
			return null;
		}
		final AdminServer result = new AdminServer(controller, adminEmfStore, leases, audit);
		// BEGIN SUPRESS CATCH EXCEPTION
		try {
			result.start(Integer.parseInt(configured));
			return result;
		} catch (final Exception ex) {
			// END SUPRESS CATCH EXCEPTION
			ModelUtil.logException("The administration interface did not start on port " + configured //$NON-NLS-1$
				+ ". The server runs without it.", ex); //$NON-NLS-1$
			result.stop();
			return null;
		}
	}

	// BEGIN SUPRESS CATCH EXCEPTION
	private void start(int requestedPort) throws Exception {
		final String address = ServerConfiguration.getAdminSetting(ServerConfiguration.ADMIN_ADDRESS,
			ServerConfiguration.ADMIN_ADDRESS_DEFAULT);
		final QueuedThreadPool threads = new QueuedThreadPool(MAX_THREADS);
		threads.setName("emfstore-admin"); //$NON-NLS-1$
		server = new Server(threads);
		final ServerConnector connector = HttpWebServer.createConnector(server);
		connector.setHost(address);
		connector.setPort(requestedPort);
		server.addConnector(connector);
		server.setHandler(new RequestHandler());
		server.start();
		port = connector.getLocalPort();
		writeAccessFile(address);
		ModelUtil.logInfo("Administration interface listening on " + address + ':' + port); //$NON-NLS-1$
	}
	// END SUPRESS CATCH EXCEPTION

	private void reloadCertificate() throws IOException, ESException {
		HttpWebServer.getInstance().reloadCertificate();
		HttpWebServer.reloadCertificate(server);
		try {
			writeAccessFile(ServerConfiguration.getAdminSetting(ServerConfiguration.ADMIN_ADDRESS,
				ServerConfiguration.ADMIN_ADDRESS_DEFAULT));
		} catch (final GeneralSecurityException ex) {
			throw new IOException(ex);
		}
	}

	private void writeAccessFile(String address) throws IOException, GeneralSecurityException, ServerKeyStoreException {
		final Path file = home.resolve(AdminClient.ACCESS_FILE);
		Files.deleteIfExists(file);
		Files.createFile(file);
		BackupArchive.restrict(file, false);
		final boolean everywhere = new InetSocketAddress(address, port).getAddress().isAnyLocalAddress();
		final String host = everywhere ? "127.0.0.1" : address; //$NON-NLS-1$
		Files.writeString(file, Json.write(Json.object(
			"url", "https://" + (host.indexOf(':') < 0 ? host : '[' + host + ']') + ':' + port, //$NON-NLS-1$ //$NON-NLS-2$
			"certificate", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256") //$NON-NLS-1$ //$NON-NLS-2$
				.digest(ServerKeyStoreManager.getInstance().getServerCertificate().getEncoded())),
			"token", token))); //$NON-NLS-1$
	}

	/** Stops the interface. */
	public void stop() {
		// BEGIN SUPRESS CATCH EXCEPTION
		try {
			if (server != null) {
				server.stop();
			}
			if (port != 0) {
				Files.deleteIfExists(home.resolve(AdminClient.ACCESS_FILE));
			}
		} catch (final Exception ex) {
			// END SUPRESS CATCH EXCEPTION
			ModelUtil.logException("Stopping the administration interface failed", ex); //$NON-NLS-1$
		}
	}

	/**
	 * Returns the port.
	 *
	 * @return the port
	 */
	public int getPort() {
		return port;
	}

	// ---- who asks

	private AdminUser authenticate(String authorization) {
		if (authorization == null) {
			return null;
		} else if (authorization.startsWith(BEARER)) {
			final byte[] sent = authorization.substring(BEARER.length()).getBytes(StandardCharsets.UTF_8);
			return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), sent)
				? new AdminUser("local administrator", true, findUser(ServerConfiguration.getProperties() //$NON-NLS-1$
					.getProperty(ServerConfiguration.SUPER_USER, ServerConfiguration.SUPER_USER_DEFAULT)))
				: null;
		} else if (authorization.startsWith(BASIC)) {
			final String credentials;
			try {
				credentials = new String(Base64.getDecoder().decode(authorization.substring(BASIC.length()).trim()),
					StandardCharsets.UTF_8);
			} catch (final IllegalArgumentException ex) {
				return null;
			}
			final int colon = credentials.indexOf(':');
			return colon <= 0 ? null : logIn(credentials.substring(0, colon), credentials.substring(colon + 1));
		} else if (authorization.startsWith(SESSION)) {
			return resume(authorization.substring(SESSION.length()).trim());
		}
		return null;
	}

	private AdminUser logIn(String name, String password) {
		// looked up first, so that both cases take the same time
		final AdminUser user = findAdministrator(name);
		if (!verify(name, password)) {
			audit.record(name, "admin-login", null, "refused"); //$NON-NLS-1$ //$NON-NLS-2$
			return null;
		}
		return user;
	}

	/* A client that is logged in needs no second login. */
	private AdminUser resume(String id) {
		final SessionId sessionId = ModelFactory.eINSTANCE.createSessionId();
		sessionId.setId(id);
		try {
			final ESUser user = accessControl.getSessions().resolveUser(sessionId.toAPI());
			return user == null ? null : findAdministrator(user.getName());
		} catch (final AccessControlException ex) {
			// timed out
			return null;
		}
	}

	private AdminUser findAdministrator(String name) {
		final ACUser account = findUser(name);
		final boolean administrator = account != null
			&& ACHelper.getAllRoles(accessControl.getOrgUnitResolverServive(), account).stream()
				.anyMatch(ServerAdmin.class::isInstance);
		final boolean operator = account != null && getOperators().contains(name);
		return administrator || operator ? new AdminUser(name, administrator, account) : null;
	}

	/* Logins arrive encrypted with the server's key, and are slowed down after too many failures. */
	private boolean verify(String name, String password) {
		try {
			final Cipher cipher = Cipher.getInstance(ServerConfiguration.getProperties().getProperty(
				ServerConfiguration.KEYSTORE_CIPHER_ALGORITHM, ServerConfiguration.KEYSTORE_CIPHER_ALGORITHM_DEFAULT));
			cipher.init(Cipher.ENCRYPT_MODE, ServerKeyStoreManager.getInstance().getServerCertificate().getPublicKey());
			final String encrypted = Base64.getEncoder().encodeToString(cipher.doFinal(password.getBytes()));
			final ClientVersionInfo version = ModelFactory.eINSTANCE.createClientVersionInfo();
			version.setName("administration"); //$NON-NLS-1$
			version.setVersion(ServerConfiguration.getServerVersion());
			synchronized (MonitorProvider.getInstance().getMonitor("authentication")) { //$NON-NLS-1$
				return accessControl.getLoginService().verifyUser(name, encrypted, version.toAPI());
			}
		} catch (final GeneralSecurityException | ServerKeyStoreException ex) {
			ModelUtil.logException("Could not check a password", ex); //$NON-NLS-1$
			return false;
		}
	}

	private static List<String> getOperators() {
		return Arrays.asList(ServerConfiguration.getAdminSetting(ServerConfiguration.ADMIN_OPERATORS, "") //$NON-NLS-1$
			.split("\\s*,\\s*")); //$NON-NLS-1$
	}

	private ACUser findUser(String name) {
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			for (final ACUser user : EMFStoreController.getInstance().getServerSpace().getUsers()) {
				if (user.getName().equals(name)) {
					return user;
				}
			}
		}
		return null;
	}

	// ---- requests

	/** Answers requests. */
	private final class RequestHandler extends Handler.Abstract {

		@Override
		public boolean handle(Request request, Response response, Callback callback) throws Exception {
			final String path = Request.getPathInContext(request);
			final boolean post = "POST".equals(request.getMethod()); //$NON-NLS-1$
			if (!post && !"GET".equals(request.getMethod())) { //$NON-NLS-1$
				return refuse(response, callback, HttpStatus.METHOD_NOT_ALLOWED_405, "Use GET or POST."); //$NON-NLS-1$
			}
			if (!path.startsWith("/admin/")) { //$NON-NLS-1$
				return probe(path, post, response, callback);
			}
			final AdminUser user = authenticate(request.getHeaders().get(HttpHeader.AUTHORIZATION));
			if (user == null) {
				response.getHeaders().put(HttpHeader.WWW_AUTHENTICATE, "Basic realm=\"EMFStore administration\""); //$NON-NLS-1$
				return refuse(response, callback, HttpStatus.UNAUTHORIZED_401,
					"Log in as an administrator or operator of this server."); //$NON-NLS-1$
			}
			if (!post) {
				return read(path, request, response, callback);
			}
			return change(path, user, request, response, callback);
		}

		private boolean read(String path, Request request, Response response, Callback callback) {
			// BEGIN SUPRESS CATCH EXCEPTION
			try {
				final Object answer = operations.get(path, getLimit(request));
				return answer == null ? noSuchPath(response, callback)
					: write(response, callback, HttpStatus.OK_200, answer);
			} catch (final Exception ex) {
				// END SUPRESS CATCH EXCEPTION
				ModelUtil.logException("Administration: reading " + path + " failed", ex); //$NON-NLS-1$ //$NON-NLS-2$
				return refuse(response, callback, HttpStatus.INTERNAL_SERVER_ERROR_500,
					"Reading failed: " + ex.getMessage()); //$NON-NLS-1$
			}
		}

		private boolean change(String path, AdminUser user, Request request, Response response, Callback callback)
			throws IOException {
			final String action = path.substring("/admin/".length()); //$NON-NLS-1$
			String target = null;
			int status = HttpStatus.OK_200;
			Object answer;
			// BEGIN SUPRESS CATCH EXCEPTION
			try {
				final String type = request.getHeaders().get(HttpHeader.CONTENT_TYPE);
				if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) { //$NON-NLS-1$
					throw new AdminException(HttpStatus.UNSUPPORTED_MEDIA_TYPE_415, "Send application/json."); //$NON-NLS-1$
				}
				final Map<String, Object> body = readBody(request);
				target = describe(body);
				if (!user.administrator() && action.matches("(users|groups)/.*")) { //$NON-NLS-1$
					throw new AdminException(HttpStatus.FORBIDDEN_403, "Only server administrators change users and groups."); //$NON-NLS-1$
				}
				answer = operations.post(path, body, user);
				if (answer == null) {
					return noSuchPath(response, callback);
				}
				if ("shutdown".equals(action)) { //$NON-NLS-1$
					status = HttpStatus.ACCEPTED_202;
				}
			} catch (final AdminException ex) {
				status = ex.getStatus();
				answer = Json.object("error", ex.getMessage()); //$NON-NLS-1$
			} catch (final ESException ex) {
				status = HttpStatus.CONFLICT_409;
				answer = Json.object("error", ex.getMessage()); //$NON-NLS-1$
			} catch (final Exception ex) {
				ModelUtil.logException("Administration: " + action + " failed", ex); //$NON-NLS-1$ //$NON-NLS-2$
				status = HttpStatus.INTERNAL_SERVER_ERROR_500;
				answer = Json.object("error", action + " failed: " + ex.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
			}
			// END SUPRESS CATCH EXCEPTION
			audit.record(user.name(), action, target, status < HttpStatus.MULTIPLE_CHOICES_300 ? "ok" //$NON-NLS-1$
				: String.valueOf(((Map<?, ?>) answer).get("error"))); //$NON-NLS-1$
			return write(response, callback, status, answer);
		}

		private Map<String, Object> readBody(Request request) throws IOException, AdminException {
			final ByteArrayOutputStream body = new ByteArrayOutputStream();
			try (InputStream in = Content.Source.asInputStream(request)) {
				body.write(in.readNBytes(MAX_BODY + 1));
			}
			if (body.size() > MAX_BODY) {
				throw new AdminException(HttpStatus.PAYLOAD_TOO_LARGE_413, "The request is too large."); //$NON-NLS-1$
			}
			try {
				return body.size() == 0 ? Json.object() : Json.parseObject(body.toString(StandardCharsets.UTF_8));
			} catch (final IllegalArgumentException ex) {
				throw new AdminException(HttpStatus.BAD_REQUEST_400, ex.getMessage());
			}
		}

		/* everything but passwords */
		private String describe(Map<String, Object> body) {
			final Map<String, Object> shown = Json.object();
			shown.putAll(body);
			shown.remove("password"); //$NON-NLS-1$
			return shown.isEmpty() ? null : Json.write(shown);
		}

		private int getLimit(Request request) {
			final String query = request.getHttpURI().getQuery();
			return query != null && query.matches("limit=\\d{1,6}") //$NON-NLS-1$
				? Integer.parseInt(query.substring("limit=".length())) //$NON-NLS-1$
				: DEFAULT_AUDIT;
		}

		private boolean probe(String path, boolean post, Response response, Callback callback) throws IOException {
			if (post) {
				return noSuchPath(response, callback);
			}
			switch (path) {
			case "/healthz": //$NON-NLS-1$
				return write(response, callback, HttpStatus.OK_200, Json.object("healthy", true)); //$NON-NLS-1$
			case "/readyz": //$NON-NLS-1$
				if (ServerCalls.getInstance().isDiskFull()) {
					return refuse(response, callback, HttpStatus.SERVICE_UNAVAILABLE_503, "The disk is almost full."); //$NON-NLS-1$
				}
				return ServerCalls.getInstance().getMaintenance() == null
					? write(response, callback, HttpStatus.OK_200, Json.object("ready", true)) //$NON-NLS-1$
					: refuse(response, callback, HttpStatus.SERVICE_UNAVAILABLE_503,
						"The server is in maintenance."); //$NON-NLS-1$
			case "/metrics": //$NON-NLS-1$
				return write(response, callback, HttpStatus.OK_200, "text/plain; version=0.0.4; charset=utf-8", //$NON-NLS-1$
					Metrics.write(operations.getUptime(), accessControl, leases, backups, home));
			default:
				return noSuchPath(response, callback);
			}
		}

		private boolean noSuchPath(Response response, Callback callback) {
			return refuse(response, callback, HttpStatus.NOT_FOUND_404, "There is no such path."); //$NON-NLS-1$
		}

		private boolean refuse(Response response, Callback callback, int status, String message) {
			return write(response, callback, status, Json.object("error", message)); //$NON-NLS-1$
		}

		private boolean write(Response response, Callback callback, int status, Object answer) {
			return write(response, callback, status, "application/json", Json.write(answer) + '\n'); //$NON-NLS-1$
		}

		private boolean write(Response response, Callback callback, int status, String type, String text) {
			response.setStatus(status);
			response.getHeaders().put(HttpHeader.CONTENT_TYPE, type);
			response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store"); //$NON-NLS-1$
			response.write(true, ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8)), callback);
			return true;
		}
	}
}
