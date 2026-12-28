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
package org.eclipse.emf.emfstore.internal.client.test.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESReplica;
import org.eclipse.emf.emfstore.client.ESReplicaOptions;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.exceptions.ESCertificateException;
import org.eclipse.emf.emfstore.client.exceptions.ESLoginFailedException;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESServerImpl;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Runs {@code releng/proxy/nginx-read-only.conf} with nginx, between a replica and the server. Skipped where nginx or
 * openssl is missing, except on GitHub's build machines, which have both.
 */
public class ReadOnlyProxyTest extends AbstractHttpSyncTest {

	private static final String CONFIGURATION = "releng/proxy/nginx-read-only.conf"; //$NON-NLS-1$
	private static final String PROXY_CERTIFICATE = "the read-only proxy"; //$NON-NLS-1$
	private static final String CALLS = "/emfstore/v1/EmfStore/"; //$NON-NLS-1$
	private static final int BURST_OF_LOGINS = 30;

	@Rule
	public final TemporaryFolder temporary = new TemporaryFolder();

	private final List<ESReplica> replicas = new ArrayList<ESReplica>();
	private Path folder;
	private int port;
	private Process nginx;

	private static byte[] oldKeyStore;
	private static String oldAlias;

	/** Lets the server use a certificate as real servers make them. The one for tests expired in 2011. */
	@BeforeClass
	public static void replaceCertificate() throws Exception {
		final boolean installed = isInstalled("nginx", "-v") && isInstalled("openssl", "version"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		assertTrue("nginx and openssl belong to GitHub's Linux machines", installed || !isOnGitHub()); //$NON-NLS-1$
		assumeTrue("nginx and openssl are needed", installed); //$NON-NLS-1$

		oldKeyStore = Files.readAllBytes(keyStoreFile());
		oldAlias = ServerConfiguration.getProperties().getProperty(ServerConfiguration.KEYSTORE_ALIAS);
		ServerUtil.stopServer();
		ServerKeyStoreManager.getInstance().prepareNextCertificate(Collections.singletonList("localhost")); //$NON-NLS-1$
		ServerKeyStoreManager.getInstance().useNextCertificate();
		start();
	}

	@AfterClass
	public static void restoreCertificate() throws IOException {
		if (oldKeyStore == null) {
			return;
		}
		ServerUtil.stopServer();
		Files.write(keyStoreFile(), oldKeyStore);
		Files.deleteIfExists(ServerKeyStoreManager.getCertificateFile().toPath());
		ServerConfiguration.store(Collections.singletonMap(ServerConfiguration.KEYSTORE_ALIAS, oldAlias));
		ServerKeyStoreManager.getInstance().unloadKeyStore();
		oldKeyStore = null;
		// the client trusts the server that it starts
		start();
	}

	private static Path keyStoreFile() {
		return Path.of(ServerConfiguration.getServerKeyStorePath());
	}

	@Override
	@Before
	public void before() {
		super.before();
		try {
			folder = temporary.newFolder("nginx").toPath(); //$NON-NLS-1$
			// nginx started by root works as another user, who has to reach its folder
			for (Path open = folder; open.startsWith(temporary.getRoot().toPath()); open = open.getParent()) {
				open.toFile().setExecutable(true, false);
			}
			try (ServerSocket free = new ServerSocket(0)) {
				port = free.getLocalPort();
			}
			run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=localhost", "-addext", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$ //$NON-NLS-11$
				"subjectAltName=DNS:localhost", "-keyout", file("proxy.key"), "-out", file("proxy.crt")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
			KeyStoreManager.getInstance().addCertificate(PROXY_CERTIFICATE, file("proxy.crt")); //$NON-NLS-1$
			// the other tests name no certificate, which works only as long as there is a single one
			KeyStoreManager.getInstance().setDefaultCertificate(KeyStoreManager.LOCAL_SERVER_CERTIFICATE);
			startProxy("127.0.0.0/8"); //$NON-NLS-1$
			// not even an account that may write can do so through the proxy, but a site gets one that can only read
			admin().changeRole(bob().getProjectSpace().getProjectId(), userOf(alice()), Roles.reader());
		} catch (final Exception ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: whatever it is, the test can't run
			throw new IllegalStateException(ex);
		}
	}

	@Override
	@After
	public void after() {
		if (folder == null) {
			return;
		}
		try {
			for (final ESReplica replica : replicas) {
				replica.close();
			}
			stopProxy();
			KeyStoreManager.getInstance().removeCertificate(PROXY_CERTIFICATE);
			KeyStoreManager.getInstance().setDefaultCertificate(null);
		} catch (final ESCertificateException | InterruptedException ex) {
			throw new IllegalStateException(ex);
		} finally {
			super.after();
		}
	}

	@Test
	public void aReplicaFollowsWithOnlyTheCallsThatPass() throws Exception {
		commit("first"); //$NON-NLS-1$
		final ESReplica replica = open(PASSWORD);
		await("connected", replica::isConnected); //$NON-NLS-1$
		assertEquals(Set.of("first"), names(replica)); //$NON-NLS-1$

		// much sooner than by asking, which happens every five minutes
		awaitVersion(replica, commit("second")); //$NON-NLS-1$
		assertEquals(Set.of("first", "second"), names(replica)); //$NON-NLS-1$ //$NON-NLS-2$

		// longer than one heartbeat, so the signs of life get through too
		final Instant before = replica.getLastCurrent();
		await("later", () -> replica.getLastCurrent().isAfter(before.plusMillis(3 * HEARTBEAT_MS))); //$NON-NLS-1$
		assertNull(replica.getProblem());

		replica.close();
		// the replica logs out in the background, and nginx writes a call into its log when it has ended
		await("the end of the events and the logout", () -> passed().containsAll(Set.of("GET events", "POST logout"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		assertEquals("the list in the configuration is as short as it can be", allowed(), passed()); //$NON-NLS-1$
		assertEquals(Set.of(), refused());
	}

	@Test
	public void aReplicaSurvivesARestartOfTheProxyAndOfTheServer() throws Exception {
		final ESReplica replica = open(PASSWORD);
		await("connected", replica::isConnected); //$NON-NLS-1$

		stopProxy();
		await("disconnected", () -> !replica.isConnected()); //$NON-NLS-1$
		final int missed = commit("while the proxy was down"); //$NON-NLS-1$
		startProxy("127.0.0.0/8"); //$NON-NLS-1$
		awaitVersion(replica, missed);
		await("connected again", replica::isConnected); //$NON-NLS-1$

		ServerUtil.stopServer();
		await("disconnected", () -> !replica.isConnected()); //$NON-NLS-1$
		start();
		getSuperUsersession().refresh();
		bob().getSession().refresh();
		awaitVersion(replica, commit("after")); //$NON-NLS-1$
	}

	@Test
	public void nothingCanBeChangedEvenByAWriter() throws Exception {
		final ESUsersession writer = proxy().login("bob", PASSWORD); //$NON-NLS-1$
		final int projects = getServer().getRemoteProjects(getSuperUsersession()).size();
		final ESException refusal = assertThrows(ESException.class,
			() -> writer.getServer().createRemoteProject(writer, "not allowed", new NullProgressMonitor())); //$NON-NLS-1$
		assertTrue(refusal.toString(), refusal.getMessage().contains("403")); //$NON-NLS-1$
		assertEquals(projects, getServer().getRemoteProjects(getSuperUsersession()).size());

		// a commit through the proxy gets no further
		final int before = bob().getProjectSpace().getBaseVersion().getIdentifier();
		final ESLocalProject copy = getLocalProject().getRemoteProject().checkout("copy", writer, //$NON-NLS-1$
			new NullProgressMonitor());
		RunESCommand.run(() -> {
			copy.getModelElements().add(Create.testElement("not allowed")); //$NON-NLS-1$
			return null;
		});
		final ESException refusedCommit = assertThrows(ESException.class,
			() -> copy.commit(new NullProgressMonitor()));
		assertTrue(refusedCommit.toString(), refusedCommit.getMessage().contains("403")); //$NON-NLS-1$
		assertEquals(before, bob().getProjectSpace().resolveVersionSpec(Versions.createHEAD(), new NullProgressMonitor())
			.getIdentifier());
	}

	@Test
	public void otherAddressesAreRefused() throws Exception {
		assertEquals(403, status("POST " + CALLS + "createVersion")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(403, status("POST " + CALLS)); //$NON-NLS-1$
		assertEquals(403, status("POST /emfstore/v1/AdminEmfStore/logIn")); //$NON-NLS-1$
		assertEquals(403, status("GET /admin/status")); //$NON-NLS-1$
		assertEquals(403, status("GET /")); //$NON-NLS-1$
		// the right address, but the wrong method
		assertEquals(403, status("GET " + CALLS + "getProject")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(403, status("POST " + CALLS + "events")); //$NON-NLS-1$ //$NON-NLS-2$
		// two ways to read one address
		assertEquals(403, status("POST " + CALLS + "getChanges/../createVersion")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(403, status("POST " + CALLS + "createVersion;/getChanges")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(403, status("POST " + CALLS + "getChanges/createVersion")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(403, status("POST " + CALLS + "getChanges%2f..%2fcreateVersion")); //$NON-NLS-1$ //$NON-NLS-2$

		// These pass, as getChanges and nothing else. Without a session, the server refuses.
		final int direct = status("POST " + CALLS + "getChanges"); //$NON-NLS-1$ //$NON-NLS-2$
		assertTrue(String.valueOf(direct), direct != 403 && direct < 500);
		assertEquals(direct, status("POST " + CALLS + "createVersion/../getChanges")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(direct, status("POST " + CALLS + "%67etChanges")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(401, status("GET " + CALLS + "events?project=x")); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void aRequestIsSmall() throws Exception {
		assertEquals(413, status("POST " + CALLS + "logIn", "Content-Length: 1000000")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	@Test
	public void aWrongPasswordIsNamedAndGuessingIsSlowedDown() throws Exception {
		assertThrows(ESLoginFailedException.class, () -> open("wrong")); //$NON-NLS-1$
		int slowedDown = 0;
		for (int i = 0; i < BURST_OF_LOGINS; i++) {
			if (status("POST " + CALLS + "logIn") == 429) { //$NON-NLS-1$ //$NON-NLS-2$
				slowedDown++;
			}
		}
		assertTrue("only logins that came too fast", slowedDown > 0 && slowedDown < BURST_OF_LOGINS); //$NON-NLS-1$
		assertTrue("other calls go on", status("POST " + CALLS + "getChanges") != 429); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	@Test
	public void otherMachinesAreRefused() throws Exception {
		stopProxy();
		startProxy("192.0.2.0/24"); //$NON-NLS-1$
		assertEquals(403, status("POST " + CALLS + "logIn")); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void aServerWithAnotherCertificateIsRefused() throws Exception {
		stopProxy();
		Files.copy(folder.resolve("proxy.crt"), folder.resolve("emfstoreServer.crt"), //$NON-NLS-1$ //$NON-NLS-2$
			StandardCopyOption.REPLACE_EXISTING);
		startNginx();
		assertEquals(502, status("POST " + CALLS + "logIn")); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private int commit(String name) throws ESException {
		bob().addElement(name);
		return bob().commit().getIdentifier();
	}

	private ESServer proxy() {
		// the certificate of the server, not of the proxy: the client encrypts the password with it
		return ESServer.FACTORY.createServer("proxy", "localhost", port, //$NON-NLS-1$ //$NON-NLS-2$
			KeyStoreManager.LOCAL_SERVER_CERTIFICATE);
	}

	private ESReplica open(String password) throws ESException {
		final ESReplica replica = proxy().openReplica(bob().getProjectSpace().getProjectId().getId(), "alice", password, //$NON-NLS-1$
			new ESReplicaOptions().setCollectMs(0), new NullProgressMonitor());
		replicas.add(replica);
		return replica;
	}

	private static Set<String> names(ESReplica replica) {
		return replica.read(model -> model.getAllModelElementsByClass(TestElement.class).stream()
			.map(TestElement::getName).collect(Collectors.toSet()));
	}

	private static void awaitVersion(ESReplica replica, int version) throws Exception {
		await("version " + version, () -> replica.getVersion().getIdentifier() == version); //$NON-NLS-1$
	}

	// ---- nginx

	private void startProxy(String mayConnect) throws Exception {
		Files.copy(ServerKeyStoreManager.getCertificateFile().toPath(), folder.resolve("emfstoreServer.crt"), //$NON-NLS-1$
			StandardCopyOption.REPLACE_EXISTING);
		String text = Files.readString(repository().resolve(CONFIGURATION));
		text = replace(text, "listen 443 ssl;", "listen 127.0.0.1:" + port + " ssl;"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		text = replace(text, "192.0.2.0/24", mayConnect); //$NON-NLS-1$
		text = replace(text, "server emfstore.internal:8080;", "server 127.0.0.1:" //$NON-NLS-1$ //$NON-NLS-2$
			+ ESServerImpl.class.cast(getServer()).toInternalAPI().getPort() + ';');
		text = replace(text, "emfstore.internal;", "localhost;"); //$NON-NLS-1$ //$NON-NLS-2$
		text = replace(text, "/etc/nginx/emfstore/", folder + "/"); //$NON-NLS-1$ //$NON-NLS-2$
		Files.writeString(folder.resolve("read-only.conf"), text); //$NON-NLS-1$

		final StringBuilder main = new StringBuilder("daemon off;\nworker_processes 1;\npid nginx.pid;\nevents {}\nhttp {\n"); //$NON-NLS-1$
		main.append("log_format calls '$status $request_method $uri';\naccess_log access.log calls;\n"); //$NON-NLS-1$
		for (final String kind : Arrays.asList("client_body", "proxy", "fastcgi", "uwsgi", "scgi")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
			main.append(kind).append("_temp_path ").append(kind).append(";\n"); //$NON-NLS-1$ //$NON-NLS-2$
		}
		main.append("include read-only.conf;\n}\n"); //$NON-NLS-1$
		Files.writeString(folder.resolve("nginx.conf"), main); //$NON-NLS-1$
		startNginx();
	}

	private void startNginx() throws Exception {
		Files.writeString(folder.resolve("error.log"), ""); //$NON-NLS-1$ //$NON-NLS-2$
		nginx = new ProcessBuilder("nginx", "-p", folder + "/", "-c", file("nginx.conf"), "-e", "error.log") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
			.redirectErrorStream(true).redirectOutput(folder.resolve("output.log").toFile()).start(); //$NON-NLS-1$
		await("nginx", () -> { //$NON-NLS-1$
			assertTrue(Files.readString(folder.resolve("output.log")) + Files.readString(folder.resolve("error.log")), //$NON-NLS-1$ //$NON-NLS-2$
				nginx.isAlive());
			try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
				return true;
			} catch (final IOException ex) {
				return false;
			}
		});
	}

	private void stopProxy() throws InterruptedException {
		if (nginx != null) {
			// the main process ends the others
			nginx.destroy();
			assertTrue("nginx doesn't stop", nginx.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
			nginx = null;
		}
	}

	private static String replace(String text, String placeholder, String value) {
		assertTrue(placeholder, text.contains(placeholder));
		return text.replace(placeholder, value);
	}

	private Set<String> allowed() throws IOException {
		final Matcher matcher = Pattern.compile("\"(\\w+) " + CALLS + "(\\w+)\"") //$NON-NLS-1$ //$NON-NLS-2$
			.matcher(Files.readString(repository().resolve(CONFIGURATION)));
		final Set<String> result = new TreeSet<String>();
		while (matcher.find()) {
			result.add(matcher.group(1) + ' ' + matcher.group(2));
		}
		assertFalse(result.isEmpty());
		return result;
	}

	private Set<String> passed() throws IOException {
		return logged("200 "); //$NON-NLS-1$
	}

	private Set<String> refused() throws IOException {
		return logged("403 "); //$NON-NLS-1$
	}

	private Set<String> logged(String status) throws IOException {
		return Files.readAllLines(folder.resolve("access.log")).stream().filter(line -> line.startsWith(status)) //$NON-NLS-1$
			.map(line -> line.substring(status.length()).replace(CALLS, "")) //$NON-NLS-1$
			.collect(Collectors.toCollection(TreeSet::new));
	}

	/* Sends the address as it is. Java's own client would tidy it up. */
	private int status(String request, String... headers) throws Exception {
		try (Socket socket = KeyStoreManager.getInstance().getSSLContext().getSocketFactory().createSocket("localhost", //$NON-NLS-1$
			port)) {
			socket.setSoTimeout(TIMEOUT_MS);
			final String length = request.startsWith("POST") && headers.length == 0 ? "Content-Length: 0\r\n" : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			final String more = Arrays.stream(headers).map(header -> header + "\r\n").collect(Collectors.joining()); //$NON-NLS-1$
			socket.getOutputStream().write((request + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n" + length + more //$NON-NLS-1$
				+ "\r\n").getBytes(StandardCharsets.US_ASCII)); //$NON-NLS-1$
			final String answer = new BufferedReader(
				new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
			return Integer.parseInt(answer.split(" ")[1]); //$NON-NLS-1$
		}
	}

	private String file(String name) {
		return folder.resolve(name).toString();
	}

	private static Path repository() {
		Path candidate = new File("").getAbsoluteFile().toPath(); //$NON-NLS-1$
		while (!Files.exists(candidate.resolve(CONFIGURATION))) {
			candidate = candidate.getParent();
			assertTrue(CONFIGURATION + " not found", candidate != null); //$NON-NLS-1$
		}
		return candidate;
	}

	private static boolean isOnGitHub() {
		return "true".equals(System.getenv("GITHUB_ACTIONS")) //$NON-NLS-1$ //$NON-NLS-2$
			&& "Linux".equals(System.getProperty("os.name")); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private static boolean isInstalled(String... command) {
		try {
			run(command);
			return true;
		} catch (final IOException ex) {
			return false;
		}
	}

	private static void run(String... command) throws IOException {
		final Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
		final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		try {
			if (process.waitFor() != 0) {
				throw new IOException(output);
			}
		} catch (final InterruptedException ex) {
			throw new IOException(ex);
		}
	}
}
