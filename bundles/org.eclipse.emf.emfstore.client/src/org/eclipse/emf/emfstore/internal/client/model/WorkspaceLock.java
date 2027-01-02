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
package org.eclipse.emf.emfstore.internal.client.model;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;

/**
 * Keeps two processes from using the same workspace directory. Each writes the list of local projects whole, as it is in
 * its memory, so the one that saves last would drop the projects that the other added, with their uncommitted changes.
 */
final class WorkspaceLock {

	/** The system property that turns this off. */
	static final String PROPERTY = "emfstore.workspace.lock"; //$NON-NLS-1$

	/** The file in the workspace directory. It stays there; only the lock on it counts, which ends with the process. */
	static final String NAME = "workspace.lock"; //$NON-NLS-1$

	private static final Map<Path, WorkspaceLock> HELD = new HashMap<>();

	private final Path file;
	private final FileChannel channel;
	/** The workspaces of this process that use the directory. They may share it, as they always could. */
	private final Set<Object> owners = Collections.newSetFromMap(new WeakHashMap<>());

	private WorkspaceLock(Path file, FileChannel channel) {
		this.file = file;
		this.channel = channel;
	}

	/**
	 * Locks a workspace directory for this process.
	 *
	 * @param directory the directory, which is created if it is missing
	 * @param owner who uses it, until {@link #release(Object)}
	 * @throws IllegalStateException if another process uses it
	 */
	static synchronized void acquire(File directory, Object owner) {
		if (!Boolean.parseBoolean(System.getProperty(PROPERTY, "true"))) { //$NON-NLS-1$
			return;
		}
		final Path file = directory.toPath().toAbsolutePath().normalize().resolve(NAME);
		WorkspaceLock lock = HELD.get(file);
		if (lock != null && !Files.exists(file)) {
			// the directory was deleted meanwhile, and the lock with it
			lock.close();
			lock = null;
		}
		if (lock == null) {
			lock = open(file);
			if (lock == null) {
				return;
			}
			HELD.put(file, lock);
		}
		lock.owners.add(owner);
	}

	/** @return <code>null</code> if files can't be locked there, which mustn't keep anyone from working */
	private static WorkspaceLock open(Path file) {
		FileChannel channel = null;
		boolean locked = false;
		try {
			Files.createDirectories(file.getParent());
			channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
			locked = channel.tryLock() != null;
		} catch (final OverlappingFileLockException ex) {
			// other code of this process, such as another class loader's EMFStore
			locked = false;
		} catch (final IOException ex) {
			close(channel);
			ModelUtil.logWarning("The workspace " + file.getParent() //$NON-NLS-1$
				+ " can't be locked. Don't use it from two programs at the same time.", ex); //$NON-NLS-1$
			return null;
		}
		if (!locked) {
			close(channel);
			throw new IllegalStateException("Another program uses the workspace " + file.getParent() //$NON-NLS-1$
				+ ". Close it, or give each program a workspace directory or profile of its own."); //$NON-NLS-1$
		}
		return new WorkspaceLock(file, channel);
	}

	/**
	 * Unlocks the directory, unless another workspace of this process still uses it.
	 *
	 * @param owner who used it
	 */
	static synchronized void release(Object owner) {
		for (final WorkspaceLock lock : HELD.values().toArray(new WorkspaceLock[0])) {
			if (lock.owners.remove(owner) && lock.owners.isEmpty()) {
				lock.close();
			}
		}
	}

	private void close() {
		HELD.remove(file);
		close(channel);
	}

	private static void close(FileChannel channel) {
		if (channel != null) {
			try {
				channel.close();
			} catch (final IOException ex) {
				ModelUtil.logException(ex);
			}
		}
	}
}
