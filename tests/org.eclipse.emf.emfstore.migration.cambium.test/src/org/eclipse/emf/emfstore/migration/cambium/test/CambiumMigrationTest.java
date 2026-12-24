/*
 * Copyright (c) 2026 Bindery contributors.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.emf.emfstore.migration.cambium.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrationException;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.exceptions.FatalESException;
import org.eclipse.emf.emfstore.internal.server.startup.MigrationManager;
import org.eclipse.emf.emfstore.internal.server.storage.ServerXMIResourceSetProvider;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;
import org.eclipse.emf.emfstore.migration.cambium.CambiumMigrator;
import org.eclipse.emf.emfstore.migration.cambium.CambiumUpgraders;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.junit.After;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;

/**
 * Upgrades projects of a tracker model that a server stored, and a client's local copy with uncommitted changes.
 */
@SuppressWarnings({ "restriction", "nls" })
public class CambiumMigrationTest {

	private static final NullProgressMonitor MONITOR = new NullProgressMonitor();

	private final CambiumUpgraders upgraders = new CambiumUpgraders();
	private TrackerEvolution tracker;
	private TrackerEvolution.Version old;
	private TrackerEvolution.Version current;
	private ConnectionManager oldConnection;
	private AdminConnectionManager oldAdminConnection;
	private ESServer server;
	private ESUsersession admin;
	private Path backups;

	private static File home() {
		return new File(ServerConfiguration.getServerHome());
	}

	private static File passwordFile() {
		return new File(ServerConfiguration.getConfDirectory(), "initial-super-user-password.txt");
	}

	private static void deleteServer() throws IOException {
		final File[] files = home().listFiles();
		if (files != null) {
			for (final File file : files) {
				if (file.getName().startsWith("project-")) {
					FileUtils.deleteDirectory(file);
				} else if (file.getName().startsWith("storage.uss")) {
					Files.delete(file.toPath());
				}
			}
		}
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
		tracker = TrackerEvolution.get();
		old = tracker.version(TrackerEvolution.OLD);
		current = tracker.version(TrackerEvolution.NEW);
		upgraders.register(tracker.upgrader());
		ServerUtil.stopServer();
		deleteServer();
		final ESWorkspaceProviderImpl workspace = ESWorkspaceProviderImpl.getInstance();
		oldConnection = workspace.getConnectionManager();
		oldAdminConnection = workspace.getAdminConnectionManager();
		workspace.setConnectionManager(new HttpConnectionManager());
		workspace.setAdminConnectionManager(new HttpAdminConnectionManager());
		backups = Files.createTempDirectory("emfstore-migration");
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
		deleteServer();
		TrackerEvolution.computing = false;
		FileUtils.deleteDirectory(backups.toFile());
	}

	private void start() throws Exception {
		server = ESServer.FACTORY.createAndStartLocalServer();
		admin = server.login(ServerUtil.superUser(),
			new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim());
	}

	private static ResourceSet resourceSet(final Path home) {
		final ResourceSet result = new ServerXMIResourceSetProvider().getResourceSet();
		result.setURIConverter(new XMIServerURIConverter() {
			@Override
			protected String getServerHome() {
				return home.toString() + File.separatorChar;
			}
		});
		return result;
	}

	private List<String> migrate() throws FatalESException {
		return MigrationManager.migrate(resourceSet(home().toPath()), new CambiumMigrator(upgraders), backups, false);
	}

	private List<String> warnings() throws FatalESException {
		final List<String> result = Collections.synchronizedList(new ArrayList<String>());
		final ILogListener listener = (status, plugin) -> {
			if (status.getSeverity() == IStatus.WARNING) {
				result.add(status.getMessage());
			}
		};
		Platform.addLogListener(listener);
		try {
			assertEquals(1, migrate().size());
		} finally {
			Platform.removeLogListener(listener);
		}
		return result;
	}

	private interface Edit {
		void run() throws Exception;
	}

	private static void edit(Edit edit) throws Exception {
		RunESCommand.WithException.runWithResult(Exception.class, new Callable<Object>() {
			public Object call() throws Exception {
				edit.run();
				return null;
			}
		});
	}

