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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.client.model.AdminBroker;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.AdminBrokerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.server.PropertiesFile;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACGroup;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.AccesscontrolFactory;
import org.eclipse.emf.emfstore.internal.server.storage.ServerXMIResourceSetProvider;
import org.eclipse.emf.emfstore.server.ESServerURIUtil;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * What a server that runs for real has to get right: its files survive a crash and a failed save, a deleted user and a
 * changed password end the sessions, and a deleted project leaves no files. The tests run a server that stores its data
 * on disk.
 */
@SuppressWarnings("nls")
public class ServerAdministrationTest {

	private static final String STORAGE = "storage.uss";

	private ConnectionManager oldConnection;
	private AdminConnectionManager oldAdminConnection;
	private ESServer server;
	private ESUsersession admin;

	private static File home() {
		return new File(ServerConfiguration.getServerHome());
	}

	private static File passwordFile() {
		return new File(ServerConfiguration.getConfDirectory(), "initial-super-user-password.txt");
	}

	private static void deleteStorage() throws IOException {
		final File[] files = home().listFiles();
		if (files == null) {
			return;
		}
		for (final File file : files) {
			if (file.getName().startsWith("project-")) {
				FileUtils.deleteDirectory(file);
			} else if (file.getName().startsWith(STORAGE)) {
				Files.delete(file.toPath());
			}
		}
	}

	private static void deleteConfiguration() {
		new File(ServerConfiguration.getServerKeyStorePath()).delete();
		ServerKeyStoreManager.getCertificateFile().delete();
		new File(ServerConfiguration.getConfFile()).delete();
		passwordFile().delete();
		ServerConfiguration.setProperties(new java.util.Properties(), false);
		ServerKeyStoreManager.getInstance().unloadKeyStore();
	}

	/** Starts a new server. */
	@Before
	public void before() throws Exception {
		CommonUtil.setTesting(true);
		ServerUtil.stopServer();
		deleteConfiguration();
		deleteStorage();
		// earlier tests may have replaced the connections with mocks, which don't reach this server
		final ESWorkspaceProviderImpl workspace = ESWorkspaceProviderImpl.getInstance();
		oldConnection = workspace.getConnectionManager();
		oldAdminConnection = workspace.getAdminConnectionManager();
		workspace.setConnectionManager(new HttpConnectionManager());
		workspace.setAdminConnectionManager(new HttpAdminConnectionManager());
		start();
	}

	/** Leaves nothing for other tests. */
	@After
	public void after() throws Exception {
		AtomicFileGroup.setStepListener(null);
		for (final ESLocalProject project : new ArrayList<ESLocalProject>(
			ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects())) {
			project.delete(new NullProgressMonitor());
		}
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(oldConnection);
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(oldAdminConnection);
		ServerUtil.stopServer();
		deleteConfiguration();
		deleteStorage();
	}

