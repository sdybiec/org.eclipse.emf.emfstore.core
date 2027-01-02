/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * wesendon
 * koegel
 * jfaltermeier
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server.startup;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.common.ESResourceSetProvider;
import org.eclipse.emf.emfstore.common.ESSystemOutProgressMonitor;
import org.eclipse.emf.emfstore.internal.admin.BackupArchive;
import org.eclipse.emf.emfstore.internal.common.ChecksumTimeZone;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.CompressedFiles;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrationException;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrator;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigratorUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.admin.AdminException;
import org.eclipse.emf.emfstore.internal.server.admin.Backups;
import org.eclipse.emf.emfstore.internal.server.exceptions.FatalESException;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Version;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.FileBasedChangePackageImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.Direction;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.SerializedOperationEmitter;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsPackage;
import org.eclipse.emf.emfstore.internal.server.storage.ServerXMIResourceSetProvider;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.ESServerURIUtil;

import com.google.common.base.Optional;

/**
 * Upgrades the models that a stopped server has stored to the latest version of their metamodels.
 * <p>
 * The migrator only ever sees copies. When every project has been upgraded and its files can be read again, the server
 * is backed up, and the files are replaced, those of a project all or none. If anything fails before that, the
 * server's folder is as it was.
 *
 * @author koegel
 * @author wesendon
 * @author jfaltermeier
 */
@SuppressWarnings("restriction")
public final class MigrationManager {

	/** Turns the migration on. See {@link #isRequested()} and {@link #isDryRun()}. */
	public static final String MIGRATION = "emfstore.migration"; //$NON-NLS-1$

	private static final String DRY_RUN = "dry-run"; //$NON-NLS-1$
	private static final String WORK_FOLDER = ".migration"; //$NON-NLS-1$

	private final EMFStoreMigrator migrator;
	private final Path backups;

	private MigrationManager(EMFStoreMigrator migrator, Path backups) {
		this.migrator = migrator;
		this.backups = backups;
	}

	/** One project: its folder, and the copy that is upgraded. */
	private static final class StagedProject {
		private final String name;
		private final Path folder;
		private final Path copy;
		private final Path operations;
		/* the content of a project, which the migrator upgrades */
		private final Set<URI> files = new LinkedHashSet<URI>();
		/* the operations of a change package that keeps them in a file, each in a file of its own */
		private final Map<Path, List<URI>> operationFiles = new LinkedHashMap<Path, List<URI>>();

		StagedProject(String name, Path folder, Path work) {
			this.name = name;
			this.folder = folder;
			copy = work.resolve(folder.getFileName());
			operations = work.resolve(folder.getFileName() + EMFStoreMigrator.OPERATIONS_FOLDER_SUFFIX);
		}
	}