	private static FeatureMap log(EObject issue) {
		return (FeatureMap) issue.eGet(issue.eClass().getEStructuralFeature("log"));
	}

	private static void log(EObject issue, String feature, Object value) {
		log(issue).add(issue.eClass().getEStructuralFeature(feature), value);
	}

	/** The entries of an issue's feature map, with the title of each child. */
	private static List<String> entries(EObject issue) {
		final List<String> result = new ArrayList<String>();
		for (final FeatureMap.Entry entry : log(issue)) {
			final Object value = entry.getValue();
			result.add(entry.getEStructuralFeature().getName() + "="
				+ (value instanceof EObject ? ((EObject) value).eGet(((EObject) value).eClass().getEStructuralFeature(0))
					: value));
		}
		return result;
	}

	private EObject issue(ESLocalProject project, int index) {
		return old.issuesOf(project.getModelElements().get(0)).get(index);
	}

	/** Shares a board at the old version. */
	private ESLocalProject share(String... titles) throws Exception {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("tracker");
		edit(() -> project.getModelElements().add(old.newBoard("board", titles)));
		project.shareProject(admin, MONITOR);
		return project;
	}

	private void deleteLocalProjects() throws Exception {
		for (final ESLocalProject project : new ArrayList<ESLocalProject>(
			ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects())) {
			project.delete(MONITOR);
		}
	}

	private ESRemoteProject remote() throws ESException {
		return server.getRemoteProjects(admin).get(0);
	}

	private ESLocalProject checkout(int version) throws ESException {
		return checkout(version, "trunk");
	}

	private ESLocalProject checkout(int version, String branch) throws ESException {
		return remote().checkout("version " + version, admin, ESVersionSpec.FACTORY.createPRIMARY(branch, version),
			MONITOR);
	}

	/**
	 * States, history and checksums are upgraded, so that old versions can be checked out, updated and changed.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesProjectsAndTheirHistory() throws Exception {
		final ESLocalProject project = share("One", "Two");
		edit(() -> {
			issue(project, 0).eSet(old.title(), "First");
			issue(project, 1).eSet(old.notes(), "dropped");
		});
		project.commit(MONITOR);
		edit(() -> old.issuesOf(project.getModelElements().get(0)).add(old.newIssue("Three")));
		project.commit(MONITOR);
		// a version whose only change is dropped
		edit(() -> issue(project, 1).eSet(old.notes(), "dropped too"));
		project.commit(MONITOR);
		deleteLocalProjects();
		ServerUtil.stopServer();

		assertEquals(Collections.emptyList(), warnings());
		assertEquals("a second run finds nothing older", 0, migrate().size());

		start();
		final ESLocalProject first = checkout(1);
		final EObject board = first.getModelElements().get(0);
		assertEquals(TrackerEvolution.NEW, board.eClass().getEPackage().getNsURI());
		assertEquals(Arrays.asList("First", "Two"), current.titlesOf(board));
		first.update(MONITOR);
		assertEquals(Arrays.asList("First", "Two", "Three"), current.titlesOf(first.getModelElements().get(0)));
		edit(() -> current.issuesOf(first.getModelElements().get(0)).get(0).eSet(current.title(), "after"));
		first.commit(MONITOR);
		assertEquals(Arrays.asList("after", "Two", "Three"),
			current.titlesOf(checkout(4).getModelElements().get(0)));
	}

	/**
	 * Versions on a branch build on the version where it starts, not on the one with the number before.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesBranches() throws Exception {
		final ESLocalProject project = share("One");
		final ESLocalProject other = remote().checkout("other", admin, MONITOR);
		edit(() -> old.issuesOf(project.getModelElements().get(0)).add(old.newIssue("Trunk")));
		project.commit(MONITOR);
		edit(() -> old.issuesOf(other.getModelElements().get(0)).add(old.newIssue("Branch")));
		other.commitToBranch(ESVersionSpec.FACTORY.createBRANCH("side"), null, null, MONITOR);
		edit(() -> issue(other, 1).eSet(old.title(), "Branch again"));
		other.commit(MONITOR);
		deleteLocalProjects();
		ServerUtil.stopServer();

		assertEquals(Collections.emptyList(), warnings());

		start();
		assertEquals(Arrays.asList("One", "Trunk"), current.titlesOf(checkout(1).getModelElements().get(0)));
		final ESLocalProject branch = checkout(2, "side");
		assertEquals(Arrays.asList("One", "Branch"), current.titlesOf(branch.getModelElements().get(0)));
		branch.update(MONITOR);
		assertEquals(Arrays.asList("One", "Branch again"), current.titlesOf(branch.getModelElements().get(0)));
	}

	/**
	 * The changes to feature maps name the feature of each entry, which a step can rename or drop.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesFeatureMaps() throws Exception {
		final ESLocalProject project = share("One");
		edit(() -> {
			log(issue(project, 0), "children", old.newIssue("child"));
			log(issue(project, 0), "comment", "a");
			log(issue(project, 0), "hint", "dropped");
		});
		project.commit(MONITOR);
		// without text in the stored states, see upgradesStatesWithTextInFeatureMaps
		edit(() -> log(issue(project, 0)).remove(2));
		project.commit(MONITOR);
		edit(() -> log(issue(project, 0)).remove(1));
		project.commit(MONITOR);
		deleteLocalProjects();
		ServerUtil.stopServer();

		assertEquals(Collections.emptyList(), warnings());

		start();
		final ESLocalProject first = checkout(1);
		assertEquals(Arrays.asList("subtasks=child", "remark=a"),
			entries(current.issuesOf(first.getModelElements().get(0)).get(0)));
		first.update(MONITOR);
		assertEquals(Arrays.asList("subtasks=child"),
			entries(current.issuesOf(first.getModelElements().get(0)).get(0)));
	}

	/**
	 * Cambium 2.1.1 to 2.3.1 can't copy a feature map with text entries: VersionCopier.copyFeatureMap reads them from the
	 * new map, not from the old one. The migration then changes nothing.
	 *
	 * @throws Exception if the test fails
	 */
	@Ignore("a bug in Cambium")
	@Test
	public void upgradesStatesWithTextInFeatureMaps() throws Exception {
		final ESLocalProject project = share("One");
		edit(() -> {
			log(issue(project, 0), "children", old.newIssue("child"));
			log(issue(project, 0), "comment", "a");
		});
		project.commit(MONITOR);
		deleteLocalProjects();
		ServerUtil.stopServer();

		assertEquals(Collections.emptyList(), warnings());

		start();
		assertEquals(Arrays.asList("subtasks=child", "remark=a"),
			entries(current.issuesOf(checkout(1).getModelElements().get(0)).get(0)));
	}

