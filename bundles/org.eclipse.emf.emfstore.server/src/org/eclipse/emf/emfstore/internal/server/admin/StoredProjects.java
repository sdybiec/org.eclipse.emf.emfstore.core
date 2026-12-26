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
package org.eclipse.emf.emfstore.internal.server.admin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.eclipse.emf.emfstore.internal.admin.BackupArchive;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;

/**
 * What administrators do with the files of single projects: check them, and restore one from a backup.
 */
final class StoredProjects {

	private static final int NOT_FOUND = 404;
	private static final int CONFLICT = 409;
	private static final int NOT_IMPLEMENTED = 501;
	private static final String PROBLEMS = "problems"; //$NON-NLS-1$

	private final Path home;
	private final ServerSpace serverSpace;
	private final Backups backups;
	private final Trash trash;
	private final ProjectLeaseManager leases;
	private final AtomicBoolean running = new AtomicBoolean();

	StoredProjects(Path home, ServerSpace serverSpace, Backups backups, Trash trash, ProjectLeaseManager leases) {
		this.home = home;
		this.serverSpace = serverSpace;
		this.backups = backups;
		this.trash = trash;
		this.leases = leases;
	}

	private interface Work {
		Map<String, Object> run(Path folder) throws AdminException, IOException;
	}

	/* Both need space for copies, so only one runs at a time. */
	private Map<String, Object> run(Work work) throws AdminException, IOException {
		if (!Backups.isInFiles(serverSpace.eResource())) {
			throw new AdminException(NOT_IMPLEMENTED, "This server doesn't keep its data in files."); //$NON-NLS-1$
		}
		if (!running.compareAndSet(false, true)) {
			throw new AdminException(CONFLICT, "Another check or restore is running."); //$NON-NLS-1$
		}
		try {
			final Path folder = trash.createWorkFolder();
			try {
				return work.run(folder);
			} finally {
				BackupArchive.clear(folder, true);
			}
		} finally {
			running.set(false);
		}
	}

	private ProjectHistory find(String id) {
		for (final ProjectHistory project : serverSpace.getProjects()) {
			if (project.getProjectId().getId().equals(id)) {
				return project;
			}
		}
		return null;
	}

	// ---- check

	/**
	 * Checks one project or all, on the server or in a backup.
	 *
	 * @param project the id of the project, or null for all
	 * @param backup the name of the backup, or null for the server
	 */
	Map<String, Object> check(String project, String backup) throws AdminException, IOException {
		final Path archive = backup == null ? null : backups.find(backup);
		return run(folder -> {
			final List<Object> rows = new ArrayList<Object>();
			if (archive == null) {
				for (final String id : getIds(project)) {
					if (copy(id, folder)) {
						rows.add(new IntegrityCheck(folder).check(id));
						BackupArchive.clear(folder.resolve(StorageFolder.getFolderName(id)), true);
					}
				}
			} else {
				BackupArchive.extract(archive, folder, StoredProjects::isModel, Backups.getPassword());
				for (final String id : project == null ? getProjects(folder)
					: Collections.singletonList(checkContains(folder, project))) {
					rows.add(new IntegrityCheck(folder).check(id));
				}
			}
			final long damaged = rows.stream()
				.filter(row -> !((List<?>) ((Map<?, ?>) row).get(PROBLEMS)).isEmpty()).count();
			return Json.object("ok", damaged == 0, "damaged", damaged, "backup", archive, "projects", rows); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		});
	}

