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
package org.eclipse.emf.emfstore.internal.client.test.migration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.filetransfer.FileDownloadStatus;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.model.FileIdentifier;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TypeWithFeatureMapContainment;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Opens a server folder and a client workspace that EMFStore 1.9.0 wrote. The data comes from the class DataGenerator on
 * the branch baseline-1.9.0; the texts in the folder expected say what 1.9.0 had in memory when it wrote it.
 */
@SuppressWarnings("nls")
public class Emfstore1DataTest {

	private static final String DATA = "emfstore-1.9.0-data.zip";

	private final Map<String, String> expected = new HashMap<String, String>();
	private File client;
	private File server;
	private ConnectionManager connectionManager;
	private AdminConnectionManager adminConnectionManager;

	/**
	 * Puts the old data where client and server look for theirs.
	 *
	 * @throws Exception if that fails
	 */
	@Before
	public void before() throws Exception {
		CommonUtil.setTesting(true);
		ServerUtil.stopServer();
		connectionManager = ESWorkspaceProviderImpl.getInstance().getConnectionManager();
		adminConnectionManager = ESWorkspaceProviderImpl.getInstance().getAdminConnectionManager();
		// other tests leave their mocks
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(new HttpConnectionManager());
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(new HttpAdminConnectionManager());
		ESWorkspaceProviderImpl.getInstance().dispose();
		client = new File(Configuration.getFileInfo().getWorkspaceDirectory());
		server = new File(ServerConfiguration.getServerHome());
		clean();
		try (InputStream in = getClass().getResourceAsStream(DATA); ZipInputStream zip = new ZipInputStream(in)) {
			for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
				if (entry.isDirectory()) {
					continue;
				}
				final String[] path = entry.getName().split("/", 2);
				if ("expected".equals(path[0])) {
					expected.put(path[1].replace(".txt", ""), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
				} else if ("client".equals(path[0]) || "server".equals(path[0])) {
					final File file = new File("client".equals(path[0]) ? client : server, path[1]);
					file.getParentFile().mkdirs();
					Files.write(file.toPath(), zip.readAllBytes());
				}
			}
		}
		KeyStoreManager.getInstance().reloadKeyStore();
	}

	private void clean() throws IOException {
		FileUtils.cleanDirectory(client);
		FileUtils.cleanDirectory(server);
		ServerConfiguration.setProperties(new java.util.Properties(), false);
		ServerKeyStoreManager.getInstance().unloadKeyStore();
	}

	/**
	 * Leaves an empty workspace and server for the next test.
	 *
	 * @throws Exception if that fails
	 */
	@After
	public void after() throws Exception {
		ServerUtil.stopServer();
		ESWorkspaceProviderImpl.getInstance().dispose();
		clean();
		KeyStoreManager.getInstance().setupKeys();
		KeyStoreManager.getInstance().reloadKeyStore();
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(connectionManager);
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(adminConnectionManager);
		ESWorkspaceProviderImpl.getInstance().load();
	}

	private static ESLocalProject localProject(String name) {
		for (final ESLocalProject project : ESWorkspaceProviderImpl.getInstance().getWorkspace().getLocalProjects()) {
			if (name.equals(project.getProjectName())) {
				return project;
			}
		}
		throw new AssertionError("No project " + name);
	}

	private static TestElement element(ESLocalProject project, String name) {
		for (final TestElement element : project.getAllModelElementsByClass(TestElement.class)) {
			if (name.equals(element.getName())) {
				return element;
			}
		}
		throw new AssertionError("No element " + name);
	}

