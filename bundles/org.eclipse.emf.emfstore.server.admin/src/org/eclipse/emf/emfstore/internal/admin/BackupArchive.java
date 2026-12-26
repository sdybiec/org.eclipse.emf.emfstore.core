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
package org.eclipse.emf.emfstore.internal.admin;

import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * The format of a server's backup: a zip file with the files of the server's folder below <code>data/</code> and a
 * manifest that names each file with its size and SHA-256 hash. The archive contains the server's key and password
 * hashes, so only its owner can read it.
 */
public final class BackupArchive {

	/** The name of the manifest. */
	private static final String MANIFEST = "emfstore-backup.json"; //$NON-NLS-1$
	private static final String DATA = "data/"; //$NON-NLS-1$
	private static final String ENCRYPTION = "emfstore-encryption.json"; //$NON-NLS-1$
	private static final long FORMAT = 1;
	private static final int BUFFER = 64 * 1024;

	private BackupArchive() {
	}

	/**
	 * Writes an archive. The file appears under its name only when it is complete.
	 *
	 * @param folder the folder with the files to store, which must not change meanwhile
	 * @param archive the file to write, which must not exist
	 * @param information what the manifest says about the server
	 * @param password encrypts the backup, unless it is <code>null</code>
	 * @return the manifest
	 * @throws IOException if reading or writing fails
	 */
	public static Map<String, Object> write(Path folder, Path archive, Map<String, Object> information, char[] password)
		throws IOException {
		final BackupCipher cipher = password == null ? null : BackupCipher.create(password);
		final Path part = archive.resolveSibling(archive.getFileName() + ".part"); //$NON-NLS-1$
		Files.deleteIfExists(part);
		Files.createFile(part);
		restrict(part, false);
		try {
			final Map<String, Object> manifest = new LinkedHashMap<String, Object>();
			manifest.put("format", FORMAT); //$NON-NLS-1$
			manifest.putAll(information);
			final List<Object> entries = new ArrayList<Object>();
			manifest.put("files", entries); //$NON-NLS-1$
			try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(part))) {
				if (cipher != null) {
					// what is encrypted can't be compressed any more
					zip.setLevel(Deflater.NO_COMPRESSION);
					zip.putNextEntry(new ZipEntry(ENCRYPTION));
					zip.write(Json.write(cipher.getParameters()).getBytes(StandardCharsets.UTF_8));
					zip.closeEntry();
				}
				for (final Path file : list(folder)) {
					final String name = folder.relativize(file).toString().replace(File.separatorChar, '/');
					// encrypted files are numbered, because their names tell something, too
					final int number = entries.size() + 1;
					zip.putNextEntry(new ZipEntry(DATA + (cipher == null ? name : number)));
					try (InputStream in = Files.newInputStream(file); OutputStream out = open(cipher, number, zip)) {
						entries.add(copy(name, in, out));
					}
					zip.closeEntry();
				}
				zip.putNextEntry(new ZipEntry(MANIFEST));
				try (OutputStream out = open(cipher, 0, zip)) {
					out.write(Json.write(manifest).getBytes(StandardCharsets.UTF_8));
				}
				zip.closeEntry();
			}
			force(part);
			Files.move(part, archive, StandardCopyOption.ATOMIC_MOVE);
			return manifest;
		} finally {
			Files.deleteIfExists(part);
		}
	}

	/* closing the result leaves the zip file open */
	private static OutputStream open(BackupCipher cipher, int number, ZipOutputStream zip) {
		return cipher != null ? cipher.encrypt(number, zip) : new FilterOutputStream(zip) {
			@Override
			public void write(byte[] data, int offset, int length) throws IOException {
				out.write(data, offset, length);
			}

			@Override
			public void close() {
				// the zip file goes on
			}
		};
	}

	/**
	 * Says whether a backup is encrypted.
	 *
	 * @param archive the backup
	 * @return <code>true</code> if a password is needed to read it
	 * @throws IOException if it can't be read
	 */
	public static boolean isEncrypted(Path archive) throws IOException {
		try (ZipFile zip = open(archive)) {
			return zip.getEntry(ENCRYPTION) != null;
		}
	}

	private static BackupCipher getCipher(ZipFile zip, char[] password) throws IOException {
		final ZipEntry entry = zip.getEntry(ENCRYPTION);
		if (entry == null) {
			return null;
		}
		if (password == null) {
			throw new IOException(zip.getName() + " is encrypted. It needs the password that it was made with."); //$NON-NLS-1$
		}
		try (InputStream in = zip.getInputStream(entry)) {
			return BackupCipher.open(Json.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8)), password);
		} catch (final IllegalArgumentException ex) {
			throw new IOException("The description of the backup's encryption is damaged.", ex); //$NON-NLS-1$
		}
	}

	private static InputStream read(ZipFile zip, ZipEntry entry, BackupCipher cipher, int number) throws IOException {
		final InputStream in = zip.getInputStream(entry);
		return cipher == null ? in : cipher.decrypt(number, in);
	}

	private static List<Path> list(Path folder) throws IOException {
		try (Stream<Path> files = Files.walk(folder)) {
			return files.filter(Files::isRegularFile).sorted().toList();
		}
	}

	private static Map<String, Object> copy(String name, InputStream in, OutputStream out) throws IOException {
		final MessageDigest digest = sha256();
		long size = 0;
		final DigestInputStream source = new DigestInputStream(in, digest);
		final byte[] buffer = new byte[BUFFER];
		int count = source.read(buffer);
		while (count >= 0) {
			out.write(buffer, 0, count);
			size += count;
			count = source.read(buffer);
		}
		return Json.object("name", name, "size", size, "sha256", HexFormat.of().formatHex(digest.digest())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	/**
	 * Reads an archive to its end and compares every file with the manifest.
	 *
	 * @param archive the archive
	 * @param password the password of an encrypted backup, or <code>null</code>
	 * @return the manifest
	 * @throws IOException if the archive is damaged, incomplete or no backup
	 */
	public static Map<String, Object> verify(Path archive, char[] password) throws IOException {
		try (ZipFile zip = open(archive)) {
			return verify(zip, null, all(), getCipher(zip, password));
		}
	}

	private static Predicate<String> all() {
		return name -> true;
	}

	/**
	 * Copies some of the files of a backup into a folder. All of them are checked.
	 *
	 * @param archive the backup
	 * @param folder an existing folder
	 * @param wanted decides by the name, with slashes, what is copied
	 * @param password the password of an encrypted backup, or <code>null</code>
	 * @return the manifest
	 * @throws IOException if the backup is damaged; then the folder may have some of the files
	 */
	public static Map<String, Object> extract(Path archive, Path folder, Predicate<String> wanted,
		char[] password) throws IOException {
		try (ZipFile zip = open(archive)) {
			return verify(zip, folder.toAbsolutePath().normalize(), wanted, getCipher(zip, password));
		}
	}

	/**
	 * Checks an archive and then restores the server's folder from it.
	 *
	 * @param archive the archive
	 * @param home the server's folder, which must be empty or not exist
	 * @param password the password of an encrypted backup, or <code>null</code>
	 * @return the manifest
	 * @throws IOException if the archive is not valid, the folder is not empty or writing fails. The folder is empty
	 *             afterwards
	 */
	public static Map<String, Object> restore(Path archive, Path home, char[] password) throws IOException {
		final Path target = home.toAbsolutePath().normalize();
		if (Files.exists(target)) {
			try (Stream<Path> files = Files.list(target)) {
				if (files.findAny().isPresent()) {
					throw new IOException(target + " is not empty. A backup is only restored into an empty folder."); //$NON-NLS-1$
				}
			}
		}
		try (ZipFile zip = open(archive)) {
			final BackupCipher cipher = getCipher(zip, password);
			// first without writing anything
			verify(zip, null, all(), cipher);
			final boolean existed = Files.exists(target);
			Files.createDirectories(target);
			restrict(target, true);
			try {
				return verify(zip, target, all(), cipher);
			} catch (final IOException ex) {
				clear(target, !existed);
				throw ex;
			}
		}
	}

	private static ZipFile open(Path archive) throws IOException {
		if (!Files.isRegularFile(archive)) {
			throw new IOException("There is no file " + archive + '.'); //$NON-NLS-1$
		}
		try {
			return new ZipFile(archive.toFile());
		} catch (final java.util.zip.ZipException ex) {
			throw new IOException(archive + " is not a complete zip file: " + ex.getMessage(), ex); //$NON-NLS-1$
		}
	}

	private static Map<String, Object> verify(ZipFile zip, Path target, Predicate<String> wanted,
		BackupCipher cipher) throws IOException {
		final ZipEntry manifestEntry = zip.getEntry(MANIFEST);
		if (manifestEntry == null) {
			throw new IOException(zip.getName() + " is not a backup of an EMFStore server."); //$NON-NLS-1$
		}
		final Map<String, Object> manifest;
		final List<?> files;
		try (InputStream in = read(zip, manifestEntry, cipher, 0)) {
			manifest = Json.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
			files = (List<?>) manifest.get("files"); //$NON-NLS-1$
		} catch (final IllegalArgumentException | ClassCastException ex) {
			throw new IOException("The backup's manifest is damaged.", ex); //$NON-NLS-1$
		}
		if (!Long.valueOf(FORMAT).equals(manifest.get("format")) || files == null) { //$NON-NLS-1$
			throw new IOException("The backup has format " + manifest.get("format") //$NON-NLS-1$ //$NON-NLS-2$
				+ ". This version reads format " + FORMAT + '.'); //$NON-NLS-1$
		}
		if (files.size() + (cipher == null ? 1 : 2) != zip.size()) {
			throw new IOException("The backup has other files than its manifest says."); //$NON-NLS-1$
		}
		int number = 0;
		for (final Object file : files) {
			number++;
			final Object name = file instanceof Map ? ((Map<?, ?>) file).get("name") : null; //$NON-NLS-1$
			final ZipEntry entry = name == null ? null : zip.getEntry(DATA + (cipher == null ? name : number));
			if (entry == null) {
				throw new IOException("The backup lacks the file " + name + '.'); //$NON-NLS-1$
			}
			final Map<String, Object> actual;
			try (InputStream in = read(zip, entry, cipher, number);
				OutputStream out = target == null || !wanted.test(name.toString()) ? OutputStream.nullOutputStream()
					: create(target, name.toString())) {
				actual = copy(name.toString(), in, out);
			}
			if (!actual.equals(file)) {
				throw new IOException("The file " + name + " in the backup is damaged."); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return manifest;
	}

	private static OutputStream create(Path target, String name) throws IOException {
		final Path file = target.resolve(name).normalize();
		if (!file.startsWith(target) || file.equals(target)) {
			throw new IOException("The backup contains a file outside the server's folder: " + name); //$NON-NLS-1$
		}
		Files.createDirectories(file.getParent());
		Files.createFile(file);
		restrict(file, false);
		return Files.newOutputStream(file);
	}

	/**
	 * Deletes what is in a folder. Links are deleted, not followed.
	 *
	 * @param folder the folder
	 * @param itself whether to delete the folder too
	 * @throws IOException if something can't be deleted
	 */
	public static void clear(Path folder, boolean itself) throws IOException {
		if (!Files.exists(folder)) {
			return;
		}
		final List<Path> files;
		try (Stream<Path> stream = Files.walk(folder)) {
			files = new ArrayList<Path>(stream.toList());
		}
		for (int i = files.size() - 1; i > 0; i--) {
			Files.delete(files.get(i));
		}
		if (itself) {
			Files.delete(folder);
		}
	}

	/**
	 * Lets only the owner access a file or folder, where the file system supports that.
	 *
	 * @param file the file or folder
	 * @param folder whether it is a folder
	 * @throws IOException if the permissions can't be set
	 */
	public static void restrict(Path file, boolean folder) throws IOException {
		if (Files.getFileStore(file).supportsFileAttributeView("posix")) { //$NON-NLS-1$
			Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(folder ? "rwx------" : "rw-------")); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	private static void force(Path file) throws IOException {
		try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(file,
			Set.of(java.nio.file.StandardOpenOption.WRITE))) {
			channel.force(true);
		}
	}

	/**
	 * Returns a digest.
	 *
	 * @return a new SHA-256 digest
	 */
	static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256"); //$NON-NLS-1$
		} catch (final NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