	private List<String> getIds(String project) throws AdminException {
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			if (project != null) {
				if (find(project) == null) {
					throw new AdminException(NOT_FOUND, "There is no project with the id " + project + '.'); //$NON-NLS-1$
				}
				return Collections.singletonList(project);
			}
			final List<String> result = new ArrayList<String>();
			for (final ProjectHistory history : serverSpace.getProjects()) {
				result.add(history.getProjectId().getId());
			}
			return result;
		}
	}

	/* no attachments, which can be large, and which no version depends on */
	private boolean copy(String id, Path folder) throws IOException {
		final String name = StorageFolder.getFolderName(id);
		final Path target = Files.createDirectory(folder.resolve(name));
		// one project at a time, so that commits wait only briefly
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			if (find(id) == null) {
				// deleted meanwhile
				return false;
			}
			try (Stream<Path> files = Files.list(home.resolve(name))) {
				for (final Path file : files.filter(Files::isRegularFile).toList()) {
					Files.copy(file, target.resolve(file.getFileName()));
				}
			} catch (final NoSuchFileException ex) {
				// the check says so
				ModelUtil.logException("Files of project " + id + " are missing", ex); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return true;
	}

	private static boolean isModel(String file) {
		return file.startsWith(XMIServerURIConverter.FILE_PREFIX_PROJECTFOLDER)
			&& file.indexOf('/') == file.lastIndexOf('/');
	}

	private static List<String> getProjects(Path folder) throws IOException {
		final int prefix = XMIServerURIConverter.FILE_PREFIX_PROJECTFOLDER.length();
		try (Stream<Path> files = Files.list(folder)) {
			return files.filter(file -> Files.exists(file.resolve(StorageFolder.PROJECT_HISTORY)))
				.map(file -> file.getFileName().toString().substring(prefix)).sorted().toList();
		}
	}

	/* the id comes from outside and becomes part of a path, so it has to be one of those that are there */
	private static String checkContains(Path folder, String id) throws AdminException, IOException {
		final List<String> ids = getProjects(folder);
		if (ids.contains(id)) {
			return id;
		}
		final List<String> names = new ArrayList<String>();
		for (final String other : ids) {
			names.add(other + " (" + new StorageFolder(folder).getProject(other).getProjectName() + ')'); //$NON-NLS-1$
		}
		throw new AdminException(NOT_FOUND, "The backup has no project with the id " + id + ". It has: " //$NON-NLS-1$ //$NON-NLS-2$
			+ (names.isEmpty() ? "none" : String.join(", ", names))); //$NON-NLS-1$ //$NON-NLS-2$
	}

	// ---- restore

	/**
	 * Restores one project from a backup.
	 *
	 * @param backup the name of the backup
	 * @param id the id of the project
	 * @param copy whether to add it as another project instead of replacing it
	 * @param name the name of the copy, or null
	 * @param force whether to restore it even if it is damaged
	 */
	Map<String, Object> restore(String backup, String id, boolean copy, String name, boolean force)
		throws AdminException, IOException {
		final Path archive = backups.find(backup);
		return run(folder -> {
			final String prefix = StorageFolder.getFolderName(id) + '/';
			final Predicate<String> needed = file -> file.startsWith(prefix) || file.equals(StorageFolder.SERVER_SPACE)
				|| isModel(file) && file.endsWith('/' + StorageFolder.PROJECT_HISTORY);
			BackupArchive.extract(archive, folder, needed, Backups.getPassword());
			checkContains(folder, id);
			final List<?> problems = (List<?>) new IntegrityCheck(folder).check(id).get(PROBLEMS);
			if (!problems.isEmpty() && !force) {
				throw new AdminException(CONFLICT, "The project is damaged in this backup. To restore it anyway, use force. " //$NON-NLS-1$
					+ problems);
			}
			final Map<String, Object> result = copy ? restoreCopy(folder, id, name) : restoreOriginal(folder, id);
			result.put("backup", archive); //$NON-NLS-1$
			if (!problems.isEmpty()) {
				result.put(PROBLEMS, problems);
			}
			return result;
		});
	}

	private Map<String, Object> restoreCopy(Path folder, String id, String name) throws AdminException, IOException {
		final ProjectId newId = ModelFactory.eINSTANCE.createProjectId();
		final StorageFolder storage = new StorageFolder(folder);
		final Path target = storage.getProjectFolder(newId.getId());
		Files.move(storage.getProjectFolder(id), target);
		// which versions users have applies to the original
		Files.deleteIfExists(target.resolve(ClientPositions.FILE));
		final ProjectHistory project = storage.getProject(newId.getId());
		project.setProjectId(ModelUtil.clone(newId));
		project.setProjectName(name == null ? project.getProjectName() + " (restored)" : name); //$NON-NLS-1$
		project.eResource().save(ModelUtil.getResourceSaveOptions());
		// while its files are still there
		final int version = getLatest(project);
		runAlone(() -> {
			trash.install(target, newId.getId(), Collections.emptyList());
			return null;
		});
		return Json.object("restored", newId.getId(), "name", project.getProjectName(), "version", version); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	private Map<String, Object> restoreOriginal(Path folder, String id) throws AdminException, IOException {
		final StorageFolder storage = new StorageFolder(folder);
		final ProjectHistory project = storage.getProject(id);
		final int version = getLatest(project);
		final List<Map<?, ?>> roles = Trash.toMaps(Trash.getRoles(storage.getServerSpace(), id));
		return runAlone(() -> {
			final Map<String, Object> result = Json.object("restored", id, "name", project.getProjectName(), //$NON-NLS-1$ //$NON-NLS-2$
				"version", version); //$NON-NLS-1$
			final ProjectHistory current = find(id);
			if (current == null) {
				trash.install(storage.getProjectFolder(id), id, roles);
				return result;
			}
			if (leases.getActive().stream().anyMatch(lease -> lease.projectId().equals(id))) {
				throw new AdminException(CONFLICT, "A client is syncing this project. Try again in a moment."); //$NON-NLS-1$
			}
			final List<String> ahead = new ClientPositions(home, serverSpace).get(id).stream()
				.filter(position -> position.version() > version).map(ClientPositions.Position::user).toList();
			result.put("replacedVersion", getLatest(current)); //$NON-NLS-1$
			result.put("trash", trash.replace(current, storage.getProjectFolder(id))); //$NON-NLS-1$
			if (!ahead.isEmpty()) {
				result.put("warning", "These users have a later version and must check the project out again: " //$NON-NLS-1$ //$NON-NLS-2$
					+ String.join(", ", ahead)); //$NON-NLS-1$
			}
			return result;
		});
	}

	private static int getLatest(ProjectHistory project) {
		return project.getLastVersion().getPrimarySpec().getIdentifier();
	}

	// BEGIN SUPRESS CATCH EXCEPTION
	static <T> T runAlone(java.util.concurrent.Callable<T> work) throws AdminException, IOException {
		try {
			return ServerLocks.runAlone(work);
		} catch (final AdminException | IOException | RuntimeException ex) {
			throw ex;
		} catch (final Exception ex) {
			throw new IOException(ex);
		}
	}
	// END SUPRESS CATCH EXCEPTION
}
