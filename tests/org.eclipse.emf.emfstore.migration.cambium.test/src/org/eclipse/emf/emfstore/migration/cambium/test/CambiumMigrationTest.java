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
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.humanfactor.emf.upgrade.IModelUpgrader;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESReplica;
import org.eclipse.emf.emfstore.client.ESReplicaChange;
import org.eclipse.emf.emfstore.client.ESReplicaListener;
import org.eclipse.emf.emfstore.client.ESReplicaOptions;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.directory.Directory;
import org.eclipse.emf.emfstore.client.directory.DirectoryFactory;
import org.eclipse.emf.emfstore.client.directory.Element;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectories;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceBinding;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.WorkspaceLocator;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.client.startup.WorkspaceMigrator;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrationException;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrator;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.exceptions.FatalESException;
import org.eclipse.emf.emfstore.internal.server.startup.MigrationManager;
import org.eclipse.emf.emfstore.internal.server.storage.ServerXMIResourceSetProvider;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;
import org.eclipse.emf.emfstore.migration.cambium.CambiumMigrator;
import org.eclipse.emf.emfstore.migration.cambium.CambiumUpgraders;
import org.eclipse.emf.emfstore.server.exceptions.ESDifferentBaseVersionException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Upgrades projects of a tracker model that a server stored, and a client's local copy with uncommitted changes.
 */
@SuppressWarnings({ "restriction", "nls" })
public class CambiumMigrationTest {

	private static final NullProgressMonitor MONITOR = new NullProgressMonitor();

	private final CambiumUpgraders upgraders = new CambiumUpgraders();
	private TrackerEvolution tracker;
	private IModelUpgrader clientUpgrader;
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
		// dates count in checksums, and clients can be in another time zone
		System.setProperty(ServerConfiguration.CHECKSUM_TIME_ZONE, "Pacific/Kiritimati");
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
		keepClients();
		for (final ESLocalProject project : new ArrayList<ESLocalProject>(
			ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects())) {
			project.delete(new NullProgressMonitor());
		}
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(oldConnection);
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(oldAdminConnection);
		ServerUtil.stopServer();
		deleteServer();
		TrackerEvolution.computing = false;
		System.clearProperty(ServerConfiguration.CHECKSUM_TIME_ZONE);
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

	private static EObject filed(ESLocalProject project, String path) {
		return ((Element) ProjectDirectories.find(project, path)).getContent();
	}

	/** A metamodel that has no newer version: a note refers to any element. */
	private static EClass note() {
		final String nsUri = TrackerEvolution.HOST + "Notes";
		if (!EPackage.Registry.INSTANCE.containsKey(nsUri)) {
			final EPackage notes = EcoreFactory.eINSTANCE.createEPackage();
			notes.setName("notes");
			notes.setNsPrefix("notes");
			notes.setNsURI(nsUri);
			final EClass note = EcoreFactory.eINSTANCE.createEClass();
			note.setName("Note");
			final EReference about = EcoreFactory.eINSTANCE.createEReference();
			about.setName("about");
			about.setEType(EcorePackage.Literals.EOBJECT);
			note.getEStructuralFeatures().add(about);
			notes.getEClassifiers().add(note);
			EPackage.Registry.INSTANCE.put(nsUri, notes);
		}
		return (EClass) EPackage.Registry.INSTANCE.getEPackage(nsUri).getEClassifier("Note");
	}

	/** Files two boards and a note, all referring to each other: board One to board Two and to the note, the note to One. */
	private void file(ESLocalProject project) throws Exception {
		final EObject one = project.getModelElements().get(0);
		final EObject two = old.newBoard("second", "Two", "Zwei");
		final EObject note = EcoreUtil.create(note());
		ProjectDirectories.add(project, ProjectDirectories.mkdirs(project, "/sales"), "One", one);
		ProjectDirectories.add(project, ProjectDirectories.mkdirs(project, "/shared"), "Two", two);
		ProjectDirectories.add(project, ProjectDirectories.mkdirs(project, "/shared"), "Note", note);
		edit(() -> {
			old.links(old.issuesOf(one).get(0), "related").addAll(Arrays.asList(old.issuesOf(two).get(0), note));
			old.links(old.issuesOf(one).get(0), "blocks")
				.addAll(Arrays.asList(old.issuesOf(two).get(1), old.issuesOf(two).get(0)));
			note.eSet(note.eClass().getEStructuralFeature("about"), old.issuesOf(one).get(0));
		});
	}

