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

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;

/**
 * Saves a group of files in one directory so that, after a crash at any point, the directory holds either all of
 * the group's new files or none of them.
 * <p>
 * While a group is open on a thread, writers ask {@link #target(File)} where to write a file of the directory, and
 * get a staged file next to it. Committing the group forces the staged files to disk, writes a marker file that
 * lists them, renames each into place and deletes the marker. {@link #recover(File)}, run before the directory's
 * files are read, finishes the renames if the marker exists and otherwise deletes stray staged files.
 * <p>
 * Groups nest: a group begun on the same directory while one is open joins it, and only the outermost commit
 * writes. If any level is closed without committing, or {@link #fail()} is called, the whole group is discarded and
 * the directory keeps its previous files.
 */
public final class AtomicFileGroup implements Closeable {

	/** The suffix of a staged file. */
	public static final String STAGED_SUFFIX = ".staged"; //$NON-NLS-1$

	/** The name of the marker file that lists a committed group's files while they are renamed into place. */
	public static final String MARKER = "staged-save.list"; //$NON-NLS-1$

	private static final ThreadLocal<Group> CURRENT = new ThreadLocal<Group>();

	private static final AtomicFileGroup NONE = new AtomicFileGroup(null);

	private static volatile Runnable stepListener;

	private final Group group;
	private boolean done;

	private AtomicFileGroup(Group group) {
		this.group = group;
	}

	/**
	 * Begins a group on a directory, or joins the group already open on it in this thread.
	 *
	 * @param directory the directory, or {@code null} to write files directly
	 * @return the group, to commit and then close
	 */
	public static AtomicFileGroup begin(File directory) {
		if (directory == null) {
			return NONE;
		}
		final Group current = CURRENT.get();
		if (current != null) {
			if (!current.directory.equals(directory.getAbsoluteFile())) {
				return NONE;
			}
			current.depth++;
			return new AtomicFileGroup(current);
		}
		final Group group = new Group(directory.getAbsoluteFile());
		CURRENT.set(group);
		return new AtomicFileGroup(group);
	}

	/**
	 * Begins a group on the directory that a resource is stored in, see {@link #begin(File)}. A resource that isn't
	 * stored in a file is written directly.
	 *
	 * @param resource the resource
	 * @return the group, to commit and then close
	 */
	public static AtomicFileGroup beginFor(Resource resource) {
		if (resource == null || resource.getURI() == null || resource.getResourceSet() == null) {
			return NONE;
		}
		final URI uri = resource.getResourceSet().getURIConverter().normalize(resource.getURI());
		return uri.isFile() ? begin(new File(uri.toFileString()).getAbsoluteFile().getParentFile()) : NONE;
	}

	/**
	 * Returns where to write a file: a staged file if a group is open on the file's directory in this thread,
	 * otherwise the file itself.
	 *
	 * @param file the file to write
	 * @return the file to write to
	 */
	public static File target(File file) {
		final Group group = CURRENT.get();
		if (group == null) {
			return file;
		}
		final File absolute = file.getAbsoluteFile();
		if (!group.directory.equals(absolute.getParentFile())) {
			return file;
		}
		group.files.add(absolute.getName());
		return new File(absolute.getPath() + STAGED_SUFFIX);
	}

	/**
	 * Opens a stream to write a file, staged if a group is open on its directory in this thread.
	 *
	 * @param file the file to write
	 * @return the stream
	 * @throws IOException if the file cannot be opened
	 */
	public static OutputStream openOutputStream(File file) throws IOException {
		final File target = target(file);
		final File parent = target.getAbsoluteFile().getParentFile();
		if (parent != null) {
			parent.mkdirs();
		}
		return new FileOutputStream(target);
	}

