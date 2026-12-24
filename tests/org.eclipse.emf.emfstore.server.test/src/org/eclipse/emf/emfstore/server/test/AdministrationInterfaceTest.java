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
package org.eclipse.emf.emfstore.server.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESProjectRole;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.admin.AdminCli;
import org.eclipse.emf.emfstore.internal.admin.AdminClient;
import org.eclipse.emf.emfstore.internal.admin.BackupArchive;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.PropertiesFile;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESServerMaintenanceException;
import org.eclipse.emf.emfstore.server.exceptions.ESUnknownUserException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * The administration interface and its command line, against a real server on disk.
 */
public class AdministrationInterfaceTest {

	private static final String PASSWORD = "her password";

	private ConnectionManager oldConnection;
	private AdminConnectionManager oldAdminConnection;
	private ESServer server;
	private ESUsersession admin;
	private final Map<String, String> environment = new HashMap<String, String>();
	private String output;
	private String errors;
	private Path temp;

	private static File home() {
		return new File(ServerConfiguration.getServerHome());
	}

	private static File passwordFile() {
		return new File(ServerConfiguration.getConfDirectory(), "initial-super-user-password.txt");
	}

	private static void deleteServer() throws IOException {
		new File(ServerConfiguration.getServerKeyStorePath()).delete();
		ServerKeyStoreManager.getCertificateFile().delete();
		new File(ServerConfiguration.getConfFile()).delete();
		passwordFile().delete();
		for (final File file : home().listFiles()) {
			if (file.getName().startsWith("project-") || file.getName().startsWith("storage.uss")
				|| "audit".equals(file.getName()) || "backups".equals(file.getName())) {
				FileUtils.forceDelete(file);
			}
		}
		ServerConfiguration.setProperties(new java.util.Properties(), false);
		ServerKeyStoreManager.getInstance().unloadKeyStore();
	}

	/** Starts a new server with an administration interface. */
	@Before
	public void before() throws Exception {
		CommonUtil.setTesting(true);
		ServerUtil.stopServer();
		deleteServer();
		System.setProperty(ServerConfiguration.ADMIN_PORT, "0");
		final ESWorkspaceProviderImpl workspace = ESWorkspaceProviderImpl.getInstance();
		oldConnection = workspace.getConnectionManager();
		oldAdminConnection = workspace.getAdminConnectionManager();
		workspace.setConnectionManager(new HttpConnectionManager());
		workspace.setAdminConnectionManager(new HttpAdminConnectionManager());
		temp = Files.createTempDirectory("emfstore-admin");
		start();
	}

	/** Leaves nothing for other tests. */
	@After
	public void after() throws Exception {
		for (final ESLocalProject project : new ArrayList<ESLocalProject>(
			ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects())) {
			project.delete(new NullProgressMonitor());
		}
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(oldConnection);
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(oldAdminConnection);
		ServerUtil.stopServer();
		System.clearProperty(ServerConfiguration.ADMIN_PORT);
		deleteServer();
		FileUtils.deleteDirectory(temp.toFile());
	}

	private void start() throws Exception {
		server = ESServer.FACTORY.createAndStartLocalServer();
		admin = server.login(ServerUtil.superUser(),
			new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim());
	}

	private void restartWith(String property, String value) throws Exception {
		ServerUtil.stopServer();
		PropertiesFile.update(new File(ServerConfiguration.getConfFile()), Collections.singletonMap(property, value));
		start();
	}

	private int run(String... arguments) {
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		final ByteArrayOutputStream err = new ByteArrayOutputStream();
		try {
			return AdminCli.run(new PrintStream(out, true, StandardCharsets.UTF_8),
				new PrintStream(err, true, StandardCharsets.UTF_8), environment, arguments);
		} finally {
			output = out.toString(StandardCharsets.UTF_8);
			errors = err.toString(StandardCharsets.UTF_8);
		}
	}