	private void assertFiled(ESLocalProject project, String title) {
		final EObject one = filed(project, "/sales/One");
		final EObject two = filed(project, "/shared/Two");
		final EObject note = filed(project, "/shared/Note");
		assertEquals(TrackerEvolution.NEW, one.eClass().getEPackage().getNsURI());
		assertEquals(Arrays.asList(title), current.titlesOf(one));
		assertEquals(Arrays.asList("Two", "Zwei"), current.titlesOf(two));
		final EObject issue = current.issuesOf(one).get(0);
		assertEquals(Arrays.asList(current.issuesOf(two).get(0), note), current.links(issue, "related"));
		assertEquals(Arrays.asList(current.issuesOf(two).get(1), current.issuesOf(two).get(0)),
			current.links(issue, "blocks"));
		assertEquals(Arrays.asList(issue), current.links(current.issuesOf(two).get(1), "blockedBy"));
		assertEquals(issue, note.eGet(note.eClass().getEStructuralFeature("about")));
	}

	/**
	 * Documents in project folders are upgraded too, with the history of filing them and the references between them.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesDocumentsInFolders() throws Exception {
		final ESLocalProject project = share("One");
		file(project);
		project.commit(MONITOR);
		edit(() -> old.issuesOf(filed(project, "/sales/One")).get(0).eSet(old.title(), "First"));
		project.commit(MONITOR);
		deleteLocalProjects();
		ServerUtil.stopServer();

		assertEquals(Collections.emptyList(), warnings());
		assertEquals("a second run finds nothing older", 0, migrate().size());

		start();
		final ESLocalProject filed = checkout(1);
		assertFiled(filed, "One");
		filed.update(MONITOR);
		assertFiled(filed, "First");
		edit(() -> current.issuesOf(filed(filed, "/sales/One")).get(0).eSet(current.title(), "after"));
		filed.commit(MONITOR);
		assertFiled(checkout(3), "after");
		assertEquals(Arrays.asList("One"), current.titlesOf(checkout(0).getModelElements().get(0)));
	}

	/**
	 * Every top element of a project is upgraded, with the references between them.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesProjectsWithSeveralElements() throws Exception {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("tracker");
		edit(() -> {
			final EObject one = old.newBoard("one", "One");
			final EObject two = old.newBoard("two", "Two");
			old.links(old.issuesOf(one).get(0), "blocks").add(old.issuesOf(two).get(0));
			project.getModelElements().addAll(Arrays.asList(one, two));
		});
		project.shareProject(admin, MONITOR);
		deleteLocalProjects();
		ServerUtil.stopServer();

		assertEquals(Collections.emptyList(), warnings());

		start();
		final List<EObject> boards = checkout(0).getModelElements();
		assertEquals(Arrays.asList("One"), current.titlesOf(boards.get(0)));
		assertEquals(Arrays.asList("Two"), current.titlesOf(boards.get(1)));
		assertEquals(Arrays.asList(current.issuesOf(boards.get(1)).get(0)),
			current.links(current.issuesOf(boards.get(0)).get(0), "blocks"));
	}

	/**
	 * A project shared with its folders has them in its first state, not in its history.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesProjectsSharedWithFolders() throws Exception {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("tracker");
		edit(() -> project.getModelElements().add(old.newBoard("board", "One")));
		file(project);
		project.shareProject(admin, MONITOR);
		deleteLocalProjects();
		ServerUtil.stopServer();

		assertEquals(Collections.emptyList(), warnings());

		start();
		assertFiled(checkout(0), "One");
	}

	/**
	 * A local copy's uncommitted changes can file documents, or create a folder that already has one.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesLocalCopiesWithDocumentsInFolders() throws Exception {
		final ESLocalProject project = share("One");
		file(project);
		edit(() -> {
			final Element element = DirectoryFactory.eINSTANCE.createElement();
			element.setName("Three");
			element.setContent(old.newBoard("third", "Three"));
			((Directory) ProjectDirectories.find(project, "/sales")).getChildren().add(element);
		});
		project.save();
		final Path copy = copy(project);

		assertTrue(new CambiumMigrator(upgraders).migrate(copy));

		assertFalse(contains(content(copy), TrackerEvolution.OLD));
		assertFalse("nothing is left", new CambiumMigrator(upgraders).migrate(copy));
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
	 * The entries of attributes and references in a feature map are upgraded, in their order.
	 *
	 * @throws Exception if the test fails
	 */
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
	 * A local copy is upgraded with its uncommitted changes, whether the client keeps them in memory or in a file.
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