	/**
	 * Every version, branch and tag can be checked out, which also compares the checksum 1.9.0 stored; users log in with
	 * their passwords, and the configuration no longer has any in plain text.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void serverDataOpens() throws Exception {
		ESWorkspaceProviderImpl.getInstance().load();
		final ESServer server = ESServer.FACTORY.createAndStartLocalServer();
		final ESUsersession session = server.login("super", "super");
		final ESRemoteProject remote = remoteProject(server, session, "Library");

		final Map<String, ESVersionSpec> versions = new TreeMap<String, ESVersionSpec>();
		for (final int version : new int[] { 0, 1, 2, 3, 5 }) {
			versions.put("trunk-" + version, ESVersionSpec.FACTORY.createPRIMARY("trunk", version));
		}
		versions.put("branch", ESVersionSpec.FACTORY.createBRANCH("experiment"));
		for (final Map.Entry<String, ESVersionSpec> version : versions.entrySet()) {
			final ESLocalProject copy = remote.checkout(version.getKey(), session,
				remote.resolveVersionSpec(session, version.getValue(), new NullProgressMonitor()),
				new NullProgressMonitor());
			assertEquals(version.getKey(), expected.get(version.getKey()), dump(copy));
		}
		assertEquals(3, remote.resolveVersionSpec(session, ESVersionSpec.FACTORY.createTAG("release", "trunk"),
			new NullProgressMonitor()).getIdentifier());

		final ESUsersession bob = server.login("bob", "b\u00fcro 1");
		assertEquals("member of a group that can read", 1, server.getRemoteProjects(bob).size());
		final ESUsersession alice = server.login("alice", "wonderland");
		final ESLocalProject copy = server.getRemoteProjects(alice).get(0).checkout("for alice", alice,
			new NullProgressMonitor());
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				element(copy, "element 10").setName("changed with 2.0");
				return null;
			}
		});
		assertEquals(6, copy.commit("With 2.0", null, new NullProgressMonitor()).getIdentifier());
		try {
			server.login("alice", "Wonderland");
			fail("wrong password");
		} catch (final ESException ex) {
			// expected
		}
		final File conf = new File(ServerConfiguration.getConfDirectory());
		final String users = FileUtils.readFileToString(new File(conf, "user.properties"));
		assertTrue(users, users.contains("# the team"));
		assertFalse(users, users.contains("wonderland"));
	}

	/**
	 * A workspace with changes that were never sent opens, keeps them, and syncs.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void clientWorkspaceOpensAndSyncs() throws Exception {
		ESWorkspaceProviderImpl.getInstance().load();
		assertEquals(expected.get("trunk-5"), dump(localProject("Library")));
		assertEquals(expected.get("branch"), dump(localProject("Branch")));
		final ESLocalProject copy = localProject("Alice's copy");
		assertEquals(expected.get("offline"), dump(copy));
		// the workspace is not where 1.9.0 had it, and names the old path of the changes
		assertTrue(copy.hasUncommitedChanges());
		assertEquals(3, copy.getBaseVersion().getIdentifier());

		ESServer.FACTORY.createAndStartLocalServer();
		final ESUsersession session = copy.getUsersession();
		assertEquals("alice", session.getUsername());
		final ESUsersession fresh = session.getServer().login("alice", "wonderland");
		useSession(copy, fresh);
		copy.sync(null, new NullProgressMonitor());
		assertFalse(copy.hasUncommitedChanges());
		assertEquals(6, copy.getBaseVersion().getIdentifier());
		element(copy, "changed offline");
		element(copy, "added offline");
		final String attachment = expected.get("attachment-id");
		assertTrue(dump(copy).contains("attachment " + attachment));

		final FileIdentifier identifier = ModelFactory.eINSTANCE.createFileIdentifier();
		identifier.setIdentifier(attachment);
		final FileDownloadStatus status = ((ESLocalProjectImpl) copy).toInternalAPI().getFile(identifier);
		assertEquals("an attached file\n", FileUtils.readFileToString(status.getTransferredFile(true)));

		final ESLocalProject library = localProject("Library");
		useSession(library, library.getUsersession().getServer().login("super", "super"));
		library.update(new NullProgressMonitor());
		assertEquals(dump(copy), dump(library));
	}

	/**
	 * 1.9.0 saved no ids for elements in feature maps. The server, the copy that shared the project and a new checkout
	 * must agree on them, or changes to those elements would not reach the others. 1.9.0 gave each copy it checked out
	 * ids of its own, so such a copy must be checked out again: it refuses to update and stays as it was.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void featureMapsKeepWorking() throws Exception {
		ESWorkspaceProviderImpl.getInstance().load();
		final ESLocalProject maps = localProject("Feature maps");
		assertEquals(expected.get("maps-1"), dump(maps));

		final ESServer server = ESServer.FACTORY.createAndStartLocalServer();
		final ESUsersession session = server.login("super", "super");
		useSession(maps, maps.getUsersession().getServer().login("super", "super"));
		final ESRemoteProject remote = remoteProject(server, session, "Feature maps");
		for (int version = 0; version < 2; version++) {
			final String name = "maps-" + version;
			assertEquals(expected.get(name), dump(remote.checkout(name, session,
				ESVersionSpec.FACTORY.createPRIMARY("trunk", version), new NullProgressMonitor())));
		}

		final ESLocalProject other = remote.checkout("other", session, new NullProgressMonitor());
		for (final String name : new String[] { "shared entry 2", "added entry 1" }) {
			assertEquals(name, maps.getModelElementId(featureMapElement(maps, name)).getId(),
				other.getModelElementId(featureMapElement(other, name)).getId());
			rename(featureMapElement(maps, name), "changed " + name);
		}
		maps.commit("Change elements in feature maps", null, new NullProgressMonitor());
		other.update(new NullProgressMonitor());
		featureMapElement(other, "changed shared entry 2");
		featureMapElement(other, "changed added entry 1");
		assertEquals(dump(maps), dump(other));

		final ESLocalProject checkedOutBefore = localProject("Checked out feature maps");
		useSession(checkedOutBefore, checkedOutBefore.getUsersession().getServer().login("super", "super"));
		final String before = dump(checkedOutBefore);
		try {
			checkedOutBefore.update(new NullProgressMonitor());
			fail("its ids differ");
		} catch (final ESException ex) {
			assertEquals(before, dump(checkedOutBefore));
		}
	}

	private static void rename(final TypeWithFeatureMapContainment element, final String name) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				element.setName(name);
				return null;
			}
		});
	}

	private static ESRemoteProject remoteProject(ESServer server, ESUsersession session, String name)
		throws ESException {
		for (final ESRemoteProject project : server.getRemoteProjects(session)) {
			if (name.equals(project.getProjectName())) {
				return project;
			}
		}
		throw new AssertionError("No project " + name);
	}

	/* what a user does in the login dialog that opens for a session without a password */
	private static void useSession(final ESLocalProject project, final ESUsersession session) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				((ESLocalProjectImpl) project).toInternalAPI()
					.setUsersession(((ESUsersessionImpl) session).toInternalAPI());
				return null;
			}
		});
	}

	private static TypeWithFeatureMapContainment featureMapElement(ESLocalProject project, String name) {
		for (final TypeWithFeatureMapContainment element : project
			.getAllModelElementsByClass(TypeWithFeatureMapContainment.class)) {
			if (name.equals(element.getName())) {
				return element;
			}
		}
		throw new AssertionError("No element " + name);
	}

	/* one line per element and feature, in an order that doesn't depend on hashes or on the version of EMFStore */
	private static String dump(ESLocalProject project) {
		final Map<EObject, String> ids = new HashMap<EObject, String>();
		int root = 0;
		for (final EObject element : project.getModelElements()) {
			nameElements(project, element, "root" + root++, ids);
		}
		final SortedMap<String, String> lines = new TreeMap<String, String>();
		for (final Map.Entry<EObject, String> entry : ids.entrySet()) {
			lines.put(entry.getValue(), describe(entry.getKey(), ids));
		}
		final StringBuilder result = new StringBuilder();
		for (final Map.Entry<String, String> line : lines.entrySet()) {
			result.append(line.getKey()).append(' ').append(line.getValue()).append('\n');
		}
		return result.toString();
	}

	private static void nameElements(ESLocalProject project, EObject element, String path, Map<EObject, String> ids) {
		// 1.9.0 has no lasting ids for elements in feature maps
		final boolean noId = element instanceof Map.Entry
			|| element.eContainmentFeature() != null && element.eContainmentFeature().isVolatile();
		final ESModelElementId id = noId ? null : project.getModelElementId(element);
		ids.put(element, id == null ? path : id.getId());
		int child = 0;
		for (final EObject content : element.eContents()) {
			nameElements(project, content, ids.get(element) + '/' + child++, ids);
		}
	}

	private static String describe(EObject element, Map<EObject, String> ids) {
		final StringBuilder result = new StringBuilder(element.eClass().getName());
		for (final EStructuralFeature feature : element.eClass().getEAllStructuralFeatures()) {
			if (feature.isDerived() || feature.isTransient() || !element.eIsSet(feature)) {
				continue;
			}
			result.append(' ').append(feature.getName()).append('=');
			final Object value = element.eGet(feature);
			if (value instanceof FeatureMap) {
				for (final FeatureMap.Entry entry : (FeatureMap) value) {
					result.append('[').append(entry.getEStructuralFeature().getName()).append(':')
						.append(name(entry.getValue(), ids)).append(']');
				}
			} else if (feature.isMany()) {
				for (final Object item : (Iterable<?>) value) {
					result.append('[').append(name(item, ids)).append(']');
				}
			} else {
				result.append(name(value, ids));
			}
		}
		return result.toString().replace("\n", "\\n");
	}

	private static String name(Object value, Map<EObject, String> ids) {
		return value instanceof EObject ? ids.get(value) : String.valueOf(value);
	}
}
