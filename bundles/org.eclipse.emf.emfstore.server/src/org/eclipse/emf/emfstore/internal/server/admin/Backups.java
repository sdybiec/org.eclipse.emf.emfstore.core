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

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.emfstore.internal.admin.AdminClient;
import org.eclipse.emf.emfstore.internal.admin.BackupArchive;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;

/**
 * Backs up a running server. Changes wait while the server's files are copied; the archive is made from the copy
 * afterwards.
 */
public class Backups {

	private static final int NOT_FOUND = 404;
	private static final int CONFLICT = 409;
	private static final int NOT_IMPLEMENTED = 501;
	private static final int INSUFFICIENT_STORAGE = 507;
	private static final String PREFIX = "emfstore-"; //$NON-NLS-1$
	private static final String STAGING = ".staging"; //$NON-NLS-1$
	/* one for all, because the schedule and administrators can ask at the same time */
	private static final AtomicBoolean RUNNING = new AtomicBoolean();

	private final Path home;
	private final Path folder;
	private final ServerSpace serverSpace;

	/**
	 * @param home the server's folder
	 * @param folder where the archives are kept
	 * @param serverSpace the server's data
	 */
	public Backups(Path home, Path folder, ServerSpace serverSpace) {
		this.home = home.toAbsolutePath().normalize();
		this.folder = folder.toAbsolutePath().normalize();
		this.serverSpace = serverSpace;
	}

	/**
	 * For a server that is stopped and keeps its data in files.
	 *
	 * @param home the server's folder
	 * @param folder where the archives are kept
	 */
	public Backups(Path home, Path folder) {
		this(home, folder, null);
	}

	/**
	 * Returns where the server's backups are kept.
	 *
	 * @param home the server's folder
	 * @return the folder, which may not exist yet
	 */
	public static Path getFolder(Path home) {
		final String folder = ServerConfiguration.getAdminSetting(ServerConfiguration.ADMIN_BACKUP_FOLDER, null);
		return folder == null ? home.resolve("backups") : Path.of(folder); //$NON-NLS-1$
	}

	/**
	 * Makes a backup.
	 *
	 * @param keep how many archives to keep, or <code>null</code> to keep all
	 * @return what was done
	 * @throws AdminException if a backup is running, or the server's data isn't in files
	 * @throws IOException if reading or writing fails
	 */
	// BEGIN SUPRESS CATCH EXCEPTION
	public Map<String, Object> create(Long keep) throws AdminException, IOException {
		if (serverSpace != null && !isInFiles(serverSpace.eResource())) {
			throw new AdminException(NOT_IMPLEMENTED,
				"This server doesn't keep its data in files. Back up its database instead."); //$NON-NLS-1$
		}
		if (!RUNNING.compareAndSet(false, true)) {
			throw new AdminException(CONFLICT, "A backup is already running."); //$NON-NLS-1$
		}
		try {
			if (!Files.exists(folder)) {
				Files.createDirectories(folder);
				BackupArchive.restrict(folder, true);
			}
			checkSpace();
			final Path staging = folder.resolve(STAGING);
			// what a crash left behind
			BackupArchive.clear(staging, true);
			Files.createDirectory(staging);
			BackupArchive.restrict(staging, true);
			try {
				return create(staging, keep);
			} finally {
				BackupArchive.clear(staging, true);
			}
		} finally {
			RUNNING.set(false);
		}
	}

	static boolean isInFiles(Resource resource) {
		return resource.getResourceSet().getURIConverter().normalize(resource.getURI()).isFile();
	}

	private Map<String, Object> create(final Path staging, Long keep) throws IOException {
		final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		final List<Path> vanished = new ArrayList<Path>();
		final long pausedNanos;
		try {
			pausedNanos = ServerLocks.<Long> runAlone(() -> {
				final long start = System.nanoTime();
				copy(staging, vanished);
				return System.nanoTime() - start;
			});
		} catch (final IOException ex) {
			throw ex;
		} catch (final Exception ex) {
			throw new IOException(ex);
		}
		// END SUPRESS CATCH EXCEPTION
		final Path archive = folder.resolve(PREFIX
			+ DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC).format(now) + ".zip"); //$NON-NLS-1$ //$NON-NLS-2$
		BackupArchive.write(staging, archive, Json.object("created", now, //$NON-NLS-1$
			"serverVersion", ServerConfiguration.getServerVersion()), getPassword()); //$NON-NLS-1$
		final List<Object> deleted = new ArrayList<Object>();
		if (keep != null) {
			final List<Path> archives = archives();
			for (final Path old : archives.subList((int) Math.min(Math.max(1, keep), archives.size()),
				archives.size())) {
				Files.delete(old);
				deleted.add(old.getFileName());
			}
		}
		final Map<String, Object> result = Json.object("backup", archive, "bytes", Files.size(archive), //$NON-NLS-1$ //$NON-NLS-2$
			"changesPausedMs", TimeUnit.NANOSECONDS.toMillis(pausedNanos), "deleted", deleted); //$NON-NLS-1$ //$NON-NLS-2$
		final List<String> warnings = new ArrayList<String>();
		final String missing = missing();
		if (missing != null) {
			warnings.add(missing);
		}
		if (!vanished.isEmpty()) {
			warnings.add("Another program changes files in the server's folder. These vanished and are not in the backup: " //$NON-NLS-1$
				+ vanished);
		}
		if (!warnings.isEmpty()) {
			result.put("warning", String.join(" ", warnings)); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return result;
	}