		assertTrue(new CambiumMigrator(upgraders).migrate(changed));
		assertFalse("nothing is left", new CambiumMigrator(upgraders).migrate(changed));
		final Map<String, String> after = content(changed);
		assertFalse(contains(after, TrackerEvolution.OLD));
		final String operations = after
			.get(Configuration.getClientBehavior().useInMemoryChangePackage() ? "operations.eoc" : "operations.eoc.1");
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
		edit(() -> issue(project, 0).eSet(old.title(), "First"));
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
	 * If everything was deleted since the last commit, only the uncommitted changes are of the old version.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesLocalCopiesWhoseElementsAreDeleted() throws Exception {
		final ESLocalProject project = share("One");
		edit(() -> project.getModelElements().clear());
		project.save();
		final Path folder = copy(project);
		final Set<URI> state = Collections.singleton(URI.createFileURI(folder.resolve("project.ecp").toString()));
		assertFalse(content(folder).get("project.ecp").contains(TrackerEvolution.OLD));
		assertEquals(state, new CambiumMigrator(upgraders).needsMigration(state));
		assertTrue(new CambiumMigrator(upgraders).migrate(folder));
		assertFalse(contains(content(folder), TrackerEvolution.OLD));
		assertEquals(Collections.emptySet(), new CambiumMigrator(upgraders).needsMigration(state));
	}

	/** Clients have the new version of the application from now on. */
	private void upgradeClients() {
		clientUpgrader = tracker.upgrader();
		CambiumUpgraders.getDefault().register(clientUpgrader);
	}

	private void keepClients() {
		if (clientUpgrader != null) {
			CambiumUpgraders.getDefault().unregister(clientUpgrader);
			clientUpgrader = null;
		}
	}

	private interface Inside<T> {
		T run() throws Exception;
	}

	private static <T> T inside(ESWorkspaceProviderImpl workspace, Inside<T> work) throws Exception {
		final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(workspace);
		try {
			return work.run();
		} finally {
			binding.close();
		}
	}

	private static ESWorkspaceProviderImpl open(String user) {
		return WorkspaceLocator.getWorkspaceById(user);
	}

	private static Path folder(String workspace) {
		return Path.of(Configuration.getFileInfo().getWorkspaceDirectory(), workspace);
	}

	private ESUsersession login(ESWorkspaceProviderImpl workspace) throws Exception {
		if (workspace.getWorkspace().getServers().isEmpty()) {
			workspace.getWorkspace().addServer(ESServer.FACTORY.createServer("localhost",
				Integer.parseInt(ServerConfiguration.PORT_DEFAULT), KeyStoreManager.DEFAULT_CERTIFICATE));
		}
		return workspace.getWorkspace().getServers().get(0).login(ServerUtil.superUser(),
			new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim());
	}

