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
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.CompressedFiles;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.core.subinterfaces.FileTransferSubInterfaceImpl;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.VersionImpl;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;

/**
 * Tells what takes up space in the server's folder. It reads only names and sizes, and clients don't wait for it.
 */
final class StorageReport {

	/** The sizes of one project's files. */
	private static final class Sizes {
		private long all;
		private long states;
		private long changes;
		private long attachments;
		private long compressed;
	}

	private final Path home;
	private final ServerSpace serverSpace;
	private final boolean countCompressed;
	private final Map<String, Sizes> projects = new LinkedHashMap<String, Sizes>();
	private long used;
	private long trash;

	/* To count the compressed files, each has to be opened. */
	StorageReport(Path home, ServerSpace serverSpace, boolean countCompressed) {
		this.home = home;
		this.serverSpace = serverSpace;
		this.countCompressed = countCompressed;
	}

	/**
	 * Measures the folder.
	 *
	 * @param backupsBytes the size of the backups
	 * @return the report, largest project first
	 * @throws IOException if the folder can't be read
	 */
	Map<String, Object> create(long backupsBytes) throws IOException {
		// folders may be links to another disk
		Files.walkFileTree(home, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
			new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
					if (attributes.isRegularFile()) {
						count(home.relativize(file), attributes.size());
					}
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFileFailed(Path file, IOException ex) throws IOException {
					if (ex instanceof NoSuchFileException && !file.equals(home)) {
						// deleted meanwhile
						return FileVisitResult.CONTINUE;
					}
					throw ex;
				}
			});
		return Json.object("usedBytes", used, "trashBytes", trash, "backupsBytes", backupsBytes, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			"diskFreeBytes", Files.getFileStore(home).getUsableSpace(), "projects", getProjects()); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private void count(Path file, long size) throws IOException {
		used += size;
		final String folder = file.getName(0).toString();
		trash += folder.equals(Trash.FOLDER) ? size : 0;
		if (file.getNameCount() < 2 || !folder.startsWith(XMIServerURIConverter.FILE_PREFIX_PROJECTFOLDER)) {
			return;
		}
		final Sizes sizes = projects.computeIfAbsent(
			folder.substring(XMIServerURIConverter.FILE_PREFIX_PROJECTFOLDER.length()), id -> new Sizes());
		sizes.all += size;
		final String name = file.getName(1).toString();
		if (name.startsWith(VersionImpl.FILE_PREFIX_PROJECTSTATE)) {
			sizes.states += size;
		} else if (name.startsWith(VersionImpl.FILE_PREFIX_CHANGEPACKAGE)) {
			sizes.changes += size;
		} else if (name.equals(FileTransferSubInterfaceImpl.ATTACHMENT_FOLDER)) {
			sizes.attachments += size;
		}
		if (countCompressed && StorageConverter.isConvertible(name) && isCompressed(home.resolve(file))) {
			sizes.compressed++;
		}
	}

	private static boolean isCompressed(Path file) throws IOException {
		try {
			return CompressedFiles.isCompressed(file);
		} catch (final NoSuchFileException ex) {
			// deleted meanwhile
			return false;
		}
	}

	private List<Object> getProjects() {
		final List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			for (final ProjectHistory project : serverSpace.getProjects()) {
				final String id = project.getProjectId().getId();
				final Sizes sizes = projects.remove(id);
				result.add(row(project.getProjectName(), id, sizes == null ? new Sizes() : sizes,
					project.getVersions().size() - 1, project.getTrimmedTo()));
			}
		}
		// projects that were deleted without their attachments
		for (final Map.Entry<String, Sizes> left : projects.entrySet()) {
			result.add(row("(deleted)", left.getKey(), left.getValue(), null, null)); //$NON-NLS-1$
		}
		result.sort(Comparator.comparing((Map<String, Object> row) -> (Long) row.get("bytes")).reversed()); //$NON-NLS-1$
		return new ArrayList<Object>(result);
	}

	private static Map<String, Object> row(String name, String id, Sizes sizes, Integer latest, Integer completeFrom) {
		return Json.object("name", name, "bytes", sizes.all, "statesBytes", sizes.states, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			"changesBytes", sizes.changes, "attachmentsBytes", sizes.attachments, //$NON-NLS-1$ //$NON-NLS-2$
			"compressedFiles", sizes.compressed, //$NON-NLS-1$
			"latest", latest, "completeFrom", completeFrom, "id", id); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}
}