	/**
	 * Whether the server was started to migrate its data, and not to serve.
	 *
	 * @return <code>true</code> for a migration or a dry run
	 * @throws FatalESException if the setting isn't understood
	 */
	public static boolean isRequested() throws FatalESException {
		final String value = System.getProperty(MIGRATION, Boolean.FALSE.toString());
		if (isDryRun() || Boolean.TRUE.toString().equalsIgnoreCase(value)) {
			return true;
		}
		if (Boolean.FALSE.toString().equalsIgnoreCase(value)) {
			return false;
		}
		throw new FatalESException("Set " + MIGRATION + " to true, " + DRY_RUN + " or false, not to \"" + value + "\"."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
	}

	/**
	 * Whether the migration should only be tried.
	 *
	 * @return <code>true</code> if nothing is to be changed
	 */
	public static boolean isDryRun() {
		return DRY_RUN.equalsIgnoreCase(System.getProperty(MIGRATION));
	}

	/**
	 * Migrates the server's data with the migrator that is installed.
	 *
	 * @param resourceSet a resource set that can load the server space
	 * @param backups the folder for the backup, where the copies are made, too
	 * @param dryRun <code>true</code> to change nothing
	 * @return the names of the projects that were upgraded, or would be
	 * @throws FatalESException if the migration failed; the message tells what was changed
	 */
	public static List<String> migrate(ResourceSet resourceSet, Path backups, boolean dryRun)
		throws FatalESException {
		if (!EMFStoreMigratorUtil.isMigratorAvailable()) {
			throw new FatalESException(
				"Nothing was changed: no migrator is installed. Add the bundle with your application's migrator."); //$NON-NLS-1$
		}
		try {
			return migrate(resourceSet, EMFStoreMigratorUtil.getEMFStoreMigrator(), backups, dryRun);
		} catch (final EMFStoreMigrationException ex) {
			throw new FatalESException("Nothing was changed: the migrator could not be created.", ex); //$NON-NLS-1$
		}
	}

	/**
	 * Migrates the server's data.
	 *
	 * @param resourceSet a resource set that can load the server space
	 * @param migrator upgrades the files
	 * @param backups the folder for the backup, where the copies are made, too
	 * @param dryRun <code>true</code> to change nothing
	 * @return the names of the projects that were upgraded, or would be
	 * @throws FatalESException if the migration failed; the message tells what was changed
	 */
	// BEGIN SUPRESS CATCH EXCEPTION
	public static List<String> migrate(ResourceSet resourceSet, EMFStoreMigrator migrator, Path backups,
		boolean dryRun) throws FatalESException {
		final Path work = backups.resolve(WORK_FOLDER);
		try {
			final boolean exists = Files.exists(backups);
			Files.createDirectories(backups);
			if (!exists) {
				BackupArchive.restrict(backups, true);
			}
			// what a crash left behind
			BackupArchive.clear(work, true);
			Files.createDirectory(work);
			BackupArchive.restrict(work, true);
			try {
				return new MigrationManager(migrator, backups).run(resourceSet, work, dryRun);
			} finally {
				discard(work);
			}
		} catch (final IOException ex) {
			throw new FatalESException("Nothing was changed: " + ex.getMessage(), ex); //$NON-NLS-1$
		}
	}

	/* The migration is over, so what is left there does no harm; the next one deletes it. */
	private static void discard(Path work) {
		try {
			BackupArchive.clear(work, true);
		} catch (final IOException ex) {
			ModelUtil.logException("Could not delete " + work, ex); //$NON-NLS-1$
		}
	}

	private List<String> run(ResourceSet resourceSet, Path work, boolean dryRun)
		throws IOException, FatalESException {
		final ServerSpace serverSpace = load(resourceSet);
		final Path home = Path.of(
			resourceSet.getURIConverter().normalize(serverSpace.eResource().getURI()).toFileString()).toAbsolutePath()
			.getParent();
		final List<StagedProject> upgraded = new ArrayList<StagedProject>();
		final List<String> names = new ArrayList<String>();
		final List<String> failures = new ArrayList<String>();
		for (final ProjectHistory history : serverSpace.getProjects()) {
			String name = String.valueOf(EcoreUtil.getURI(history));
			try {
				name = '"' + history.getProjectName() + "\" (" + history.getProjectId().getId() + ')'; //$NON-NLS-1$
				final StagedProject project = stage(resourceSet, name, history, work);
				if (upgrade(project)) {
					upgraded.add(project);
					names.add(name);
					ModelUtil.logInfo("Upgraded a copy of project " + name + "."); //$NON-NLS-1$ //$NON-NLS-2$
				} else {
					ModelUtil.logInfo("Project " + name + " needs no upgrade."); //$NON-NLS-1$ //$NON-NLS-2$
					BackupArchive.clear(project.copy, true);
				}
			} catch (final Exception ex) {
				// go on, so that one run tells about all projects
				ModelUtil.logException("Project " + name + " can't be upgraded.", ex); //$NON-NLS-1$ //$NON-NLS-2$
				failures.add(name + ": " + ex.getMessage()); //$NON-NLS-1$
			}
		}
		// END SUPRESS CATCH EXCEPTION
		if (!failures.isEmpty()) {
			throw new FatalESException("Nothing was changed: " + failures.size() + " of " //$NON-NLS-1$ //$NON-NLS-2$
				+ serverSpace.getProjects().size() + " projects can't be upgraded. " + String.join("; ", failures)); //$NON-NLS-1$ //$NON-NLS-2$
		}
		if (dryRun || upgraded.isEmpty()) {
			ModelUtil.logInfo(upgraded.isEmpty() ? "All projects are up to date. Nothing was changed." //$NON-NLS-1$
				: "Dry run: " + upgraded.size() + " projects can be upgraded. Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
			return names;
		}
		final Object backup = backUp(home);
		replace(upgraded, backup);
		ModelUtil.logInfo("Upgraded " + upgraded.size() + " projects. The data from before is in " + backup + '.'); //$NON-NLS-1$ //$NON-NLS-2$
		return names;
	}

	private static ServerSpace load(ResourceSet resourceSet) throws IOException {
		final URI uri = ESServerURIUtil.createServerSpaceURI();
		if (!resourceSet.getURIConverter().normalize(uri).isFile()) {
			throw new IOException("only data in files can be migrated, and this server has a database."); //$NON-NLS-1$
		}
		final Resource resource = resourceSet.createResource(uri);
		resource.load(null);
		return (ServerSpace) resource.getContents().get(0);
	}

	private static StagedProject stage(ResourceSet resourceSet, String name, ProjectHistory history, Path work)
		throws IOException {
		StagedProject result = null;
		for (final Version version : history.getVersions()) {
			if (version.eIsProxy()) {
				throw new IOException("the file of a version is missing or can't be read: " //$NON-NLS-1$
					+ EcoreUtil.getURI(version).trimFragment());
			}
			final URI versionURI = EcoreUtil.getURI(version);
			final Path state = file(resourceSet, ESServerURIUtil.createProjectStateURI(versionURI));
			final Path changes = file(resourceSet, ESServerURIUtil.createChangePackageURI(versionURI));
			if (result == null) {
				result = new StagedProject(name, state.getParent(), work);
				copyFiles(result.folder, result.copy);
			}
			final Path stateCopy = result.copy.resolve(state.getFileName());
			if (Files.exists(stateCopy)) {
				result.files.add(URI.createFileURI(stateCopy.toString()));
			}
			final Path changesCopy = result.copy.resolve(changes.getFileName());
			final Path operationsCopy = result.copy.resolve(changes.getFileName()
				+ FileBasedChangePackageImpl.FILE_OP_INDEX);
			if (Files.exists(operationsCopy)) {
				splitOperations(result, operationsCopy);
			} else if (Files.exists(changesCopy)) {
				result.files.add(URI.createFileURI(changesCopy.toString()));
			}
		}
		if (result == null) {
			throw new IOException("it has no versions."); //$NON-NLS-1$
		}
		return result;
	}

	private static Path file(ResourceSet resourceSet, URI uri) {
		return Path.of(resourceSet.getURIConverter().normalize(uri).toFileString()).toAbsolutePath();
	}

	/*
	 * Not the folders in it, which hold attachments: no migrator needs them, and they can be large. Uncompressed, so that
	 * migrators don't have to know that files can be compressed.
	 */
	private static void copyFiles(Path from, Path to) throws IOException {
		Files.createDirectory(to);
		for (final Path file : files(from)) {
			try (InputStream in = CompressedFiles.open(file)) {
				Files.copy(in, to.resolve(file.getFileName()));
			}
		}
	}

	private static List<Path> files(Path folder) throws IOException {
		try (Stream<Path> files = Files.list(folder)) {
			return files.filter(Files::isRegularFile).sorted().toList();
		}
	}

	private static void splitOperations(StagedProject project, Path file) throws IOException {
		final List<URI> operations = new ArrayList<URI>();
		project.operationFiles.put(file, operations);
		Files.createDirectories(project.operations);
		final SerializedOperationEmitter emitter = new SerializedOperationEmitter(Direction.Forward, file.toFile());
		try {
			Optional<String> operation = emitter.tryEmit();
			while (operation.isPresent()) {
				final Path target = project.operations.resolve(file.getFileName() + "-" + operations.size() + ".xmi"); //$NON-NLS-1$ //$NON-NLS-2$
				Files.write(target, ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + operation.get()) //$NON-NLS-1$
					.getBytes(StandardCharsets.UTF_8));
				operations.add(URI.createFileURI(target.toString()));
				operation = emitter.tryEmit();
			}
		} finally {
			emitter.close();
		}
		project.files.addAll(operations);
	}

	private static void joinOperations(StagedProject project) throws IOException {
		for (final Map.Entry<Path, List<URI>> entry : project.operationFiles.entrySet()) {
			final Path file = entry.getKey();
			final Path temporary = Path.of(file + FileBasedChangePackageImpl.TEMP_SUFFIX);
			final boolean existed = Files.deleteIfExists(temporary);
			final FileBasedChangePackage changePackage = VersioningFactory.eINSTANCE.createFileBasedChangePackage();
			changePackage.initialize(file.toString());
			for (final URI uri : entry.getValue()) {
				changePackage.add(ModelUtil.<AbstractOperation> loadEObjectFromResource(
					OperationsPackage.eINSTANCE.getAbstractOperation(), uri, false));
			}
			int count = 0;
			final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
			try {
				for (final AbstractOperation operation : operations.iterable()) {
					count += operation == null ? 0 : 1;
				}
			} finally {
				operations.close();
			}
			if (count != entry.getValue().size()) {
				throw new IOException(file.getFileName() + " has " + count + " changes after the upgrade, and had " //$NON-NLS-1$ //$NON-NLS-2$
					+ entry.getValue().size() + '.');
			}
			Files.copy(temporary, file, StandardCopyOption.REPLACE_EXISTING);
			if (!existed) {
				Files.delete(temporary);
			}
		}
	}

	/** @return <code>false</code> if the project is up to date */
	private boolean upgrade(StagedProject project) throws IOException, EMFStoreMigrationException {
		// what the migrator can't handle, whatever its name says
		final Set<URI> refused = migrator.canHandle(new LinkedHashSet<URI>(project.files));
		if (!refused.isEmpty()) {
			throw new IOException("the migrator can't handle " + refused.size() + " of its " + project.files.size() //$NON-NLS-1$ //$NON-NLS-2$
				+ " files, among them " + refused.iterator().next().lastSegment() + '.'); //$NON-NLS-1$
		}
		final Set<URI> outdated = migrator.needsMigration(new LinkedHashSet<URI>(project.files));
		if (outdated.isEmpty()) {
			return false;
		}
		// tells the migrator how to compute checksums
		ChecksumTimeZone.write(project.copy, ServerConfiguration.getChecksumTimeZone());
		try {
			migrator.migrate(outdated, new ESSystemOutProgressMonitor());
		} finally {
			Files.deleteIfExists(project.copy.resolve(ChecksumTimeZone.FILE));
		}
		// the migrator deletes operations that have no meaning any more
		project.files.removeIf(uri -> !Files.exists(Path.of(uri.toFileString())));
		project.operationFiles.values().forEach(uris -> uris.retainAll(project.files));
		final Collection<URI> left = migrator.needsMigration(new LinkedHashSet<URI>(project.files));
		if (!left.isEmpty()) {
			throw new IOException("the migrator left " + left.size() + " files as they were, among them " //$NON-NLS-1$ //$NON-NLS-2$
				+ left.iterator().next().lastSegment() + '.');
		}
		joinOperations(project);
		check(project);
		return true;
	}

	/** Reads what was upgraded, as the server would. */
	private static void check(StagedProject project) throws IOException {
		final ESResourceSetProvider provider = new ServerXMIResourceSetProvider();
		int outdatedChecksums = 0;
		for (final URI uri : project.files) {
			if (!Path.of(uri.toFileString()).startsWith(project.copy)) {
				// joined and read already
				continue;
			}
			final EObject content = read(provider, uri);
			if (content instanceof Project && !hasChecksum(provider, uri, (Project) content)) {
				outdatedChecksums++;
			}
		}
		if (outdatedChecksums > 0) {
			ModelUtil.logWarning("The migrator didn't update the checksums of " + outdatedChecksums //$NON-NLS-1$
				+ " versions of project " + project.name //$NON-NLS-1$
				+ ". Updates of local copies will report checksum errors; check the project out again."); //$NON-NLS-1$
		}
	}

	private static EObject read(ESResourceSetProvider provider, URI uri) throws IOException {
		final Resource resource = provider.getResourceSet().createResource(uri);
		resource.load(ModelUtil.getResourceLoadOptions());
		if (!resource.getErrors().isEmpty()) {
			throw new IOException(uri.lastSegment() + " can't be read after the upgrade: " //$NON-NLS-1$
				+ resource.getErrors().get(0).getMessage());
		}
		if (resource.getContents().isEmpty()) {
			throw new IOException(uri.lastSegment() + " is empty after the upgrade."); //$NON-NLS-1$
		}
		return resource.getContents().get(0);
	}

	private static boolean hasChecksum(ESResourceSetProvider provider, URI state, Project project)
		throws IOException {
		final String version = state.trimFileExtension().lastSegment().replace("projectstate-", "version-"); //$NON-NLS-1$ //$NON-NLS-2$
		final PrimaryVersionSpec spec = ((Version) read(provider,
			state.trimSegments(1).appendSegment(version).appendFileExtension("upv"))).getPrimarySpec(); //$NON-NLS-1$
		final long expected = spec == null ? ModelUtil.NO_CHECKSUM : spec.getProjectStateChecksum();
		try {
			// the first version of a project never gets a checksum, and has 0
			return expected == ModelUtil.NO_CHECKSUM || expected == 0
				|| expected == ModelUtil.computeChecksum(project, ServerConfiguration.getChecksumTimeZone());
		} catch (final SerializationException ex) {
			throw new IOException(state.lastSegment() + " can't be saved after the upgrade.", ex); //$NON-NLS-1$
		}
	}

	private Object backUp(Path home) throws IOException {
		try {
			final Map<String, Object> result = new Backups(home, backups).create(null);
			if (result.containsKey("warning")) { //$NON-NLS-1$
				ModelUtil.logWarning(String.valueOf(result.get("warning"))); //$NON-NLS-1$
			}
			return result.get("backup"); //$NON-NLS-1$
		} catch (final AdminException ex) {
			throw new IOException("the backup failed. " + ex.getMessage(), ex); //$NON-NLS-1$
		}
	}

	/* A file that was compressed is compressed again, even if the setting has changed since. */
	private static void replace(Path file, File target) throws IOException {
		if (!target.exists() || !CompressedFiles.isCompressed(target.toPath())) {
			AtomicFileGroup.copy(file.toFile(), target);
			return;
		}
		try (OutputStream out = CompressedFiles.compress(AtomicFileGroup.openOutputStream(target),
			Math.max(1, ServerConfiguration.getStorageCompression()))) {
			Files.copy(file, out);
		}
	}

	private static void replace(List<StagedProject> projects, Object backup) throws FatalESException {
		int done = 0;
		for (final StagedProject project : projects) {
			try (AtomicFileGroup group = AtomicFileGroup.begin(project.folder.toFile())) {
				for (final Path file : files(project.copy)) {
					final File target = project.folder.resolve(file.getFileName()).toFile();
					if (!target.exists() || !CompressedFiles.hasSameContent(file, target.toPath())) {
						replace(file, target);
					}
				}
				group.commit();
				done++;
			} catch (final IOException ex) {
				throw new FatalESException("Stopped after " + done + " of " + projects.size() //$NON-NLS-1$ //$NON-NLS-2$
					+ " projects: the files of project " + project.name + " could not be replaced (" + ex.getMessage() //$NON-NLS-1$ //$NON-NLS-2$
					+ "). Each project is either upgraded or as it was. Run the migration again, or restore " + backup //$NON-NLS-1$
					+ '.', ex);
			}
		}
	}
}