	/**
	 * A user works offline with the old version of the application, and opens the workspace with the new one: their
	 * changes are still there, and can be committed to the upgraded server.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void openingAWorkspaceUpgradesItsLocalCopies() throws Exception {
		final String user = "offline";
		final ESLocalProject project = share("One", "Two");
		edit(() -> issue(project, 1).eSet(old.title(), "Second"));
		project.commit(MONITOR);
		final ESWorkspaceProviderImpl before = open(user);
		try {
			inside(before, () -> {
				final ESUsersession session = login(before);
				final ESLocalProject copy = session.getServer().getRemoteProjects(session).get(0).checkout("copy",
					session, MONITOR);
				edit(() -> {
					issue(copy, 0).eSet(old.title(), "Offline");
					issue(copy, 1).eSet(old.notes(), "dropped");
					old.issuesOf(copy.getModelElements().get(0)).add(old.newIssue("Three"));
					log(issue(copy, 0), "children", old.newIssue("child"));
				});
				return null;
			});
			before.dispose();
			// somebody else commits before the server is upgraded
			edit(() -> old.issuesOf(project.getModelElements().get(0)).add(old.newIssue("Other")));
			project.commit(MONITOR);
			deleteLocalProjects();
			ServerUtil.stopServer();
			assertEquals(1, migrate().size());
			start();

			upgradeClients();
			final ESWorkspaceProviderImpl after = open(user);
			final Path backup = folder(user).resolve("before-upgrade");
			assertTrue("the old copy is kept", contains(content(backup), TrackerEvolution.OLD));
			inside(after, () -> {
				final ESLocalProject copy = after.getWorkspace().getLocalProjects().get(0);
				final EObject board = copy.getModelElements().get(0);
				assertEquals(TrackerEvolution.NEW, board.eClass().getEPackage().getNsURI());
				assertEquals(Arrays.asList("Offline", "Second", "Three"), current.titlesOf(board));
				assertEquals(Arrays.asList("subtasks=child"), entries(current.issuesOf(board).get(0)));
				assertTrue(copy.hasUncommitedChanges());
				final ESUsersession session = login(after);
				edit(() -> ((ESLocalProjectImpl) copy).toInternalAPI()
					.setUsersession(((ESUsersessionImpl) session).toInternalAPI()));
				copy.update(MONITOR);
				copy.commit(MONITOR);
				assertFalse(copy.hasUncommitedChanges());
				return null;
			});
			final EObject board = remote().checkout("head", admin, MONITOR).getModelElements().get(0);
			assertEquals(new TreeSet<Object>(Arrays.asList("Offline", "Second", "Three", "Other")),
				new TreeSet<Object>(current.titlesOf(board)));
			assertEquals(Arrays.asList("subtasks=child"), entries(current.issuesOf(board).get(0)));

			inside(after, () -> {
				after.getWorkspace().getLocalProjects().get(0).delete(MONITOR);
				return null;
			});
			assertEquals("the kept copy is deleted with the project", Collections.emptyMap(), content(backup));
			after.dispose();
		} finally {
			open(user).dispose();
			FileUtils.deleteDirectory(folder(user).toFile());
		}
	}

	/**
	 * Uncommitted changes that were made with the old version can be undone in the upgraded copy, back to the base
	 * version.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradedChangesCanBeReverted() throws Exception {
		final String user = "revert";
		share("One", "Two");
		final ESWorkspaceProviderImpl before = open(user);
		try {
			inside(before, () -> {
				final ESUsersession session = login(before);
				final ESLocalProject copy = session.getServer().getRemoteProjects(session).get(0).checkout("copy",
					session, MONITOR);
				edit(() -> {
					old.issuesOf(copy.getModelElements().get(0)).remove(1);
					issue(copy, 0).eSet(old.title(), "Offline");
				});
				return null;
			});
			before.dispose();
			upgradeClients();
			final ESWorkspaceProviderImpl after = open(user);
			inside(after, () -> {
				final ESLocalProject copy = after.getWorkspace().getLocalProjects().get(0);
				assertEquals(Arrays.asList("Offline"), current.titlesOf(copy.getModelElements().get(0)));
				copy.revert();
				assertEquals(Arrays.asList("One", "Two"), current.titlesOf(copy.getModelElements().get(0)));
				return null;
			});
		} finally {
			open(user).dispose();
			FileUtils.deleteDirectory(folder(user).toFile());
		}
	}

	/**
	 * If only the server or only the client has the new version, a commit is refused before anything is stored.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void refusesCommitsBetweenVersionsOfTheModel() throws Exception {
		for (final boolean upgradeServer : new boolean[] { false, true }) {
			for (final int commits : new int[] { 0, 1 }) {
				refusesCommit(upgradeServer, commits);
			}
		}
	}

	private void refusesCommit(boolean upgradeServer, int commits) throws Exception {
		final String user = "early" + upgradeServer + commits;
		final ESLocalProject project = share("One", "Two");
		if (commits > 0) {
			edit(() -> issue(project, 1).eSet(old.title(), "Second"));
			project.commit(MONITOR);
		}
		final ESWorkspaceProviderImpl before = open(user);
		try {
			inside(before, () -> {
				final ESUsersession session = login(before);
				final ESLocalProject copy = session.getServer().getRemoteProjects(session).get(0).checkout("copy",
					session, MONITOR);
				edit(() -> old.issuesOf(copy.getModelElements().get(0)).add(old.newIssue("Three")));
				return null;
			});
			before.dispose();
			if (upgradeServer) {
				deleteLocalProjects();
				ServerUtil.stopServer();
				assertEquals(1, migrate().size());
				start();
			} else {
				upgradeClients();
			}
			final TrackerEvolution.Version local = upgradeServer ? old : current;
			final TrackerEvolution.Version stored = upgradeServer ? current : old;
			final ESWorkspaceProviderImpl after = open(user);
			inside(after, () -> {
				final ESLocalProject copy = after.getWorkspace().getLocalProjects().get(0);
				final ESUsersession session = login(after);
				edit(() -> ((ESLocalProjectImpl) copy).toInternalAPI()
					.setUsersession(((ESUsersessionImpl) session).toInternalAPI()));
				try {
					copy.commit(MONITOR);
					fail("the commit must be refused");
				} catch (final ESDifferentBaseVersionException ex) {
					assertTrue(ex.getMessage(), ex.getMessage().contains("version " + commits));
				}
				assertTrue(copy.hasUncommitedChanges());
				assertEquals(3, local.titlesOf(copy.getModelElements().get(0)).size());
				return null;
			});
			assertEquals(commits, remote().getHeadVersion(MONITOR).getIdentifier());
			final EObject board = remote().checkout("head", admin, MONITOR).getModelElements().get(0);
			assertEquals(2, stored.titlesOf(board).size());
		} finally {
			open(user).dispose();
			FileUtils.deleteDirectory(folder(user).toFile());
			keepClients();
			deleteLocalProjects();
			remote().delete(admin, MONITOR);
		}
	}

	/**
	 * A replica starts without the server, with the model it saved with the old version of the application, and then
	 * receives only the changes.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void openingAReplicaUpgradesItsModel() throws Exception {
		final Path folder = Files.createTempDirectory("emfstore-replica");
		final String password = new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim();
		final BlockingQueue<ESReplicaChange> changes = new LinkedBlockingQueue<ESReplicaChange>();
		final ESReplicaOptions options = new ESReplicaOptions().setFolder(folder.toFile()).setCollectMs(0)
			.setListener(new ESReplicaListener() {
				@Override
				public void changed(ESReplica replica, ESReplicaChange change) {
					changes.add(change);
				}
			});
		final ESLocalProject project = share("One", "Two");
		edit(() -> {
			issue(project, 0).eSet(old.title(), "First");
			log(issue(project, 0), "comment", "text");
			log(issue(project, 0), "children", old.newIssue("child"));
		});
		project.commit(MONITOR);
		final String id = project.getRemoteProject().getGlobalProjectId().getId();
		try {
			server.openReplica(id, ServerUtil.superUser(), password, options, MONITOR).close();
			deleteLocalProjects();
			ServerUtil.stopServer();
			assertEquals(1, migrate().size());

			upgradeClients();
			final ESReplica replica = server.openReplica(id, ServerUtil.superUser(), password, options, MONITOR);
			try {
				assertEquals(1, replica.getVersion().getIdentifier());
				replica.read(model -> {
					final EObject board = model.getModelElements().get(0);
					assertEquals(TrackerEvolution.NEW, board.eClass().getEPackage().getNsURI());
					assertEquals(Arrays.asList("First", "Two"), current.titlesOf(board));
					assertEquals(Arrays.asList("remark=text", "subtasks=child"),
						entries(current.issuesOf(board).get(0)));
					return null;
				});
				start();
				final ESLocalProject copy = checkout(1);
				edit(() -> current.issuesOf(copy.getModelElements().get(0)).get(1).eSet(current.title(), "Second"));
				copy.commit(MONITOR);
				final ESReplicaChange change = changes.poll(60, TimeUnit.SECONDS);
				assertFalse("only the changes were received", change.isReloaded());
				assertEquals(Arrays.asList("First", "Second"),
					replica.read(model -> current.titlesOf(model.getModelElements().get(0))));
			} finally {
				replica.close();
			}
		} finally {
			FileUtils.deleteDirectory(folder.toFile());
		}
	}

	/**
	 * A server and a client keep their data in an older version of EMFStore's own models, with an application's elements
	 * in it. After the upgrade, history, checksums, uncommitted changes and a replica's file are as they were.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void emfStoresOwnModelsCanBeUpgraded() throws Exception {
		final String user = "stored";
		final Path replica = Files.createTempDirectory("emfstore-replica");
		final String password = new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim();
		final ESLocalProject project = share("One", "Two");
		edit(() -> {
			issue(project, 0).eSet(old.title(), "First");
			log(issue(project, 0), "children", old.newIssue("child"));
			old.links(issue(project, 0), "related").add(issue(project, 1));
		});
		project.commit(MONITOR);
		edit(() -> old.issuesOf(project.getModelElements().get(0)).remove(1));
		project.commit(MONITOR);
		final ESReplicaOptions options = new ESReplicaOptions().setFolder(replica.toFile());
		final String id = project.getRemoteProject().getGlobalProjectId().getId();
		server.openReplica(id, ServerUtil.superUser(), password, options, MONITOR).close();
		final ESWorkspaceProviderImpl before = open(user);
		try {
			inside(before, () -> {
				final ESUsersession session = login(before);
				final ESLocalProject copy = session.getServer().getRemoteProjects(session).get(0).checkout("copy",
					session, MONITOR);
				edit(() -> {
					issue(copy, 0).eSet(old.title(), "Offline");
					old.issuesOf(copy.getModelElements().get(0)).add(old.newIssue("Three"));
				});
				return null;
			});
			before.dispose();
			deleteLocalProjects();
			ServerUtil.stopServer();
			final List<Path> folders = Arrays.asList(home().toPath(), folder(user), replica);
			try (StoredModelVersions versions = new StoredModelVersions()) {
				for (final Path folder : folders) {
					final Map<String, String> original = content(folder);
					final List<Path> upgraded = versions.upgrade(folder, StoredModelVersions.TODAY,
						StoredModelVersions.NEXT);
					assertFalse(folder + " has " + original.keySet(), upgraded.isEmpty());
					refusesNewerData(folder);
					StoredModelVersions.relabel(folder, StoredModelVersions.NEXT, StoredModelVersions.BEFORE);
					assertEquals(upgraded,
						versions.upgrade(folder, StoredModelVersions.BEFORE, StoredModelVersions.TODAY));
				}
			}

			final ESReplica opened = server.openReplica(id, ServerUtil.superUser(), password, options, MONITOR);
			assertEquals("read from its file, without the server", Arrays.asList("First"),
				opened.read(model -> old.titlesOf(model.getModelElements().get(0))));
			opened.close();
			start();
			for (int version = 0; version <= 2; version++) {
				assertEquals(Arrays.asList(Arrays.asList("One", "Two"), Arrays.asList("First", "Two"),
					Arrays.asList("First")).get(version), old.titlesOf(checkout(version).getModelElements().get(0)));
			}
			final ESLocalProject first = checkout(0);
			first.update(MONITOR);
			assertEquals(Arrays.asList("children=child"), entries(issue(first, 0)));
			final ESWorkspaceProviderImpl after = open(user);
			inside(after, () -> {
				final ESLocalProject copy = after.getWorkspace().getLocalProjects().get(0);
				assertEquals(Arrays.asList("Offline", "Three"), old.titlesOf(copy.getModelElements().get(0)));
				assertTrue(copy.hasUncommitedChanges());
				final ESUsersession session = login(after);
				edit(() -> ((ESLocalProjectImpl) copy).toInternalAPI()
					.setUsersession(((ESUsersessionImpl) session).toInternalAPI()));
				assertEquals(3, copy.commit(MONITOR).getIdentifier());
				return null;
			});
			first.update(MONITOR);
			assertEquals(Arrays.asList("Offline", "Three"), old.titlesOf(first.getModelElements().get(0)));
		} finally {
			open(user).dispose();
			FileUtils.deleteDirectory(folder(user).toFile());
			FileUtils.deleteDirectory(replica.toFile());
		}
	}

	/* neither a server nor a client starts with data of a newer version, and both say why */
	private void refusesNewerData(Path folder) throws Exception {
		final Map<String, String> newer = content(folder);
		try {
			if (folder.equals(home().toPath())) {
				final EMFStoreController controller = new EMFStoreController();
				try {
					controller.run(false);
				} finally {
					controller.stop();
				}
			} else if (Files.exists(folder.resolve("replica.xmi.gz"))) {
				// a replica loads the model from the server instead
				return;
			} else {
				open(folder.getFileName().toString());
			}
			fail("the data of a newer version was read");
		} catch (final FatalESException | IllegalStateException ex) {
			String message = "";
			for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
				message += cause.getMessage() + '\n';
			}
			assertTrue(message, message.contains("from a newer version of EMFStore: this one doesn't know"));
		}
		final Map<String, String> after = content(folder);
		after.keySet().retainAll(newer.keySet());
		assertEquals("nothing is changed", newer, after);
	}

	/** Upgrades nothing, and fails for one local copy. */
	private static final class FailingMigrator implements EMFStoreMigrator {
		private final boolean upgradesLocalCopies;
		private final String failing;
		private final List<String> called = new ArrayList<String>();

		FailingMigrator(boolean upgradesLocalCopies, String failing) {
			this.upgradesLocalCopies = upgradesLocalCopies;
			this.failing = failing;
		}

		public Set<URI> canHandle(Set<URI> uris) {
			return Collections.emptySet();
		}

		public Set<URI> needsMigration(Set<URI> uris) {
			return uris;
		}

		public void migrate(Set<URI> uris, IProgressMonitor monitor) throws EMFStoreMigrationException {
			final URI uri = uris.iterator().next();
			called.add(uri.segment(uri.segmentCount() - 2));
			if (called.contains(failing)) {
				throw new EMFStoreMigrationException("no way to upgrade");
			}
		}

		@Override
		public boolean upgradesLocalCopies() {
			return upgradesLocalCopies;
		}
	}

	/**
	 * If a copy can't be upgraded the workspace isn't opened, and the message names the copy.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void namesTheLocalCopiesThatCannotBeUpgraded() throws Exception {
		for (final String name : Arrays.asList("ps-a", "ps-b", "other")) {
			Files.createDirectories(backups.resolve(name));
			Files.write(backups.resolve(name).resolve("project.ecp"), name.getBytes(StandardCharsets.UTF_8));
		}
		final FailingMigrator serverOnly = new FailingMigrator(false, null);
		assertEquals(Collections.emptyList(), WorkspaceMigrator.migrate(backups, serverOnly));
		assertEquals(Collections.emptyList(), serverOnly.called);

		final FailingMigrator failing = new FailingMigrator(true, "ps-b");
		try {
			WorkspaceMigrator.migrate(backups, failing);
			fail("the workspace must not be opened");
		} catch (final IllegalStateException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains("ps-b: no way to upgrade"));
			assertFalse(ex.getMessage(), ex.getMessage().contains("ps-a"));
		}
		assertEquals(Arrays.asList("ps-a", "ps-b"), failing.called);
		assertEquals("ps-b", content(backups.resolve("before-upgrade")).get("ps-b/project.ecp"));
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
		if (!Files.exists(folder)) {
			return result;
		}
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
}