	/**
	 * Copies a file, staging the copy if a group is open on the target's directory in this thread.
	 *
	 * @param from the file to copy
	 * @param to the file to write
	 * @throws IOException if the copy fails
	 */
	public static void copy(File from, File to) throws IOException {
		final File target = target(to);
		if (target == to) {
			FileUtil.copyFile(from, to);
		} else {
			Files.copy(from.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
		step();
	}

	/**
	 * Marks the group open in this thread as failed, so that it is discarded instead of committed. Call it when a
	 * write of the group fails but the failure is not passed on.
	 */
	public static void fail() {
		final Group group = CURRENT.get();
		if (group != null) {
			group.failed = true;
		}
	}

	/**
	 * Runs an action once the files written so far are in place: after the group open in this thread is committed, or
	 * at once if none is open. If the group is discarded or its commit fails, the action does not run.
	 *
	 * @param action the action
	 */
	public static void afterCommit(Runnable action) {
		final Group group = CURRENT.get();
		if (group == null) {
			action.run();
		} else {
			group.afterCommit.add(action);
		}
	}

	/**
	 * Commits this level of the group. The outermost level writes the group's files into place, unless a level
	 * failed.
	 *
	 * @throws IOException if the files cannot be written into place; the directory then holds either all of the
	 *             group's new files or, after {@link #recover(File)}, none of them
	 */
	public void commit() throws IOException {
		if (group == null || done) {
			return;
		}
		done = true;
		if (--group.depth > 0) {
			return;
		}
		CURRENT.remove();
		if (group.failed) {
			group.discard();
			throw new IOException("A write of the group failed; the previous files are kept."); //$NON-NLS-1$
		}
		group.commit();
		for (final Runnable action : group.afterCommit) {
			action.run();
		}
	}

	/**
	 * Closes this level. A level closed without being committed discards the whole group.
	 */
	public void close() {
		if (group == null || done) {
			return;
		}
		done = true;
		group.failed = true;
		if (--group.depth == 0) {
			CURRENT.remove();
			group.discard();
		}
	}

	/**
	 * Finishes or discards a group that a crash interrupted. Run it before reading the directory's files.
	 *
	 * @param directory the directory
	 * @throws IOException if a file cannot be renamed into place
	 */
	public static void recover(File directory) throws IOException {
		final File marker = new File(directory, MARKER);
		if (marker.isFile()) {
			for (final String name : Files.readAllLines(marker.toPath(), StandardCharsets.UTF_8)) {
				if (name.isEmpty()) {
					continue;
				}
				final File staged = new File(directory, name + STAGED_SUFFIX);
				if (staged.isFile()) {
					move(staged, new File(directory, name));
				}
			}
			syncDirectory(directory);
			Files.delete(marker.toPath());
		}
		final File[] stray = directory.listFiles();
		if (stray != null) {
			for (final File file : stray) {
				if (file.getName().endsWith(STAGED_SUFFIX)) {
					Files.deleteIfExists(file.toPath());
				}
			}
		}
	}

	/**
	 * Recovers each subdirectory of a directory, see {@link #recover(File)}.
	 *
	 * @param directory the directory
	 */
	public static void recoverSubdirectories(File directory) {
		final File[] children = directory.listFiles();
		if (children == null) {
			return;
		}
		for (final File child : children) {
			if (child.isDirectory()) {
				try {
					recover(child);
				} catch (final IOException ex) {
					ModelUtil.logException("Could not recover the files saved in " + child, ex); //$NON-NLS-1$
				}
			}
		}
	}

	/**
	 * Sets a listener called after each step that changes the directory outside an output stream: a copy, the
	 * marker, each rename and the marker's removal. For tests that stop a save partway.
	 *
	 * @param listener the listener, or {@code null}
	 */
	public static void setStepListener(Runnable listener) {
		stepListener = listener;
	}

	private static void step() {
		final Runnable listener = stepListener;
		if (listener != null) {
			listener.run();
		}
	}

	private static void move(File from, File to) throws IOException {
		try {
			Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE,
				StandardCopyOption.REPLACE_EXISTING);
		} catch (final AtomicMoveNotSupportedException ex) {
			Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
	}

	/**
	 * Forces a file's content to the disk.
	 *
	 * @param file the file
	 * @throws IOException if that fails
	 */
	public static void force(File file) throws IOException {
		final FileChannel channel = FileChannel.open(file.toPath(), StandardOpenOption.WRITE);
		try {
			channel.force(true);
		} finally {
			channel.close();
		}
	}

	private static void syncDirectory(File directory) {
		// Not every platform can open a directory to force it; the renames are then as durable as it allows.
		try {
			final FileChannel channel = FileChannel.open(directory.toPath(), StandardOpenOption.READ);
			try {
				channel.force(true);
			} finally {
				channel.close();
			}
		} catch (final IOException ex) {
			return;
		}
	}

	/** The state shared by the nested levels of a group. */
	private static final class Group {
		private final File directory;
		private final Set<String> files = new LinkedHashSet<String>();
		private final List<Runnable> afterCommit = new ArrayList<Runnable>();
		private int depth = 1;
		private boolean failed;

		Group(File directory) {
			this.directory = directory;
		}

		void commit() throws IOException {
			final List<String> written = new ArrayList<String>();
			for (final String name : files) {
				final File staged = new File(directory, name + STAGED_SUFFIX);
				if (staged.isFile()) {
					force(staged);
					written.add(name);
				}
			}
			if (written.isEmpty()) {
				return;
			}
			final File marker = new File(directory, MARKER);
			final File markerStaged = new File(directory, MARKER + ".new"); //$NON-NLS-1$
			Files.write(markerStaged.toPath(), String.join("\n", written).getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
			force(markerStaged);
			move(markerStaged, marker);
			syncDirectory(directory);
			step();
			for (final String name : written) {
				move(new File(directory, name + STAGED_SUFFIX), new File(directory, name));
				step();
			}
			syncDirectory(directory);
			Files.delete(marker.toPath());
			step();
		}

		void discard() {
			for (final String name : files) {
				try {
					Files.deleteIfExists(new File(directory, name + STAGED_SUFFIX).toPath());
				} catch (final IOException ex) {
					ModelUtil.logException(ex);
				}
			}
		}
	}
}
