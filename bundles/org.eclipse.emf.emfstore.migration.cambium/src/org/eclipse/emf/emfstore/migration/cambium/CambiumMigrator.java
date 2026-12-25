/*
 * Copyright (c) 2026 Bindery contributors.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.emf.emfstore.migration.cambium;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.BasicMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrationException;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrator;

import com.humanfactor.emf.upgrade.ModelEvolutionException;
import com.humanfactor.emf.upgrade.ResourceLoadException;

/**
 * Upgrades stored projects with Cambium: their states, the operations in their history, and their checksums. The server
 * runs it over its projects when it is started with {@code -Demfstore.migration}. {@link #migrate(Path)} upgrades a
 * client's local copy.
 * <p>
 * EMFStore names the files to upgrade; this works on whole project folders, so that a project's states, history and
 * checksums stay in step.
 */
public class CambiumMigrator implements EMFStoreMigrator {

	private final CambiumUpgraders upgraders;

	/** The migrator EMFStore makes from its extension: it uses {@link CambiumUpgraders#getDefault()}. */
	public CambiumMigrator() {
		this(CambiumUpgraders.getDefault());
	}

	/** @param upgraders the upgraders to use */
	public CambiumMigrator(CambiumUpgraders upgraders) {
		this.upgraders = upgraders;
	}

	/** @return the files that are neither a project state, nor a change package, nor an operation of one */
	@Override
	public Set<URI> canHandle(Set<URI> uris) {
		Set<URI> refused = new LinkedHashSet<>();
		for (URI uri : uris) {
			if (!uri.isFile() || !ProjectFiles.isMigrated(uri.lastSegment())) {
				refused.add(uri);
			}
		}
		return refused;
	}

	@Override
	public Set<URI> needsMigration(Set<URI> uris) {
		Set<URI> needed = new LinkedHashSet<>();
		if (upgraders.isEmpty()) {
			return needed;
		}
		for (Map.Entry<Path, Set<URI>> project : byFolder(uris).entrySet()) {
			try {
				if (new ProjectFiles(project.getKey(), upgraders).needsUpgrade()) {
					needed.addAll(project.getValue());
				}
			} catch (IOException e) {
				needed.addAll(project.getValue()); // let migrate report what can't be read
			}
		}
		return needed;
	}

	@Override
	public void migrate(Set<URI> resources, IProgressMonitor monitor) throws EMFStoreMigrationException {
		for (Path folder : byFolder(resources).keySet()) {
			migrate(folder);
		}
	}

	/** @return {@code true}: uncommitted changes are upgraded too, wherever the client keeps them */
	@Override
	public boolean upgradesLocalCopies() {
		return true;
	}

	/**
	 * Upgrades one project's stored files in place: a server's project folder, or the folder of a client's local copy
	 * with its uncommitted changes. The client must not have the copy open. The files are replaced all or none.
	 *
	 * @param folder the folder
	 * @return whether anything was upgraded
	 * @throws EMFStoreMigrationException if the files can't be read or written, or Cambium fails. They are then as they were
	 */
	public boolean migrate(Path folder) throws EMFStoreMigrationException {
		try {
			return new ProjectFiles(folder, upgraders).migrate(new BasicMonitor());
		} catch (IOException | ModelEvolutionException | ResourceLoadException | RuntimeException e) {
			throw new EMFStoreMigrationException(
					"Upgrading the project in " + folder + " failed: " + CambiumUpgraders.failureDetail(e), e);
		}
	}

	private static Map<Path, Set<URI>> byFolder(Set<URI> uris) {
		Map<Path, Set<URI>> folders = new LinkedHashMap<>();
		for (URI uri : uris) {
			if (uri.isFile()) {
				Path folder = ProjectFiles.projectFolder(Paths.get(uri.toFileString()).toAbsolutePath());
				folders.computeIfAbsent(folder, f -> new LinkedHashSet<>()).add(uri);
			}
		}
		return folders;
	}
}
