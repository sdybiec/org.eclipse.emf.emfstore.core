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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.admin.BackupArchive;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.CompressedFiles;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrationException;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrator;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.exceptions.FatalESException;
import org.eclipse.emf.emfstore.internal.server.startup.MigrationManager;
import org.eclipse.emf.emfstore.internal.server.storage.ServerXMIResourceSetProvider;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Upgrading stored models either works for all projects, or leaves the server's folder as it was. The migrator here
 * replaces a word in the files, which stands for a change of the metamodel.
 */
@SuppressWarnings("restriction")
public class MigrationTest {

	private static final String OLD = "outdatedName";
	private static final String NEW = "upgradedName";

	private ConnectionManager oldConnection;
	private AdminConnectionManager oldAdminConnection;
	private ESServer server;
	private ESUsersession admin;
	private Path backups;

	/** Replaces {@link #OLD}. Subclasses do it wrong. */
	private static class Migrator implements EMFStoreMigrator {

		private int migrated;

		public Set<URI> canHandle(Set<URI> uris) {
			return Collections.emptySet();
		}

		public Set<URI> needsMigration(Set<URI> uris) {
			final Set<URI> result = new LinkedHashSet<URI>();
			for (final URI uri : uris) {
				if (read(uri).contains(OLD)) {
					result.add(uri);
				}
			}
			return result;
		}

		public void migrate(Set<URI> resources, IProgressMonitor monitor) throws EMFStoreMigrationException {
			for (final URI uri : resources) {
				write(uri, read(uri).replace(OLD, NEW));
				migrated++;
			}
		}
	}