	private Object cli(String... arguments) {
		final List<String> all = new ArrayList<String>(List.of(arguments));
		all.addAll(List.of("--json", "--home", home().getPath()));
		final int code = run(all.toArray(new String[0]));
		assertEquals(errors, AdminCli.OK, code);
		return Json.parse(output);
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> object(String... arguments) {
		return (Map<String, Object>) cli(arguments);
	}

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> list(String... arguments) {
		return (List<Map<String, Object>>) cli(arguments);
	}

	private void refused(String expected, String... arguments) {
		final List<String> all = new ArrayList<String>(List.of(arguments));
		all.addAll(List.of("--home", home().getPath()));
		assertEquals(AdminCli.FAILED, run(all.toArray(new String[0])));
		assertTrue(errors, errors.contains(expected));
	}

	private ESLocalProject share(String name) throws ESException {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject(name);
		project.shareProject(admin, new NullProgressMonitor());
		return project;
	}

	private static void commitElement(ESLocalProject project) throws ESException {
		Add.toProject(project, Create.testElement());
		project.commit(new NullProgressMonitor());
	}

	private static ProjectId projectId(ESLocalProject project) {
		return ((ESLocalProjectImpl) project).toInternalAPI().getProjectId();
	}

	private static SessionId id(ESUsersession session) {
		return ((ESUsersessionImpl) session).toInternalAPI().getSessionId();
	}

	private static ConnectionManager connection() {
		return ESWorkspaceProviderImpl.getInstance().getConnectionManager();
	}

	private void createAlice() throws Exception {
		restartWith(ServerConfiguration.AUTHENTICATION_POLICY, "model");
		environment.put("EMFSTORE_NEW_PASSWORD", PASSWORD);
		assertEquals(Boolean.TRUE, object("user-create", "alice").get("canLogIn"));
	}

	private Map<String, Object> access() throws IOException {
		return Json.parseObject(Files.readString(home().toPath().resolve(AdminClient.ACCESS_FILE)));
	}

	private AdminClient as(String user, String password) throws IOException {
		return AdminClient.remote((String) access().get("url"), (String) access().get("certificate"), user,
			password.toCharArray());
	}

	private static void assertRefused(int status, Callable<?> call) throws Exception {
		try {
			call.call();
			fail("accepted");
		} catch (final AdminClient.Refused ex) {
			assertEquals(ex.getMessage(), status, ex.getStatus());
		}
	}

	// ---- looking

	/**
	 * The commands that look show what the server holds, but no session id.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void showsWhatTheServerDoes() throws Exception {
		final ESLocalProject project = share("shown");
		commitElement(project);
		final Map<String, Object> status = object("status");
		assertEquals(1L, status.get("projects"));
		assertEquals(1L, status.get("sessions"));
		assertEquals(Boolean.TRUE, status.get("acceptsChanges"));
		assertNull(status.get("lastBackup"));

		final Map<String, Object> shown = list("projects").get(0);
		assertEquals("shown", shown.get("name"));
		assertEquals(projectId(project).getId(), shown.get("id"));
		assertEquals(1L, shown.get("version"));
		assertEquals(List.of("server-admin", "project-admin: shown"), list("users").get(0).get("roles"));
		assertEquals(ServerUtil.superUser(), list("sessions").get(0).get("user"));
		assertFalse(output, output.contains(id(admin).getId()));

		assertEquals(AdminCli.OK, run("projects", "--home", home().getPath()));
		assertTrue(output, output.contains("shown  " + projectId(project).getId()));
	}

	/**
	 * Monitoring needs no login and sees no names.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void monitoringNeedsNoLogin() throws Exception {
		commitElement(share("secret name"));
		final java.net.http.HttpClient http = trusting();
		final String url = (String) access().get("url");
		assertEquals(200, get(http, url + "/healthz").statusCode());
		assertEquals(200, get(http, url + "/readyz").statusCode());
		final String metrics = get(http, url + "/metrics").body();
		assertTrue(metrics, metrics.contains("emfstore_calls_total{call=\"EmfStore.createVersion\"} 1\n"));
		assertTrue(metrics, metrics.contains("emfstore_sessions 1\n"));
		assertFalse(metrics, metrics.contains("secret"));
		assertEquals(401, get(http, url + "/admin/status").statusCode());
		assertEquals(404, get(http, url + "/EmfStore/").statusCode());

		cli("maintenance", "on");
		assertEquals(200, get(http, url + "/healthz").statusCode());
		assertEquals(503, get(http, url + "/readyz").statusCode());
		assertEquals(AdminCli.FAILED, run("ready", "--home", home().getPath()));
	}

	private static java.net.http.HttpResponse<String> get(java.net.http.HttpClient http, String url)
		throws Exception {
		return http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).build(),
			java.net.http.HttpResponse.BodyHandlers.ofString());
	}

	private static java.net.http.HttpClient trusting() throws Exception {
		final java.security.KeyStore trusted = java.security.KeyStore.getInstance("PKCS12");
		trusted.load(null, null);
		trusted.setCertificateEntry("server", ServerKeyStoreManager.getInstance().getServerCertificate());
		final javax.net.ssl.TrustManagerFactory factory = javax.net.ssl.TrustManagerFactory
			.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
		factory.init(trusted);
		final javax.net.ssl.X509TrustManager chain = (javax.net.ssl.X509TrustManager) factory.getTrustManagers()[0];
		final javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getInstance("TLS");
		// the certificate doesn't name 127.0.0.1
		context.init(null, new javax.net.ssl.TrustManager[] { new javax.net.ssl.X509ExtendedTrustManager() {
			@Override
			public void checkServerTrusted(java.security.cert.X509Certificate[] certificates, String type)
				throws java.security.cert.CertificateException {
				chain.checkServerTrusted(certificates, type);
			}

			@Override
			public void checkServerTrusted(java.security.cert.X509Certificate[] certificates, String type,
				java.net.Socket socket) throws java.security.cert.CertificateException {
				chain.checkServerTrusted(certificates, type);
			}

			@Override
			public void checkServerTrusted(java.security.cert.X509Certificate[] certificates, String type,
				javax.net.ssl.SSLEngine engine) throws java.security.cert.CertificateException {
				chain.checkServerTrusted(certificates, type);
			}

			@Override
			public void checkClientTrusted(java.security.cert.X509Certificate[] certificates, String type) {
			}

			@Override
			public void checkClientTrusted(java.security.cert.X509Certificate[] certificates, String type,
				java.net.Socket socket) {
			}

			@Override
			public void checkClientTrusted(java.security.cert.X509Certificate[] certificates, String type,
				javax.net.ssl.SSLEngine engine) {
			}

			@Override
			public java.security.cert.X509Certificate[] getAcceptedIssuers() {
				return new java.security.cert.X509Certificate[0];
			}
		} }, null);
		return java.net.http.HttpClient.newBuilder().sslContext(context).build();
	}

	// ---- who may do what

	/**
	 * Only administrators and listed operators get in, and operators can't change users.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void rolesDecideWhoMayDoWhat() throws Exception {
		createAlice();
		final String superPassword = Files.readString(passwordFile().toPath()).trim();
		assertNotNull(as(ServerUtil.superUser(), superPassword).get("/admin/status"));
		assertRefused(401, () -> as(ServerUtil.superUser(), "wrong").get("/admin/status"));
		assertRefused(401, () -> as("nobody", PASSWORD).get("/admin/status"));
		// logs in, but administrates nothing
		assertRefused(401, () -> as("alice", PASSWORD).get("/admin/status"));

		restartWith(ServerConfiguration.ADMIN_OPERATORS, "bob, alice");
		assertNotNull(as("alice", PASSWORD).get("/admin/status"));
		assertNotNull(as("alice", PASSWORD).post("/admin/maintenance", Json.object("on", false)));
		assertRefused(403, () -> as("alice", PASSWORD).post("/admin/users/role",
			Json.object("name", "alice", "role", "server-admin")));
		assertRefused(403, () -> as("alice", PASSWORD).post("/admin/users/create", Json.object("name", "eve")));

		cli("user-role", "alice", "server-admin");
		assertNotNull(as("alice", PASSWORD).post("/admin/users/create", Json.object("name", "eve")));
		cli("user-role", "alice", "none");
		assertRefused(403, () -> as("alice", PASSWORD).post("/admin/users/delete", Json.object("name", "eve")));
	}

	/**
	 * A project's administrator changes roles over a real connection, and the audit log names the user.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void clientsChangeTheRolesOfAProject() throws Exception {
		createAlice();
		assertEquals(Boolean.TRUE, object("user-create", "bob").get("canLogIn"));
		final ESRemoteProject project = share("roles").getRemoteProject();
		final NullProgressMonitor monitor = new NullProgressMonitor();
		project.setUserRole(admin, "alice", ESProjectRole.ADMINISTRATOR, monitor);
		final ESUsersession alice = server.login("alice", PASSWORD);
		project.setUserRole(alice, "bob", ESProjectRole.READER, monitor);
		assertEquals(ESProjectRole.READER, project.getUserRoles(alice, monitor).get("bob"));
		assertEquals(ESProjectRole.ADMINISTRATOR, project.getUserRoles(alice, monitor).get("alice"));
		project.removeUserRole(alice, "bob", monitor);
		assertNull(project.getUserRoles(alice, monitor).get("bob"));
		try {
			project.setUserRole(alice, "eve", ESProjectRole.READER, monitor);
			fail("found");
		} catch (final ESUnknownUserException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains("eve"));
		}
		final StringBuilder audit = new StringBuilder();
		for (final File file : new File(home(), "audit").listFiles()) {
			audit.append(Files.readString(file.toPath()));
		}
		for (final String call : new String[] { "setUserRole", "removeUserRole", "bob", "ReaderRole", "eve" }) {
			assertTrue(audit.toString(), audit.toString().contains(call));
		}
	}

	/**
	 * Whoever is logged in as an administrator needs no second login, for as long as the session lasts.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aSessionOfAnAdministratorIsEnough() throws Exception {
		createAlice();
		final String url = (String) access().get("url");
		final String certificate = (String) access().get("certificate");
		final AdminClient superUser = AdminClient.session(url, certificate, id(admin).getId());
		assertEquals(2, ((List<?>) superUser.get("/admin/users")).size());
		superUser.post("/admin/users/create", Json.object("name", "bob"));
		assertTrue(list("audit").stream()
			.anyMatch(line -> "users/create".equals(line.get("action"))
				&& ServerUtil.superUser().equals(line.get("user"))));

		final ESUsersession alice = server.login("alice", PASSWORD);
		assertRefused(401, () -> AdminClient.session(url, certificate, id(alice).getId()).get("/admin/status"));
		assertRefused(401, () -> AdminClient.session(url, certificate, "made up").get("/admin/status"));
		assertRefused(401, () -> AdminClient.session(url, certificate, "").get("/admin/status"));

		admin.logout();
		assertRefused(401, () -> superUser.get("/admin/status"));
	}

	/**
	 * Another certificate than the expected one ends the connection before the password is sent.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void theCertificateIsChecked() throws Exception {
		try {
			AdminClient.remote((String) access().get("url"), "00".repeat(32), "super", "x".toCharArray())
				.get("/admin/status");
			fail("trusted an unknown certificate");
		} catch (final AdminClient.Refused ex) {
			throw ex;
		} catch (final IOException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains("another certificate"));
		}
	}

	/**
	 * Only the owner of the server's folder can read the token, and it ends with the server.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void theTokenBelongsToTheOwnerOfTheFolder() throws Exception {
		final Path file = home().toPath().resolve(AdminClient.ACCESS_FILE);
		assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
		final String token = (String) access().get("token");
		ServerUtil.stopServer();
		assertFalse(Files.exists(file));
		start();
		assertFalse(token.equals(access().get("token")));
	}

	/**
	 * Without a port there is no interface.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void theInterfaceIsOptional() throws Exception {
		ServerUtil.stopServer();
		System.setProperty(ServerConfiguration.ADMIN_PORT, "");
		start();
		assertFalse(Files.exists(home().toPath().resolve(AdminClient.ACCESS_FILE)));
		commitElement(share("served"));
		refused("No running server found", "status");
	}

	// ---- users

	/**
	 * An administrator manages users and their roles.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void managesUsers() throws Exception {
		createAlice();
		final String project = projectId(share("roles")).getId();
		final ESUsersession alice = server.login("alice", PASSWORD);
		assertEquals(0, server.getRemoteProjects(alice).size());
		cli("user-role", "alice", "writer", project);
		assertEquals(1, server.getRemoteProjects(alice).size());
		assertEquals(List.of("writer: roles"), user("alice").get("roles"));
		cli("user-role", "alice", "reader", project);
		assertEquals(List.of("reader: roles"), user("alice").get("roles"));
		cli("user-role", "alice", "none", project);
		assertEquals(0, server.getRemoteProjects(alice).size());
		cli("user-role", "alice", "server-admin");
		refused("server administrator", "user-role", "alice", "reader", project);

		environment.put("EMFSTORE_NEW_PASSWORD", "another password");
		cli("user-password", "alice");
		server.login("alice", "another password");
		refused("already exists", "user-create", "alice");
		refused("no user bob", "user-delete", "bob");
		refused("super user", "user-delete", ServerUtil.superUser());
		refused("es.properties", "user-password", ServerUtil.superUser());
		cli("user-delete", "alice");
		assertEquals(1, list("users").size());
		// administrative calls leave no session behind
		assertEquals(1, list("sessions").size());
	}

	private Map<String, Object> user(String name) {
		for (final Map<String, Object> user : list("users")) {
			if (name.equals(user.get("name"))) {
				return user;
			}
		}
		throw new AssertionError(name);
	}

	/**
	 * A server that reads passwords from a file says so instead of storing one that nobody uses.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void explainsWherePasswordsAre() throws Exception {
		environment.put("EMFSTORE_NEW_PASSWORD", PASSWORD);
		assertEquals(Boolean.TRUE, object("user-create", "alice").get("canLogIn"));
		refused("password file", "user-password", "alice");
	}

	// ---- operating

	/**
	 * During maintenance nothing changes, reading goes on, and refused changes stay with the client.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void maintenanceRefusesChanges() throws Exception {
		final ESLocalProject project = share("maintained");
		assertEquals(Boolean.TRUE, object("maintenance", "on", "--message", "back at noon").get("quiet"));
		try {
			commitElement(project);
			fail("committed during maintenance");
		} catch (final ESServerMaintenanceException ex) {
			assertEquals("back at noon", ex.getMessage());
		}
		assertTrue(project.hasUncommitedChanges());
		try {
			share("new");
			fail("shared during maintenance");
		} catch (final ESException ex) {
			assertEquals("back at noon", ex.getMessage());
		}
		assertEquals(1, server.getRemoteProjects(admin).size());
		project.update(new NullProgressMonitor());

		cli("maintenance", "off");
		project.commit(new NullProgressMonitor());
		assertFalse(project.hasUncommitedChanges());
		assertEquals(1, project.getBaseVersion().getIdentifier());
	}

	/**
	 * A client in the middle of a sync finishes it; others have to wait.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void maintenanceLetsARunningSyncFinish() throws Exception {
		final ESLocalProject syncing = share("syncing");
		final ESLocalProject other = share("other");
		connection().acquireProjectLease(id(admin), projectId(syncing), 1000L);
		assertEquals(Boolean.FALSE, object("maintenance", "on", "--wait", "0").get("quiet"));
		commitElement(syncing);
		try {
			commitElement(other);
			fail("committed during maintenance");
		} catch (final ESServerMaintenanceException ex) {
			assertTrue(other.hasUncommitedChanges());
		}
	}

	/**
	 * A stuck client loses its lease, and a session can be ended.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void endsLeasesAndSessions() throws Exception {
		final String project = projectId(share("stuck")).getId();
		refused("Nobody holds", "lease-release", project);
		connection().acquireProjectLease(id(admin), projectId((ESLocalProject) ESWorkspaceProvider.INSTANCE
			.getWorkspace().getLocalProjects().get(0)), 1000L);
		final Map<String, Object> lease = list("leases").get(0);
		assertEquals("stuck", lease.get("name"));
		assertEquals(ServerUtil.superUser(), lease.get("user"));
		cli("lease-release", project);
		assertEquals(0, list("leases").size());

		final SessionId session = id(admin);
		cli("session-end", (String) list("sessions").get(0).get("session"));
		assertEquals(0, list("sessions").size());
		try {
			connection().getProjectList(session);
			fail("the session still works");
		} catch (final ESException ex) {
			refused("no session", "session-end", "000000000000");
		}
	}

	/**
	 * The audit log says who did what, without secrets.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void recordsWhatAdministratorsDo() throws Exception {
		createAlice();
		share("recorded");
		assertRefused(401, () -> as("mallory", "a guess").get("/admin/status"));
		final List<Map<String, Object>> entries = list("audit", "100");
		assertEntry(entries, "local administrator", "users/create", "{\"name\":\"alice\"}", "ok");
		assertEntry(entries, ServerUtil.superUser(), "createEmptyProject", "createProject", "recorded", "ok");
		assertEntry(entries, "mallory", "admin-login", null, "refused");
		final String log = Files.readString(home().toPath().resolve("audit").resolve("audit.log"));
		for (final String secret : List.of(PASSWORD, "a guess", id(admin).getId(), (String) access().get("token"),
			Files.readString(passwordFile().toPath()).trim())) {
			assertFalse(log.contains(secret));
		}
		assertEquals(2, list("audit", "2").size());
	}

	private static void assertEntry(List<Map<String, Object>> entries, String user, String action, String target,
		String result) {
		for (final Map<String, Object> entry : entries) {
			if (user.equals(entry.get("user")) && action.equals(entry.get("action"))
				&& (target == null || target.equals(entry.get("target"))) && result.equals(entry.get("result"))) {
				return;
			}
		}
		fail(action + " is missing in " + entries);
	}

	private static void assertEntry(List<Map<String, Object>> entries, String user, String action,
		String otherAction, String target, String result) {
		try {
			assertEntry(entries, user, action, target, result);
		} catch (final AssertionError ex) {
			assertEntry(entries, user, otherAction, target, result);
		}
	}

	/**
	 * The command stops the server after running syncs have finished.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void stopsTheServer() throws Exception {
		commitElement(share("kept"));
		assertEquals(Boolean.TRUE, object("shutdown", "--wait", "10").get("stopping"));
		final long deadline = System.currentTimeMillis() + 20000;
		while (EMFStoreController.getInstance() != null && System.currentTimeMillis() < deadline) {
			Thread.sleep(50);
		}
		assertNull(EMFStoreController.getInstance());
		refused("No running server found", "status");
		ServerUtil.stopServer();
		start();
		assertEquals(1L, list("projects").get(0).get("version"));
	}

	// ---- backups

	/**
	 * A backup made while clients commit restores to a server that works.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aBackupDuringCommitsRestores() throws Exception {
		final ESLocalProject project = share("backed up");
		commitElement(project);
		final AtomicBoolean committing = new AtomicBoolean(true);
		final ExecutorService executor = Executors.newSingleThreadExecutor();
		final List<Path> archives = new ArrayList<Path>();
		try {
			final Future<?> backups = executor.submit(() -> {
				final AdminClient client = AdminClient.local(home().toPath());
				do {
					final Map<?, ?> backup = (Map<?, ?>) client.post("/admin/backups", Json.object());
					archives.add(Path.of((String) backup.get("backup")));
					// In tests, the client's workspace is in the server's folder. Only its files may vanish.
					final Object warning = backup.get("warning");
					if (warning != null) {
						final String text = (String) warning;
						for (final String file : text.substring(text.indexOf('[') + 1, text.lastIndexOf(']')).split(", ")) {
							assertFalse(text, file.startsWith("project-") || file.startsWith("storage"));
						}
					}
				} while (committing.get() && archives.size() < 20);
				return null;
			});
			while (!backups.isDone() && project.getBaseVersion().getIdentifier() < 15) {
				commitElement(project);
			}
			committing.set(false);
			backups.get();
		} finally {
			executor.shutdown();
		}
		assertTrue("backups: " + archives.size(), archives.size() >= 2);
		assertEquals("rw-------",
			PosixFilePermissions.toString(Files.getPosixFilePermissions(archives.get(0))));
		final Path kept = temp.resolve("archives");
		Files.createDirectory(kept);
		for (final Path archive : archives) {
			Files.copy(archive, kept.resolve(archive.getFileName()));
		}
		int last = 0;
		for (final Path archive : List.of(archives.get(0), archives.get(archives.size() / 2),
			archives.get(archives.size() - 1))) {
			last = restoreAndCheck(kept.resolve(archive.getFileName()), last);
		}
	}

	/* The server's folder is fixed in a test, so its content is replaced by the restored one. */
	private int restoreAndCheck(Path archive, int atLeast) throws Exception {
		ServerUtil.stopServer();
		assertEquals(AdminCli.OK, run("verify", archive.toString()));
		final Path restored = temp.resolve("restored-" + archive.getFileName());
		assertEquals(AdminCli.OK, run("restore", archive.toString(), "--home", restored.toString()));
		assertFalse(Files.exists(restored.resolve(AdminClient.ACCESS_FILE)));
		assertFalse(Files.exists(restored.resolve("backups")));
		assertTrue(Files.exists(restored.resolve("audit").resolve("audit.log")));
		deleteServer();
		FileUtils.copyDirectory(restored.toFile(), home());
		start();
		final List<ESRemoteProject> projects = server.getRemoteProjects(admin);
		assertEquals(1, projects.size());
		final ESLocalProject checkout = projects.get(0).checkout("restored", admin, new NullProgressMonitor());
		final int version = checkout.getBaseVersion().getIdentifier();
		assertTrue(version + " >= " + atLeast, version >= Math.max(1, atLeast));
		assertEquals(version, checkout.getModelElements().size());
		commitElement(checkout);
		checkout.delete(new NullProgressMonitor());
		return version;
	}

	/**
	 * The latest backups are kept, and other files in the folder too.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void keepsTheLatestBackups() throws Exception {
		cli("backup");
		cli("backup");
		final Path other = home().toPath().resolve("backups").resolve("other.zip");
		Files.createFile(other);
		final Object latest = object("backup", "--keep", "2").get("backup");
		final List<Map<String, Object>> backups = list("backups");
		assertEquals(2, backups.size());
		assertEquals(latest, backups.get(0).get("file"));
		assertTrue(Files.exists(other));
		assertNotNull(object("status").get("lastBackup"));
	}

	/**
	 * Damage is found before anything is restored.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void doesNotRestoreADamagedBackup() throws Exception {
		share("damaged");
		final Path archive = Path.of((String) object("backup").get("backup"));
		final Path target = temp.resolve("target");

		Files.createDirectory(target);
		Files.writeString(target.resolve("mine.txt"), "mine");
		assertEquals(AdminCli.FAILED, run("restore", archive.toString(), "--home", target.toString()));
		assertTrue(errors, errors.contains("not empty"));
		assertEquals("mine", Files.readString(target.resolve("mine.txt")));
		Files.delete(target.resolve("mine.txt"));

		final long size = Files.size(archive);
		for (final long position : new long[] { 100, size / 4, size / 2, size - 30 }) {
			final Path copy = temp.resolve("copy" + position);
			Files.copy(archive, copy);
			try (RandomAccessFile file = new RandomAccessFile(copy.toFile(), "rw")) {
				file.seek(position);
				final int old = file.read();
				file.seek(position);
				file.write(old ^ 0x55);
			}
			assertEquals("position " + position, AdminCli.FAILED,
				run("restore", copy.toString(), "--home", target.toString()));
			assertEquals(0, target.toFile().list().length);
		}
		final Path shorter = temp.resolve("shorter");
		Files.write(shorter, java.util.Arrays.copyOf(Files.readAllBytes(archive), (int) (size / 2)));
		assertEquals(AdminCli.FAILED, run("verify", shorter.toString()));
	}

	/**
	 * An archive can't write outside the folder it is restored into.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void doesNotRestoreOutsideTheFolder() throws Exception {
		final Path source = temp.resolve("source");
		Files.createDirectory(source);
		Files.writeString(source.resolve("ab-evil"), "evil");
		final Path archive = temp.resolve("evil.zip");
		BackupArchive.write(source, archive, Json.object());
		final Path evil = temp.resolve("evil2.zip");
		try (java.util.zip.ZipFile in = new java.util.zip.ZipFile(archive.toFile());
			java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(Files.newOutputStream(evil))) {
			for (final java.util.zip.ZipEntry entry : Collections.list(in.entries())) {
				out.putNextEntry(new java.util.zip.ZipEntry(entry.getName().replace("ab-evil", "../evil")));
				out.write(new String(in.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8)
					.replace("ab-evil", "../evil").getBytes(StandardCharsets.UTF_8));
				out.closeEntry();
			}
		}
		assertEquals(AdminCli.FAILED, run("restore", evil.toString(), "--home", temp.resolve("in").toString()));
		assertTrue(errors, errors.contains("outside"));
		assertFalse(Files.exists(temp.resolve("evil")));
	}

	/** What isn't understood is not run. */
	@Test
	public void explainsWrongCommands() {
		assertEquals(AdminCli.OK, run());
		assertTrue(output, output.contains("Usage"));
		assertEquals(AdminCli.USAGE, run("frobnicate"));
		assertEquals(AdminCli.USAGE, run("status", "extra"));
		assertEquals(AdminCli.USAGE, run("backup", "--keep", "many"));
		assertEquals(AdminCli.USAGE, run("maintenance", "maybe"));
		assertEquals(AdminCli.USAGE, run("restore", "backup.zip"));
		assertEquals(AdminCli.USAGE, run("status", "--url", "https://localhost:1"));
	}
}
