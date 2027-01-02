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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.CompressedFiles;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.versioning.BranchInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.FileBasedChangePackageImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.VersionImpl;

/**
 * Compresses or uncompresses the files that are there already, as {@link ServerConfiguration#STORAGE_COMPRESSION} says. The
 * server goes on working: it waits only while some of the files of one project are converted.
 */
final class StorageConverter {

	private static final int NOT_FOUND = 404;
	private static final int CONFLICT = 409;
	private static final int NOT_IMPLEMENTED = 501;
	private static final int INSUFFICIENT_STORAGE = 507;

	/* how much is done before others get their turn */
	private static final int BATCH_FILES = 500;
	private static final long BATCH_BYTES = 32L * 1024 * 1024;
	private static final long PAUSE = 10;

	private final Path home;
	private final ServerSpace serverSpace;
	private final AtomicBoolean running = new AtomicBoolean();

	/** What was done to one project. */
	private static final class Result {
		private String name;
		private long files;
		private long before;
		private long after;
		private final List<Object> failed = new ArrayList<Object>();
	}

	StorageConverter(Path home, ServerSpace serverSpace) {
		this.home = home;
		this.serverSpace = serverSpace;
	}

	/**
	 * Converts the files of one project or all.
	 *
	 * @param id the project, or <code>null</code> for all
	 * @return what was done
	 * @throws AdminException if the request is refused, or the disk is too full to go on
	 * @throws IOException if a project can't be read
	 * @throws InterruptedException if the server is stopped meanwhile
	 */
	Map<String, Object> convert(String id) throws AdminException, IOException, InterruptedException {
		if (!Backups.isInFiles(serverSpace.eResource())) {
			throw new AdminException(NOT_IMPLEMENTED, "This server doesn't keep its data in files."); //$NON-NLS-1$
		}
		if (!running.compareAndSet(false, true)) {
			throw new AdminException(CONFLICT, "The files are already being converted."); //$NON-NLS-1$
		}
		try {
			final int level = ServerConfiguration.getStorageCompression();
			final List<Object> rows = new ArrayList<Object>();
			for (final String project : getIds(id)) {
				final Result result = convert(project, level);
				if (result.name != null) {
					rows.add(Json.object("name", result.name, "files", result.files, "bytesBefore", result.before, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
						"bytesAfter", result.after, "failed", result.failed, "id", project)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				}
			}
			return Json.object("compression", level, "projects", rows); //$NON-NLS-1$ //$NON-NLS-2$
		} finally {
			running.set(false);
		}
	}

	private List<String> getIds(String id) throws AdminException, IOException {
		return StoredProjects.runAlone(() -> {
			final List<String> result = new ArrayList<String>();
			for (final ProjectHistory project : serverSpace.getProjects()) {
				if (id == null || id.equals(project.getProjectId().getId())) {
					result.add(project.getProjectId().getId());
				}
			}
			if (id != null && result.isEmpty()) {
				throw new AdminException(NOT_FOUND, "There is no project with the id " + id + '.'); //$NON-NLS-1$
			}
			return result;
		});
	}

	private Result convert(String id, int level) throws AdminException, IOException, InterruptedException {
		final Path folder = home.resolve(StorageFolder.getFolderName(id));
		final Result result = new Result();
		// what is added from now on is as it should be
		final List<Path> files = list(folder);
		int next = 0;
		do {
			if (level == 0 && DiskSpace.isLow(home)) {
				throw new AdminException(INSUFFICIENT_STORAGE,
					"There is not enough space to uncompress everything. What was done so far stays, and works. " //$NON-NLS-1$
						+ "Repeat the command when there is more space."); //$NON-NLS-1$
			}
			final int from = next;
			next = StoredProjects.runAlone(() -> {
				final ProjectHistory project = find(id);
				if (project == null) {
					// deleted meanwhile
					return files.size();
				}
				result.name = project.getProjectName();
				return convert(project, folder, files, from, level, result);
			});
			// whoever waits for the monitor gets it now
			Thread.sleep(PAUSE);
		} while (next < files.size());
		return result;
	}

	private ProjectHistory find(String id) {
		for (final ProjectHistory project : serverSpace.getProjects()) {
			if (id.equals(project.getProjectId().getId())) {
				return project;
			}
		}
		return null;
	}

	private static List<Path> list(Path folder) throws IOException {
		if (!Files.isDirectory(folder)) {
			return Collections.emptyList();
		}
		try (Stream<Path> files = Files.list(folder)) {
			return files.filter(file -> isConvertible(file.getFileName().toString())).sorted().toList();
		}
	}

	static boolean isConvertible(String name) {
		return name.startsWith(VersionImpl.FILE_PREFIX_PROJECTSTATE)
			&& name.endsWith(VersionImpl.FILE_EXTENSION_PROJECTSTATE)
			|| name.startsWith(VersionImpl.FILE_PREFIX_CHANGEPACKAGE)
				&& name.endsWith(VersionImpl.FILE_EXTENSION_CHANGEPACKAGE);
	}

	/* Returns where to go on. */
	private static int convert(ProjectHistory project, Path folder, List<Path> files, int from, int level, Result result)
		throws IOException {
		final Set<String> latest = getLatestStates(project);
		long count = 0;
		long before = 0;
		long after = 0;
		int next = from;
		try (AtomicFileGroup group = AtomicFileGroup.begin(folder.toFile())) {
			while (next < files.size() && next - from < BATCH_FILES && before + after < BATCH_BYTES) {
				final Path file = files.get(next++);
				if (level > 0 && latest.contains(file.getFileName().toString()) || !isToConvert(file, level)) {
					continue;
				}
				final long size = Files.size(file);
				try {
					after += CompressedFiles.stage(file, level);
					before += size;
					count++;
				} catch (final IOException ex) {
					// the others can still be converted
					ModelUtil.logWarning("Could not convert " + file, ex); //$NON-NLS-1$
					result.failed.add(file.getFileName() + ": " + ex.getMessage()); //$NON-NLS-1$
				}
			}
			group.commit();
		}
		result.files += count;
		result.before += before;
		result.after += after;
		return next;
	}

	private static boolean isToConvert(Path file, int level) throws IOException {
		// if the changes are in a file of their own, this one only names it
		return Files.exists(file) && !Files.exists(Path.of(file + FileBasedChangePackageImpl.FILE_OP_INDEX))
			&& CompressedFiles.isCompressed(file) != level > 0;
	}

	/* They are replaced with the next commit, so they stay uncompressed. */
	private static Set<String> getLatestStates(ProjectHistory project) {
		final Set<String> result = new HashSet<String>();
		for (final BranchInfo branch : project.getBranches()) {
			result.add(VersionImpl.FILE_PREFIX_PROJECTSTATE + branch.getHead().getIdentifier()
				+ VersionImpl.FILE_EXTENSION_PROJECTSTATE);
		}
		return result;
	}
}