	/**
	 * If a step computes values, the history can't lead to the upgraded state. That is reported, and the newest version
	 * is right, but updating a copy of an older one fails.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void reportsHistoryThatDoesNotLeadToTheUpgradedState() throws Exception {
		final ESLocalProject project = share("One");
		for (final String title : Arrays.asList("Two", "Threee")) {
			edit(() -> issue(project, 0).eSet(old.title(), title));
			project.commit(MONITOR);
		}
		deleteLocalProjects();
		ServerUtil.stopServer();
		TrackerEvolution.computing = true;

		final List<String> warnings = warnings();
		assertEquals(warnings.toString(), 1, warnings.size());
		assertTrue(warnings.get(0), warnings.get(0).contains("[2]"));

		start();
		final EObject ticket = current.issuesOf(checkout(2).getModelElements().get(0)).get(0);
		assertEquals("Threee", ticket.eGet(current.title()));
		assertEquals(6, ticket.eGet(ticket.eClass().getEStructuralFeature("length")));
		final ESLocalProject older = checkout(1);
		try {
			older.update(MONITOR);
			fail("the checksums differ");
		} catch (final ESException ex) {
			assertTrue(ex.toString(), ex.toString().toLowerCase().contains("checksum"));
		}
	}

	/**
	 * A local copy is upgraded with its uncommitted changes, or refused if they are in a file.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesLocalCopies() throws Exception {
		final ESLocalProject project = share("One", "Two");
		project.save();
		final Path clean = copy(project);
		edit(() -> {
			issue(project, 0).eSet(old.title(), "First");
			issue(project, 1).eSet(old.notes(), "dropped");
			old.issuesOf(project.getModelElements().get(0)).add(old.newIssue("Three"));
			log(issue(project, 0), "children", old.newIssue("child"));
		});
		project.save();
		final Path changed = copy(project);

		assertTrue(new CambiumMigrator(upgraders).migrate(clean));
		assertFalse(contains(content(clean), TrackerEvolution.OLD));

		final Map<String, String> before = content(changed);
		if (!Configuration.getClientBehavior().useInMemoryChangePackage()) {
			try {
				new CambiumMigrator(upgraders).migrate(changed);
				fail("the changes can't be upgraded");
			} catch (final EMFStoreMigrationException ex) {
				assertTrue(causes(ex), causes(ex).contains("Commit them first"));
			}
			assertEquals(before, content(changed));
			return;
		}
		assertTrue(new CambiumMigrator(upgraders).migrate(changed));
		assertFalse("nothing is left", new CambiumMigrator(upgraders).migrate(changed));
		final Map<String, String> after = content(changed);
		assertFalse(contains(after, TrackerEvolution.OLD));
		final String operations = after.get("operations.eoc");
		assertTrue(operations, operations.contains("entryFeature=\"subtasks\""));
		assertTrue(operations, operations.contains("featureName=\"name\""));
		assertFalse(operations, operations.contains("featureName=\"notes\""));
	}

	/**
	 * A crash while a local copy is saved leaves it as it was or upgraded.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aCrashLeavesNoLocalCopyHalfUpgraded() throws Exception {
		final ESLocalProject project = share("One");
		project.save();
		final Path folder = copy(project);
		final List<Path> crashes = new ArrayList<Path>();
		AtomicFileGroup.setStepListener(() -> {
			final Path crash = backups.resolve("crash" + crashes.size());
			try {
				FileUtils.copyDirectory(folder.toFile(), crash.toFile());
			} catch (final IOException ex) {
				throw new IllegalStateException(ex);
			}
			crashes.add(crash);
		});
		try {
			assertTrue(new CambiumMigrator(upgraders).migrate(folder));
		} finally {
			AtomicFileGroup.setStepListener(null);
		}
		final Map<String, String> upgraded = content(folder);
		for (final Path crash : crashes) {
			new CambiumMigrator(upgraders).migrate(crash);
			assertEquals(upgraded, content(crash));
		}
		assertTrue("several files are replaced: " + crashes.size(), crashes.size() > 2);
	}

	/**
	 * Without upgraders nothing needs an upgrade, and other files are refused.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void refusesOtherFiles() throws Exception {
		share("One");
		ServerUtil.stopServer();
		assertEquals(0, MigrationManager.migrate(resourceSet(home().toPath()),
			new CambiumMigrator(new CambiumUpgraders()), backups, false).size());
		final URI state = URI.createFileURI("/server/project-1/projectstate-0.ups");
		final URI operation = URI.createFileURI("/server/project-1.operations/changepackage-1.ucp.1-0.xmi");
		final URI other = URI.createFileURI("/server/other.xmi");
		assertEquals(Collections.singleton(other),
			new CambiumMigrator(upgraders).canHandle(new LinkedHashSet<URI>(Arrays.asList(state, operation, other))));
	}

	private Path copy(ESLocalProject project) throws IOException {
		final Path folder = Path.of(((ESLocalProjectImpl) project).toInternalAPI().eResource().getResourceSet()
			.getURIConverter().normalize(((ESLocalProjectImpl) project).toInternalAPI().eResource().getURI())
			.toFileString()).getParent();
		final Path result = Files.createTempDirectory(backups, "copy");
		FileUtils.copyDirectory(folder.toFile(), result.toFile());
		return result;
	}

	private static Map<String, String> content(Path folder) throws IOException {
		final Map<String, String> result = new TreeMap<String, String>();
		try (Stream<Path> files = Files.walk(folder)) {
			for (final Path file : files.filter(Files::isRegularFile).toList()) {
				result.put(folder.relativize(file).toString(),
					new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
			}
		}
		return result;
	}

	private static boolean contains(Map<String, String> content, String text) {
		return content.values().stream().anyMatch(file -> file.contains(text));
	}

	private static String causes(Throwable ex) {
		return ex == null ? "" : ex + "\n" + causes(ex.getCause());
	}
}