	private void start() throws Exception {
		server = ESServer.FACTORY.createAndStartLocalServer();
		admin = server.login(ServerUtil.superUser(),
			new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim());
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

	// ---- saves

	/**
	 * A save that fails keeps the file it was going to replace.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aFailedSaveKeepsTheStorage() throws Exception {
		ServerUtil.stopServer();
		final File storage = new File(home(), STORAGE);
		final byte[] before = Files.readAllBytes(storage.toPath());

		final ResourceSet resourceSet = new ServerXMIResourceSetProvider().getResourceSet();
		final Resource resource = resourceSet.createResource(ESServerURIUtil.createServerSpaceURI());
		assertEquals(storage.getAbsolutePath(), new File(resourceSet.getURIConverter().normalize(resource.getURI())
			.toFileString()).getAbsolutePath());
		final ServerSpace space = ModelFactory.eINSTANCE.createServerSpace();
		resource.getContents().add(space);
		space.setResource(resource);
		// a member that isn't stored anywhere can't be written
		final ACGroup group = AccesscontrolFactory.eINSTANCE.createACGroup();
		group.getMembers().add(AccesscontrolFactory.eINSTANCE.createACUser());
		space.getGroups().add(group);
		try {
			space.save();
			fail("saved a reference to nothing");
		} catch (final IOException ex) {
			// expected
		}
		assertEquals(new String(before, StandardCharsets.UTF_8),
			new String(Files.readAllBytes(storage.toPath()), StandardCharsets.UTF_8));
	}

	/**
	 * Whenever a crash interrupts a commit, the restarted server has the project either before or after it.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aCrashDuringACommitLosesNothing() throws Exception {
		final ESLocalProject project = share("crash");
		commitElement(project);
		final File copies = Files.createTempDirectory("emfstore-crash").toFile();
		try {
			final List<File> crashes = new ArrayList<File>();
			final List<Throwable> failures = Collections.synchronizedList(new ArrayList<Throwable>());
			AtomicFileGroup.setStepListener(new Runnable() {
				public void run() {
					try {
						if (isSaving(home())) {
							final File copy = new File(copies, String.valueOf(crashes.size()));
							copyStorage(home(), copy);
							crashes.add(copy);
						}
					} catch (final IOException ex) {
						failures.add(ex);
					}
				}
			});
			commitElement(project);
			AtomicFileGroup.setStepListener(null);
			assertEquals(Collections.emptyList(), failures);
			assertTrue("a commit writes several files as one: " + crashes.size(), crashes.size() >= 3);

			// a crash before the group is complete leaves the marker out
			final File early = new File(copies, "early");
			copyStorage(crashes.get(0), early);
			for (final File folder : early.listFiles()) {
				new File(folder, AtomicFileGroup.MARKER).delete();
			}
			assertEquals(1, versionAfterCrash(early));
			for (final File crash : crashes) {
				assertEquals(2, versionAfterCrash(crash));
			}
		} finally {
			FileUtils.deleteDirectory(copies);
		}
	}

	/**
	 * After a restart the server reads old versions from its files, so these have to contain every change. 2.0.0 stored
	 * links to a resource that was only in memory.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void oldVersionsSurviveARestart() throws Exception {
		final ESLocalProject project = share("restart");
		commitElement(project);
		final ESLocalProject old = server.getRemoteProjects(admin).get(0).checkout("old", admin,
			new NullProgressMonitor());
		commitElement(project);
		commitElement(project);
		ServerUtil.stopServer();
		start();
		for (int version = 0; version <= 3; version++) {
			final ESLocalProject checkout = server.getRemoteProjects(admin).get(0).checkout("v" + version, admin,
				ESVersionSpec.FACTORY.createPRIMARY(version), new NullProgressMonitor());
			assertEquals(version, checkout.getModelElements().size());
		}
		old.update(new NullProgressMonitor());
		assertEquals(3, old.getModelElements().size());
	}

	private int versionAfterCrash(File crash) throws Exception {
		ServerUtil.stopServer();
		deleteStorage();
		copyStorage(crash, home());
		start();
		assertFalse("the restart cleans up", isSaving(home()));
		final List<ESRemoteProject> projects = server.getRemoteProjects(admin);
		assertEquals(1, projects.size());
		final ESLocalProject checkout = projects.get(0).checkout("after", admin, new NullProgressMonitor());
		final int version = checkout.getBaseVersion().getIdentifier();
		assertEquals(version, checkout.getModelElements().size());
		// and it goes on from there
		commitElement(checkout);
		assertEquals(version + 1, checkout.getBaseVersion().getIdentifier());
		checkout.delete(new NullProgressMonitor());
		return version;
	}

	private static boolean isSaving(File home) {
		for (final File folder : home.listFiles()) {
			if (folder.getName().startsWith("project-")) {
				for (final String name : folder.list()) {
					if (name.endsWith(AtomicFileGroup.STAGED_SUFFIX) || name.equals(AtomicFileGroup.MARKER)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static void copyStorage(File from, File to) throws IOException {
		for (final File file : from.listFiles()) {
			if (file.getName().startsWith("project-")) {
				FileUtils.copyDirectory(file, new File(to, file.getName()));
			} else if (file.getName().startsWith(STORAGE)) {
				FileUtils.copyFile(file, new File(to, file.getName()));
			}
		}
	}

	// ---- sessions

	private AdminBroker broker(ESUsersession session) throws ESException {
		return new AdminBrokerImpl(((ESUsersessionImpl) session).toInternalAPI().getServerInfo(), id(session));
	}

	private static SessionId id(ESUsersession session) {
		return ((ESUsersessionImpl) session).toInternalAPI().getSessionId();
	}

	private static boolean isAccepted(SessionId sessionId) {
		try {
			ESWorkspaceProviderImpl.getInstance().getConnectionManager().getProjectList(sessionId);
			return true;
		} catch (final ESException ex) {
			return false;
		}
	}

	private ACOrgUnitId createAlice() throws Exception {
		// check passwords against the server's data
		ServerUtil.stopServer();
		final File configuration = new File(ServerConfiguration.getConfFile());
		PropertiesFile.update(configuration, Collections.singletonMap(ServerConfiguration.AUTHENTICATION_POLICY, "model"));
		start();
		final ACOrgUnitId alice = broker(admin).createUser("alice");
		broker(admin).changeUser(alice, "alice", "her password");
		return alice;
	}

	/**
	 * Deleting a user ends the user's sessions.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void deletingAUserEndsTheSessions() throws Exception {
		final ACOrgUnitId alice = createAlice();
		final SessionId session = id(server.login("alice", "her password"));
		assertTrue(isAccepted(session));
		broker(admin).deleteUser(alice);
		assertFalse(isAccepted(session));
		assertTrue(isAccepted(id(admin)));
	}

	/**
	 * A new password set by an administrator ends the sessions that were opened with the old one.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aNewPasswordEndsTheSessions() throws Exception {
		final ACOrgUnitId alice = createAlice();
		final SessionId session = id(server.login("alice", "her password"));
		broker(admin).changeUser(alice, "alice", "another password");
		assertFalse(isAccepted(session));
		assertTrue(isAccepted(id(admin)));
		assertTrue(isAccepted(id(server.login("alice", "another password"))));
	}

	/**
	 * A user who changes the own password stays logged in with a new session; the old session ends.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void changingTheOwnPasswordKeepsTheUserLoggedIn() throws Exception {
		final ACOrgUnitId alice = createAlice();
		final ESUsersession session = server.login("alice", "her password");
		final SessionId old = id(session);
		final AdminBroker broker = broker(session);
		broker.changeUser(alice, "alice", "another password");
		assertFalse(isAccepted(old));
		assertTrue(session.isLoggedIn());
		assertTrue(isAccepted(id(session)));
		// the broker goes on too
		broker.changeUser(alice, "alice", "a third password");
		assertTrue(isAccepted(id(session)));
		// and so does the client after the server forgot the session
		ESWorkspaceProviderImpl.getInstance().getConnectionManager().logout(id(session));
		assertEquals(0, server.getRemoteProjects(session).size());
	}

	/**
	 * The user stays logged in as well if the server checks logins against a file, so against the old password.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void changingAPasswordThatIsNotUsedKeepsTheUserLoggedIn() throws Exception {
		final SessionId old = id(admin);
		final ACOrgUnitId own = ((ESUsersessionImpl) admin).toInternalAPI().getACUser().getId();
		broker(admin).changeUser(own, ServerUtil.superUser(), "not used");
		assertFalse(isAccepted(old));
		assertTrue(isAccepted(id(admin)));
	}

	// ---- attachments

	private static File folder(ESLocalProject project) {
		return new File(home(), "project-" + ((ESLocalProjectImpl) project).toInternalAPI().getProjectId().getId());
	}

	private ESLocalProject shareWithAttachment() throws Exception {
		final ESLocalProject project = share("attachment");
		final File file = File.createTempFile("attachment", ".txt");
		try {
			FileUtils.writeStringToFile(file, "attached", StandardCharsets.UTF_8);
			final ProjectSpace projectSpace = ((ESLocalProjectImpl) project).toInternalAPI();
			projectSpace.addFile(file);
			commitElement(project);
		} finally {
			file.delete();
		}
		assertEquals(1, attachments(folder(project)).size());
		return project;
	}

	private static Set<String> attachments(File folder) {
		final Set<String> result = new TreeSet<String>();
		final File[] files = new File(folder, "attachment").listFiles();
		if (files != null) {
			for (final File file : files) {
				if (file.isFile()) {
					result.add(file.getName());
				}
			}
		}
		return result;
	}

	/**
	 * Deleting a project with its files leaves nothing of it.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void deletingAProjectWithItsFilesLeavesNothing() throws Exception {
		final ESLocalProject other = shareWithAttachment();
		final ESLocalProject project = shareWithAttachment();
		final File folder = folder(project);
		ESWorkspaceProviderImpl.getInstance().getConnectionManager().deleteProject(id(admin),
			((ESLocalProjectImpl) project).toInternalAPI().getProjectId(), true);
		assertFalse(folder.exists());
		assertEquals(1, attachments(folder(other)).size());
		assertEquals(1, server.getRemoteProjects(admin).size());
	}

	/**
	 * Deleting a project without its files keeps the attachments, but not the model.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void deletingAProjectWithoutItsFilesKeepsTheAttachments() throws Exception {
		final ESLocalProject project = shareWithAttachment();
		final File folder = folder(project);
		ESWorkspaceProviderImpl.getInstance().getConnectionManager().deleteProject(id(admin),
			((ESLocalProjectImpl) project).toInternalAPI().getProjectId(), false);
		assertEquals(1, attachments(folder).size());
		assertEquals(Collections.singletonList("attachment"), java.util.Arrays.asList(folder.list()));
	}
}