	/* The server's own files can't vanish, because this runs while the server changes nothing. */
	private void copy(final Path staging, final List<Path> vanished) throws IOException {
		// folders may be links to another disk
		Files.walkFileTree(home, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
			new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult preVisitDirectory(Path source, BasicFileAttributes attributes)
					throws IOException {
					if (source.equals(folder) || Trash.isTemporary(home, source)) {
						return FileVisitResult.SKIP_SUBTREE;
					}
					Files.createDirectories(staging.resolve(home.relativize(source).toString()));
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path source, BasicFileAttributes attributes) throws IOException {
					final Path relative = home.relativize(source);
					if (attributes.isRegularFile() && !relative.toString().equals(AdminClient.ACCESS_FILE)) {
						try {
							Files.copy(source, staging.resolve(relative.toString()),
								StandardCopyOption.COPY_ATTRIBUTES);
						} catch (final NoSuchFileException ex) {
							vanished.add(relative);
						}
					}
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFileFailed(Path source, IOException ex) throws IOException {
					if (ex instanceof NoSuchFileException && !source.equals(home)) {
						vanished.add(home.relativize(source));
						return FileVisitResult.CONTINUE;
					}
					throw ex;
				}
			});
	}

	/* A backup that fills the disk would keep the server from accepting changes. */
	private void checkSpace() throws AdminException, IOException {
		final long needed = serverSpace == null ? 0
			: (Long) new StorageReport(home, serverSpace, false).create(0).get("usedBytes") - getBytesIn(home); //$NON-NLS-1$
		final long free = DiskSpace.getFree(folder);
		if (free < needed + DiskSpace.getMinimum()) {
			throw new AdminException(INSUFFICIENT_STORAGE, "There is not enough space in " + folder + ": the backup needs " //$NON-NLS-1$ //$NON-NLS-2$
				+ needed + " bytes and " + DiskSpace.getMinimum() + " have to stay free, but there are only " + free //$NON-NLS-1$ //$NON-NLS-2$
				+ ". Delete old backups or set " + ServerConfiguration.ADMIN_BACKUP_FOLDER + " to another disk."); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/* the backups themselves don't become part of the next one */
	private long getBytesIn(Path parent) throws IOException {
		return folder.startsWith(parent) ? getBytes() : 0;
	}

	/* the name of a backup, or latest */
	Path find(String name) throws AdminException, IOException {
		if ("latest".equals(name)) { //$NON-NLS-1$
			final List<Path> archives = archives();
			if (archives.isEmpty()) {
				throw new AdminException(NOT_FOUND, "There is no backup yet."); //$NON-NLS-1$
			}
			return archives.get(0);
		}
		// the name comes from outside, so it must not lead to other files
		if (Files.isDirectory(folder)) {
			try (Stream<Path> files = Files.list(folder)) {
				final Optional<Path> result = files.filter(Files::isRegularFile)
					.filter(file -> file.toString().equals(name) || file.getFileName().toString().equals(name)).findFirst();
				if (result.isPresent()) {
					return result.get();
				}
			}
		}
		throw new AdminException(NOT_FOUND, "There is no backup " + name + " in " + folder + '.'); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private String missing() {
		final String passwords = ServerConfiguration.getProperties()
			.getProperty(ServerConfiguration.AUTHENTICATION_SPFV_FILEPATH);
		if (passwords != null && !passwords.isBlank()
			&& !new File(passwords).toPath().toAbsolutePath().normalize().startsWith(home)
			&& Files.exists(new File(passwords).toPath())) {
			return "The password file " + passwords + " is outside the server's folder and not in the backup."; //$NON-NLS-1$ //$NON-NLS-2$
		}
		return null;
	}

	private List<Path> archives() throws IOException {
		if (!Files.isDirectory(folder)) {
			return Collections.emptyList();
		}
		try (Stream<Path> files = Files.list(folder)) {
			return files.filter(file -> file.getFileName().toString().matches(PREFIX + "\\d{8}-\\d{6}-\\d{3}\\.zip")) //$NON-NLS-1$
				.sorted(Collections.reverseOrder()).toList();
		}
	}

	/**
	 * Returns the size of all backups.
	 *
	 * @return the size in bytes
	 * @throws IOException if they can't be read
	 */
	long getBytes() throws IOException {
		long result = 0;
		for (final Path archive : archives()) {
			result += Files.size(archive);
		}
		return result;
	}

	/**
	 * Lists the archives.
	 *
	 * @return the archives, the latest first
	 * @throws IOException if the folder can't be read
	 */
	List<Object> list() throws IOException {
		final List<Object> result = new ArrayList<Object>();
		for (final Path archive : archives()) {
			result.add(Json.object("created", getTime(archive), "bytes", Files.size(archive), "encrypted", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				isEncrypted(archive), "file", archive)); //$NON-NLS-1$
		}
		return result;
	}

	/**
	 * Returns when the latest backup was made.
	 *
	 * @return the time, or <code>null</code>
	 * @throws IOException if the folder can't be read
	 */
	Instant getLatest() throws IOException {
		final List<Path> archives = archives();
		return archives.isEmpty() ? null : getTime(archives.get(0));
	}

	/* null if a copy to another place left a damaged one behind */
	private static Boolean isEncrypted(Path archive) {
		try {
			return BackupArchive.isEncrypted(archive);
		} catch (final IOException ex) {
			return null;
		}
	}

	/**
	 * Returns the password for new backups, which also reads the existing ones.
	 *
	 * @return the password, or <code>null</code> if backups aren't encrypted
	 */
	static char[] getPassword() {
		final String password = ServerConfiguration.getAdminSetting(ServerConfiguration.ADMIN_BACKUP_PASSWORD, null);
		return password == null ? null : password.toCharArray();
	}

	private static Instant getTime(Path archive) {
		final String name = archive.getFileName().toString();
		return Instant.from(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC) //$NON-NLS-1$
			.parse(name.substring(PREFIX.length(), name.length() - ".zip".length()))); //$NON-NLS-1$
	}
}
