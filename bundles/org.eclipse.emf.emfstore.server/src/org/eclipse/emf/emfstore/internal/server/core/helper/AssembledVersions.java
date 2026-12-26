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
package org.eclipse.emf.emfstore.internal.server.core.helper;

import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.LinkedList;

import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Version;

/**
 * Keeps the versions that were assembled last from a saved project and the changes after it. So a
 * version that is asked for again is there at once, and a slightly later one needs only the changes in between.
 * <p>
 * What a version contains never changes, so nothing has to be updated here. A kept project must not be changed or added
 * to a resource; take a copy for that. The projects are given up when the server needs the memory.
 */
public final class AssembledVersions {

	private static final AssembledVersions INSTANCE = new AssembledVersions();

	/** The one used last comes first. */
	private final LinkedList<Entry> entries = new LinkedList<Entry>();

	private AssembledVersions() {
	}

	/**
	 * @return the only instance
	 */
	public static AssembledVersions getInstance() {
		return INSTANCE;
	}

	/**
	 * Finds a version.
	 *
	 * @param version the version
	 * @return what it contains, not to be changed, or {@code null} if it isn't kept
	 */
	public synchronized Project get(Version version) {
		final Entry found = remove(version);
		if (found == null) {
			return null;
		}
		entries.addFirst(found);
		return found.project.get();
	}

	/**
	 * Keeps a version, and gives up the one that wasn't used for the longest time if there are too many.
	 *
	 * @param version the version
	 * @param project what it contains; from now on it must not be changed
	 */
	public synchronized void put(Version version, Project project) {
		remove(version);
		entries.addFirst(new Entry(version, project));
		final int limit = ServerConfiguration.getMaxAssembledVersions();
		while (entries.size() > limit) {
			entries.removeLast();
		}
	}

	/**
	 * @return how many versions are kept
	 */
	public synchronized int size() {
		return entries.size();
	}

	/** Gives up all versions. */
	public synchronized void clear() {
		entries.clear();
	}

	/* also drops what the garbage collector took */
	private Entry remove(Version version) {
		Entry result = null;
		final Iterator<Entry> iterator = entries.iterator();
		while (iterator.hasNext()) {
			final Entry entry = iterator.next();
			final Version kept = entry.version.get();
			if (kept == null || entry.project.get() == null) {
				iterator.remove();
			} else if (kept == version) {
				iterator.remove();
				result = entry;
			}
		}
		return result;
	}

	private static final class Entry {
		private final WeakReference<Version> version;
		private final SoftReference<Project> project;

		Entry(Version version, Project project) {
			this.version = new WeakReference<Version>(version);
			this.project = new SoftReference<Project>(project);
		}
	}
}
