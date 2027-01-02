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
package org.eclipse.emf.emfstore.internal.common.model.util;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Files that can be compressed with gzip and keep their name either way. Their content tells which they are: gzip starts
 * with the bytes 1F 8B, which no XML file does. So a folder can have both, and nothing has to look for two names.
 */
public final class CompressedFiles {

	private static final int BUFFER = 1 << 16;
	private static final int MAGIC_1 = GZIPInputStream.GZIP_MAGIC & 0xFF;
	private static final int MAGIC_2 = GZIPInputStream.GZIP_MAGIC >> 8;

	private CompressedFiles() {
	}

	/**
	 * Returns whether a file is compressed.
	 *
	 * @param file the file
	 * @return whether it is
	 * @throws IOException if it can't be read
	 */
	public static boolean isCompressed(Path file) throws IOException {
		try (InputStream in = Files.newInputStream(file)) {
			return isMagic(in.readNBytes(2));
		}
	}

	private static boolean isMagic(byte[] start) {
		return start.length == 2 && (start[0] & 0xFF) == MAGIC_1 && (start[1] & 0xFF) == MAGIC_2;
	}

	/**
	 * Reads a file as if it weren't compressed.
	 *
	 * @param file the file
	 * @return its uncompressed content
	 * @throws IOException if it can't be read
	 */
	public static InputStream open(Path file) throws IOException {
		return uncompress(Files.newInputStream(file));
	}

	/**
	 * Uncompresses a stream if it is compressed.
	 *
	 * @param in the stream, which is closed if this fails
	 * @return the uncompressed content
	 * @throws IOException if it can't be read
	 */
	public static InputStream uncompress(InputStream in) throws IOException {
		try {
			final PushbackInputStream result = new PushbackInputStream(in, 2);
			final byte[] start = result.readNBytes(2);
			result.unread(start);
			return isMagic(start) ? new GZIPInputStream(result, BUFFER) : result;
		} catch (final IOException ex) {
			in.close();
			throw ex;
		}
	}

	/**
	 * Compresses what is written to a stream.
	 *
	 * @param out the stream
	 * @param level the gzip level, 1 to 9
	 * @return the stream to write to
	 * @throws IOException if writing fails
	 */
	public static OutputStream compress(OutputStream out, final int level) throws IOException {
		return new BufferedOutputStream(new GZIPOutputStream(out, BUFFER) {
			{
				def.setLevel(level);
			}
		}, BUFFER);
	}

	/**
	 * Compresses or uncompresses a file. It is replaced only after its new content was read back, and a crash leaves
	 * either the old or the new one.
	 *
	 * @param file the file
	 * @param level the gzip level, 1 to 9, or 0 to uncompress it
	 * @return whether the file was changed: <code>false</code> if it doesn't exist or is already as wanted
	 * @throws IOException if that fails, which leaves the file as it was
	 */
	public static boolean convert(Path file, int level) throws IOException {
		if (!Files.exists(file) || isCompressed(file) == level > 0) {
			return false;
		}
		try (AtomicFileGroup group = AtomicFileGroup.begin(file.toAbsolutePath().getParent().toFile())) {
			stage(file, level);
			group.commit();
		}
		return true;
	}

	/**
	 * Writes a file compressed or uncompressed into the group that is open on its folder in this thread, and compares the
	 * two. If this fails, the group can go on without the file.
	 *
	 * @param file the file
	 * @param level the gzip level, 1 to 9, or 0 to uncompress it
	 * @return the new size
	 * @throws IOException if that fails
	 */
	public static long stage(Path file, int level) throws IOException {
		final File target = AtomicFileGroup.target(file.toFile());
		if (target.equals(file.toFile())) {
			// it would be overwritten while it is read
			throw new IllegalStateException("No group is open on the folder of " + file); //$NON-NLS-1$
		}
		boolean done = false;
		try {
			try (InputStream in = open(file); OutputStream out = write(target.toPath(), level)) {
				in.transferTo(out);
			}
			if (!hasSameContent(file, target.toPath())) {
				throw new IOException(file + " can't be read back after converting it"); //$NON-NLS-1$
			}
			done = true;
			return target.length();
		} finally {
			if (!done) {
				Files.deleteIfExists(target.toPath());
			}
		}
	}

	private static OutputStream write(Path file, int level) throws IOException {
		final OutputStream out = Files.newOutputStream(file);
		return level > 0 ? compress(out, level) : new BufferedOutputStream(out, BUFFER);
	}

	/**
	 * Returns whether two files have the same content, compressed or not.
	 *
	 * @param one a file
	 * @param other another
	 * @return whether they have
	 * @throws IOException if one of them can't be read
	 */
	public static boolean hasSameContent(Path one, Path other) throws IOException {
		try (InputStream first = new BufferedInputStream(open(one)); InputStream second = new BufferedInputStream(open(other))) {
			while (true) {
				final byte[] expected = first.readNBytes(BUFFER);
				if (!Arrays.equals(expected, second.readNBytes(BUFFER))) {
					return false;
				}
				if (expected.length == 0) {
					return true;
				}
			}
		}
	}
}
