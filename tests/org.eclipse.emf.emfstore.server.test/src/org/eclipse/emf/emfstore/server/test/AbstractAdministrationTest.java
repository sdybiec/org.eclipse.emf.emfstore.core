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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.admin.AdminCli;
import org.eclipse.emf.emfstore.internal.admin.AdminClient;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.CompressedFiles;
import org.eclipse.emf.emfstore.internal.server.PropertiesFile;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESHistoryTrimmedException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.junit.After;
import org.junit.Before;

/**
 * Starts a new server with an administration interface for each test, and has what tests of it share.
 */
public abstract class AbstractAdministrationTest {

	protected static final String PASSWORD = "her password";

	protected ConnectionManager oldConnection;
	protected AdminConnectionManager oldAdminConnection;
	protected ESServer server;
	protected ESUsersession admin;
	protected final Map<String, String> environment = new HashMap<String, String>();
	protected String output;
	protected String errors;
	protected Path temp;

	protected static File home() {
		return new File(ServerConfiguration.getServerHome());
	}

	protected static File passwordFile() {
		return new File(ServerConfiguration.getConfDirectory(), "initial-super-user-password.txt");
	}

	protected static void deleteServer() throws IOException {
		new File(ServerConfiguration.getServerKeyStorePath()).delete();
		ServerKeyStoreManager.getCertificateFile().delete();
		ServerKeyStoreManager.getNextCertificateFile().delete();
		new File(ServerConfiguration.getDefaultSPFVFilePath()).delete();
		new File(ServerConfiguration.getConfFile()).delete();
		passwordFile().delete();
		for (final File file : home().listFiles()) {
			if (file.getName().startsWith("project-") || file.getName().startsWith("storage.uss")
				|| "audit".equals(file.getName()) || "trash".equals(file.getName())
				 || "backups".equals(file.getName())) {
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

	/** Reads a stored file, which can be compressed. */
	protected static String read(Path file) throws IOException {
		try (InputStream in = CompressedFiles.open(file)) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	protected void start() throws Exception {
		server = ESServer.FACTORY.createAndStartLocalServer();
		admin = server.login(ServerUtil.superUser(),
			new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim());
	}

	protected void restartWith(String property, String value) throws Exception {
		ServerUtil.stopServer();
		PropertiesFile.update(new File(ServerConfiguration.getConfFile()), Collections.singletonMap(property, value));
		start();
	}

	protected void restartWith(Map<String, String> settings) throws Exception {
		ServerUtil.stopServer();
		PropertiesFile.update(new File(ServerConfiguration.getConfFile()), settings);
		start();
	}

	protected int run(String... arguments) {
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

	protected Object cli(String... arguments) {
		final List<String> all = new ArrayList<String>(List.of(arguments));
		all.addAll(List.of("--json", "--home", home().getPath()));
		final int code = run(all.toArray(new String[0]));
		assertEquals(errors, AdminCli.OK, code);
		return Json.parse(output);
	}

	@SuppressWarnings("unchecked")
	protected Map<String, Object> object(String... arguments) {
		return (Map<String, Object>) cli(arguments);
	}

	@SuppressWarnings("unchecked")
	protected List<Map<String, Object>> list(String... arguments) {
		return (List<Map<String, Object>>) cli(arguments);
	}

	protected void refused(String expected, String... arguments) {
		final List<String> all = new ArrayList<String>(List.of(arguments));
		all.addAll(List.of("--home", home().getPath()));
		assertEquals(AdminCli.FAILED, run(all.toArray(new String[0])));
		assertTrue(errors, errors.contains(expected));
	}

	protected ESLocalProject share(String name) throws ESException {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject(name);
		project.shareProject(admin, new NullProgressMonitor());
		return project;
	}

	protected static void commitElement(ESLocalProject project) throws ESException {
		Add.toProject(project, Create.testElement());
		project.commit(new NullProgressMonitor());
	}

	protected static ProjectId projectId(ESLocalProject project) {
		return ((ESLocalProjectImpl) project).toInternalAPI().getProjectId();
	}

	protected static SessionId id(ESUsersession session) {
		return ((ESUsersessionImpl) session).toInternalAPI().getSessionId();
	}

	protected static ConnectionManager connection() {
		return ESWorkspaceProviderImpl.getInstance().getConnectionManager();
	}

	protected void createAlice() throws Exception {
		restartWith(ServerConfiguration.AUTHENTICATION_POLICY, "model");
		environment.put("EMFSTORE_NEW_PASSWORD", PASSWORD);
		assertEquals(Boolean.TRUE, object("user-create", "alice").get("canLogIn"));
	}

	protected Map<String, Object> access() throws IOException {
		return Json.parseObject(Files.readString(home().toPath().resolve(AdminClient.ACCESS_FILE)));
	}

	protected AdminClient as(String user, String password) throws IOException {
		return AdminClient.remote((String) access().get("url"), (String) access().get("certificate"), user,
			password.toCharArray());
	}

	protected static void assertRefused(int status, Callable<?> call) throws Exception {
		try {
			call.call();
			fail("accepted");
		} catch (final AdminClient.Refused ex) {
			assertEquals(ex.getMessage(), status, ex.getStatus());
		}
	}

	protected ESRemoteProject remote() throws ESException {
		final List<ESRemoteProject> projects = server.getRemoteProjects(admin);
		assertEquals(1, projects.size());
		return projects.get(0);
	}

	/* each version of the test projects has as many elements as its number says */
	protected void assertComplete(int version) throws ESException, IOException {
		assertComplete(ESVersionSpec.FACTORY.createPRIMARY(version), version);
	}

	protected void assertComplete(ESPrimaryVersionSpec version, int elements) throws ESException, IOException {
		final ESLocalProject checkout = remote().checkout("version " + elements, admin, version,
			new NullProgressMonitor());
		assertEquals(elements, checkout.getModelElements().size());
		checkout.delete(new NullProgressMonitor());
	}

	protected void assertTrimmed(int version) throws ESException, IOException {
		try {
			assertComplete(version);
			fail("version " + version + " is still there");
		} catch (final ESHistoryTrimmedException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains("checked out again"));
		}
	}

	@SuppressWarnings("unchecked")
	protected Map<String, Object> trim(String... arguments) {
		final List<String> all = new ArrayList<String>(List.of("history-trim", "all"));
		all.addAll(List.of(arguments));
		return ((List<Map<String, Object>>) object(all.toArray(new String[0])).get("projects")).get(0);
	}

	@SuppressWarnings("unchecked")
	protected Map<String, Object> storage() {
		return ((List<Map<String, Object>>) object("storage").get("projects")).get(0);
	}

	protected ESLocalProject shareWithVersions(int count) throws ESException {
		final ESLocalProject project = share("trimmed");
		for (int i = 0; i < count; i++) {
			commitElement(project);
		}
		return project;
	}
}
