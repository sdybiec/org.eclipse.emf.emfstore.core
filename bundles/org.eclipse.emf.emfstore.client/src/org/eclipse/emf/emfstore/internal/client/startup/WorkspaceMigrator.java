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
package org.eclipse.emf.emfstore.internal.client.startup;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.emfstore.internal.client.provider.XMIClientURIConverter;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrationException;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrator;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigratorUtil;

/**
 * Upgrades the local copies of a workspace that are stored under an older version of their model, with their uncommitted
 * changes. It runs before the workspace is opened, and only if the installed migrator says that it can upgrade local
 * copies.
 */
public final class WorkspaceMigrator {

	/** The folder in the workspace that has each upgraded copy as it was before its last upgrade. */
	public static final String BACKUPS = "before-upgrade"; //$NON-NLS-1$

	private static final String PARTIAL_SUFFIX = ".partial"; //$NON-NLS-1$
	private static final String[] FILES = { "project.ecp", "operations.eoc" }; //$NON-NLS-1$ //$NON-NLS-2$

	private WorkspaceMigrator() {
	}

	/**
	 * Upgrades the local copies in a workspace.
	 *
	 * @param workspace the workspace's folder
	 * @throws IllegalStateException if a copy can't be upgraded. It is then as it was. The workspace must not be opened,
	 *             because the copy could be read only in part, and saved like that
	 */
	public static void migrate(File workspace) {
		if (!EMFStoreMigratorUtil.isMigratorAvailable()) {
			return;
		}
		try {
			migrate(workspace.toPath(), EMFStoreMigratorUtil.getEMFStoreMigrator());
		} catch (final EMFStoreMigrationException ex) {
			throw new IllegalStateException("The migrator could not be created.", ex); //$NON-NLS-1$
		}
	}

	/**
	 * Upgrades the local copies in a workspace.
	 *
	 * @param workspace the workspace's folder
	 * @param migrator the migrator to use
	 * @return the names of the folders that were upgraded
	 */
	// BEGIN SUPRESS CATCH EXCEPTION
	public static List<String> migrate(Path workspace, EMFStoreMigrator migrator) {
		final List<String> upgraded = new ArrayList<String>();
		if (!migrator.upgradesLocalCopies()) {
			return upgraded;
		}
		final List<String> failures = new ArrayList<String>();
		Exception first = null;
		for (final Path copy : localCopies(workspace)) {
			final String name = copy.getFileName().toString();
			try {
				final Set<URI> outdated = migrator.needsMigration(files(copy));
				if (outdated.isEmpty()) {
					continue;
				}
				backUp(copy);
				migrator.migrate(outdated, new NullProgressMonitor());
				upgraded.add(name);
				ModelUtil.logInfo("Upgraded the local copy " + copy + ". It is kept as it was in " + backup(copy) + '.'); //$NON-NLS-1$ //$NON-NLS-2$
			} catch (final Exception ex) {
				// go on, so that one attempt tells about all copies
				failures.add(name + ": " + ex.getMessage()); //$NON-NLS-1$
				if (first == null) {
					first = ex;
				}
			}
		}
		if (!failures.isEmpty()) {
			throw new IllegalStateException("The workspace " + workspace //$NON-NLS-1$
				+ " can't be opened, because local copies in it can't be upgraded to the new version of their model. They are as they were. " //$NON-NLS-1$
				+ String.join("; ", failures), first); //$NON-NLS-1$
		}
		return upgraded;
	}
	// END SUPRESS CATCH EXCEPTION

	private static List<Path> localCopies(Path workspace) {
		try (Stream<Path> children = Files.list(workspace)) {
			return children
				.filter(child -> child.getFileName().toString()
					.startsWith(XMIClientURIConverter.PROJECT_SAPCE_DIRECTORY_PREFIX)
					&& Files.isRegularFile(child.resolve(FILES[0])))
				.sorted().toList();
		} catch (final IOException ex) {
			throw new IllegalStateException("The workspace " + workspace + " can't be read.", ex); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	private static Set<URI> files(Path copy) {
		final Set<URI> result = new LinkedHashSet<URI>();
		for (final String name : FILES) {
			if (Files.exists(copy.resolve(name))) {
				result.add(URI.createFileURI(copy.resolve(name).toString()));
			}
		}
		return result;
	}

	private static Path backup(Path copy) {
		return copy.resolveSibling(BACKUPS).resolve(copy.getFileName());
	}

	/* Not the folders in it: they hold attachments, which no migrator changes, and can be large. */
	private static void backUp(Path copy) throws IOException {
		final Path backup = backup(copy);
		final Path partial = backup.resolveSibling(backup.getFileName() + PARTIAL_SUFFIX);
		FileUtils.deleteDirectory(partial.toFile());
		Files.createDirectories(partial);
		try (Stream<Path> files = Files.list(copy)) {
			for (final Path file : files.filter(Files::isRegularFile).toList()) {
				final Path target = partial.resolve(file.getFileName());
				Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES);
				AtomicFileGroup.force(target.toFile());
			}
		}
		FileUtils.deleteDirectory(backup.toFile());
		Files.move(partial, backup);
	}

	/**
	 * Deletes what {@link #migrate(File)} kept of a local copy. For when the copy itself is deleted.
	 *
	 * @param copy the folder of the local copy
	 * @throws IOException if that fails
	 */
	public static void deleteBackup(File copy) throws IOException {
		FileUtils.deleteDirectory(backup(copy.toPath()).toFile());
	}
}