	private static String read(URI uri) {
		try {
			return new String(Files.readAllBytes(Path.of(uri.toFileString())), StandardCharsets.UTF_8);
		} catch (final IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static void write(URI uri, String text) {
		try {
			Files.write(Path.of(uri.toFileString()), text.getBytes(StandardCharsets.UTF_8));
		} catch (final IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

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
		AtomicFileGroup.setStepListener(null);
		System.clearProperty(MigrationManager.MIGRATION);
		for (final ESLocalProject project : new ArrayList<ESLocalProject>(
			ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects())) {
			project.delete(new NullProgressMonitor());
		}
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(oldConnection);
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(oldAdminConnection);
		ServerUtil.stopServer();
		deleteServer();
		FileUtils.deleteDirectory(backups.toFile());
	}

	private void start() throws Exception {
		server = ESServer.FACTORY.createAndStartLocalServer();
		admin = server.login(ServerUtil.superUser(),
			new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim());
	}

	/* The first version has the elements in its state, the second in its changes. */
	private void share(String name, String elements) throws ESException {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject(name);
		add(project, elements);
		project.shareProject(admin, new NullProgressMonitor());
		add(project, elements);
		add(project, elements);
		project.commit(new NullProgressMonitor());
	}

	private static void add(ESLocalProject project, String name) {
		final TestElement element = Create.testElement();
		element.setName(name);
		Add.toProject(project, element);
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

	private List<String> migrate(EMFStoreMigrator migrator, boolean dryRun) throws FatalESException {
		return MigrationManager.migrate(resourceSet(home().toPath()), migrator, backups, dryRun);
	}

	/** The stored models: path and content. */
	private static Map<String, String> content(Path home) throws IOException {
		final Map<String, String> result = new TreeMap<String, String>();
		try (Stream<Path> files = Files.walk(home)) {
			for (final Path file : files.filter(Files::isRegularFile).toList()) {
				final String path = home.relativize(file).toString();
				if (path.startsWith("project-") || path.startsWith("storage.uss")) {
					try (InputStream in = CompressedFiles.open(file)) {
						result.put(path, new String(in.readAllBytes(), StandardCharsets.UTF_8));
					}
				}
			}
		}
		return result;
	}

	private static List<String> compressed() throws IOException {
		final List<String> result = new ArrayList<String>();
		for (final String file : content(home().toPath()).keySet()) {
			if (CompressedFiles.isCompressed(home().toPath().resolve(file))) {
				result.add(file);
			}
		}
		return result;
	}

	private static boolean contains(Map<String, String> content, String text) {
		return content.values().stream().anyMatch(file -> file.contains(text));
	}

	private void failsWithoutChange(EMFStoreMigrator migrator, String... expected) throws IOException {
		final Map<String, String> before = content(home().toPath());
		try {
			migrate(migrator, false);
			fail("the migration should fail");
		} catch (final FatalESException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().startsWith("Nothing was changed"));
			for (final String text : expected) {
				assertTrue(ex.getMessage(), ex.getMessage().contains(text));
			}
		}
		assertEquals(before, content(home().toPath()));
		assertEquals("neither copies nor backups", 0, backups.toFile().list().length);
	}

	/**
	 * Only projects that need it are upgraded. A backup has the data from before.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void upgradesAndBacksUp() throws Exception {
		share("outdated", OLD);
		share("current", "current");
		ServerUtil.stopServer();
		final Map<String, String> before = content(home().toPath());

		final List<String> compressed = compressed();
		assertEquals(ServerConfiguration.useFileBasedChangePackageOnServer(), compressed.stream()
			.noneMatch(file -> file.endsWith("changepackage-1.ucp")));

		final List<String> upgraded = migrate(new Migrator(), false);

		assertEquals("what was compressed still is", compressed, compressed());
		assertEquals(1, upgraded.size());
		assertTrue(upgraded.get(0), upgraded.get(0).contains("outdated"));
		assertFalse(contains(content(home().toPath()), OLD));
		assertEquals(before.keySet(), content(home().toPath()).keySet());
		assertEquals("the backup and no copies", 1, backups.toFile().list().length);
		final Path restored = backups.resolve("restored");
		BackupArchive.restore(backups.resolve(backups.toFile().list()[0]), restored, null);
		assertEquals(before, content(restored));

		start();
		final ESLocalProject checkedOut = server.getRemoteProjects(admin).stream()
			.filter(project -> project.getProjectName().equals("outdated")).findFirst().get()
			.checkout("outdated", admin, new NullProgressMonitor());
		assertEquals(3, checkedOut.getModelElements().size());
		assertTrue(checkedOut.getModelElements().stream()
			.allMatch(element -> NEW.equals(((TestElement) element).getName())));
		ServerUtil.stopServer();

		assertEquals("a second run finds nothing to do", 0, migrate(new Migrator(), false).size());
		assertEquals("and makes no backup", 2, backups.toFile().list().length);
	}

	/**
	 * The checksums of versions are compared with the upgraded states, and only a difference is reported.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void reportsOutdatedChecksums() throws Exception {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("message");
		add(project, "current");
		project.shareProject(admin, new NullProgressMonitor());
		add(project, "current");
		project.commit(OLD, null, new NullProgressMonitor());
		ServerUtil.stopServer();
		assertEquals("only the message changes", Collections.emptyList(),
			// change packages in files have the message apart from the changes, and no migrator needs it
			warnings(ServerConfiguration.useFileBasedChangePackageOnServer() ? 0 : 1));
		deleteServer();
		start();
		share("outdated", OLD);
		ServerUtil.stopServer();
		final List<String> warnings = warnings(1);
		assertEquals(1, warnings.size());
		assertTrue(warnings.get(0), warnings.get(0).contains("didn't update the checksums"));
	}

	private List<String> warnings(int upgraded) throws FatalESException {
		final List<String> result = Collections.synchronizedList(new ArrayList<String>());
		final ILogListener listener = (status, plugin) -> {
			if (status.getSeverity() == IStatus.WARNING) {
				result.add(status.getMessage());
			}
		};
		Platform.addLogListener(listener);
		try {
			assertEquals(upgraded, migrate(new Migrator(), true).size());
		} finally {
			Platform.removeLogListener(listener);
		}
		return result;
	}

	/**
	 * A dry run upgrades copies.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aDryRunChangesNothing() throws Exception {
		share("outdated", OLD);
		ServerUtil.stopServer();
		final Map<String, String> before = content(home().toPath());
		final Migrator migrator = new Migrator();
		assertEquals(1, migrate(migrator, true).size());
		assertTrue(migrator.migrated > 1);
		assertEquals(before, content(home().toPath()));
		assertEquals(0, backups.toFile().list().length);
	}

	/**
	 * One project that fails keeps all others from being upgraded, and the message names it.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aFailureChangesNothing() throws Exception {
		share("first", OLD);
		share("second", OLD);
		ServerUtil.stopServer();
		failsWithoutChange(new Migrator() {
			private int calls;

			@Override
			public void migrate(Set<URI> resources, IProgressMonitor monitor) throws EMFStoreMigrationException {
				super.migrate(resources, monitor);
				if (++calls == 2) {
					throw new EMFStoreMigrationException("no way to upgrade this");
				}
			}
		}, "1 of 2 projects", "second", "no way to upgrade this");
	}

	/**
	 * What the migrator wrote is read before it replaces anything.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void unreadableResultsChangeNothing() throws Exception {
		share("outdated", OLD);
		ServerUtil.stopServer();
		failsWithoutChange(new Migrator() {
			@Override
			public void migrate(Set<URI> resources, IProgressMonitor monitor) throws EMFStoreMigrationException {
				super.migrate(resources, monitor);
				final URI last = new ArrayList<URI>(resources).get(resources.size() - 1);
				write(last, read(last).replace("name=\"" + NEW, "removedFeature=\"" + NEW));
			}
		}, "outdated");
	}

	/**
	 * A migrator that can't upgrade everything upgrades nothing.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void incompleteMigrationsChangeNothing() throws Exception {
		share("outdated", OLD);
		ServerUtil.stopServer();
		failsWithoutChange(new Migrator() {
			@Override
			public Set<URI> canHandle(Set<URI> uris) {
				return Collections.singleton(uris.iterator().next());
			}
		}, "can't handle 1 of its");
		failsWithoutChange(new Migrator() {
			@Override
			public void migrate(Set<URI> resources, IProgressMonitor monitor) throws EMFStoreMigrationException {
				super.migrate(Collections.singleton(resources.iterator().next()), monitor);
			}
		}, "left");
	}

	/**
	 * Whenever a crash interrupts it, every project is either as it was or upgraded, and another run does the rest.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aCrashLeavesNoProjectHalfUpgraded() throws Exception {
		share("first", OLD);
		share("second", OLD);
		ServerUtil.stopServer();
		final Path copies = Files.createTempDirectory("emfstore-crash");
		try {
			final List<Path> crashes = new ArrayList<Path>();
			final List<Throwable> failures = new ArrayList<Throwable>();
			AtomicFileGroup.setStepListener(new Runnable() {
				public void run() {
					final Path copy = copies.resolve(String.valueOf(crashes.size()));
					try {
						for (final File file : home().listFiles()) {
							if (file.getName().startsWith("project-")) {
								FileUtils.copyDirectory(file, copy.resolve(file.getName()).toFile());
							} else if (file.getName().equals("storage.uss")) {
								FileUtils.copyFile(file, copy.resolve(file.getName()).toFile());
							}
						}
						crashes.add(copy);
					} catch (final IOException ex) {
						failures.add(ex);
					}
				}
			});
			migrate(new Migrator(), false);
			AtomicFileGroup.setStepListener(null);
			assertEquals(Collections.emptyList(), failures);
			assertTrue("several files are replaced: " + crashes.size(), crashes.size() > 8);
			final Set<Integer> outdated = new LinkedHashSet<Integer>();
			for (final Path crash : crashes) {
				AtomicFileGroup.recoverSubdirectories(crash.toFile());
				int projects = 0;
				for (final File project : crash.toFile().listFiles(File::isDirectory)) {
					final Map<String, String> content = content(crash);
					content.keySet().removeIf(path -> !path.startsWith(project.getName()));
					assertFalse("half upgraded: " + crash, contains(content, OLD) && contains(content, NEW));
					projects += contains(content, OLD) ? 1 : 0;
				}
				outdated.add(projects);
				assertEquals(projects, MigrationManager.migrate(resourceSet(crash), new Migrator(),
					backups.resolve("again"), false).size());
				assertFalse(contains(content(crash), OLD));
			}
			assertEquals("before, between and after the two projects", 3, outdated.size());
		} finally {
			FileUtils.deleteDirectory(copies.toFile());
		}
	}

	private static void refusesToStart(String expected) {
		try {
			new EMFStoreController().start(null);
			fail("the server should not start");
		} catch (final FatalESException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains(expected));
		}
	}

	/**
	 * A server that was started to migrate fails if it can't.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void theServerReportsFailures() throws Exception {
		share("outdated", OLD);
		ServerUtil.stopServer();
		System.setProperty(MigrationManager.MIGRATION, "true");
		refusesToStart("no migrator is installed");
		System.setProperty(MigrationManager.MIGRATION, "dry-run");
		refusesToStart("no migrator is installed");
		System.setProperty(MigrationManager.MIGRATION, "dryrun");
		refusesToStart("not to \"dryrun\"");
		System.setProperty(MigrationManager.MIGRATION, "true");
		deleteServer();
		refusesToStart("there is no data in");
		System.clearProperty(MigrationManager.MIGRATION);
		start();
	}
}
