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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.BranchInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Version;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.VersionImpl;

/**
 * Checks that every version of a project can be read: starts with the first one, applies the changes of all later ones and
 * compares the result with the checksum that each commit stored, and with the stored states. It works on a copy of the
 * files, so that the server goes on meanwhile.
 */
final class IntegrityCheck {

	private static final int MAX_PROBLEMS = 20;

	private final StorageFolder folder;
	private final List<Object> problems = new ArrayList<Object>();
	private int omitted;

	/* a version, and the project before its changes; null if nobody knows it */
	private record Step(Version version, Project before) {
	}

	/**
	 * @param home a folder with projects, laid out like the server's
	 */
	IntegrityCheck(Path home) {
		folder = new StorageFolder(home);
	}

	private void report(String problem) {
		if (problems.size() < MAX_PROBLEMS) {
			problems.add(problem);
		} else {
			omitted++;
		}
	}

	/* the result as a row of a table */
	Map<String, Object> check(String id) {
		problems.clear();
		omitted = 0;
		String name = "(damaged)"; //$NON-NLS-1$
		Integer latest = null;
		int checked = 0;
		// BEGIN SUPRESS CATCH EXCEPTION
		try {
			final ProjectHistory project = folder.getProject(id);
			name = project.getProjectName();
			latest = project.getVersions().size() - 1;
			checked = check(project);
		} catch (final IOException | RuntimeException ex) {
			// END SUPRESS CATCH EXCEPTION
			ModelUtil.logException("Checking project " + id + " failed", ex); //$NON-NLS-1$ //$NON-NLS-2$
			report(String.valueOf(ex.getMessage()));
		}
		if (omitted > 0) {
			problems.add(omitted + " more"); //$NON-NLS-1$
		}
		return Json.object("name", name, "latest", latest, "checked", checked, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			"problems", new ArrayList<Object>(problems), "id", id); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private int check(ProjectHistory project) {
		final Deque<Step> next = new ArrayDeque<Step>();
		int index = 0;
		for (final Version version : project.getVersions()) {
			if (version.eIsProxy()) {
				report("version " + index + ": its file is missing or can't be read"); //$NON-NLS-1$ //$NON-NLS-2$
			} else if (version.getPreviousVersion() == null && version.getAncestorVersion() == null
				|| isUnreadable(version.getPreviousVersion()) || isUnreadable(version.getAncestorVersion())) {
				next.add(new Step(version, null));
			}
			index++;
		}
		for (final BranchInfo branch : project.getBranches()) {
			if (branch.getHead() == null || branch.getHead().getIdentifier() >= index) {
				report("branch " + branch.getName() + " ends with a version that doesn't exist"); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		int checked = 0;
		while (!next.isEmpty()) {
			final Step step = next.removeLast();
			final Project state = check(project, step);
			checked += state == null ? 0 : 1;
			final List<Version> later = new ArrayList<Version>(step.version.getBranchedVersions());
			if (step.version.getNextVersion() != null) {
				later.add(step.version.getNextVersion());
			}
			for (int i = 0; i < later.size(); i++) {
				if (!later.get(i).eIsProxy()) {
					// the last one may change it
					next.add(new Step(later.get(i),
						state == null || i == later.size() - 1 ? state : ModelUtil.clone(state)));
				}
			}
		}
		return checked;
	}

	private static boolean isUnreadable(Version version) {
		return version != null && version.eIsProxy();
	}

	/* Returns the project in this version, or null if that is not known. */
	private Project check(ProjectHistory project, Step step) {
		final Version version = step.version;
		final int number = version.getPrimarySpec().getIdentifier();
		final boolean trimmed = number <= project.getTrimmedTo() && project.getTrimmedTo() > 0;
		Project result = step.before == null || trimmed ? null : apply(version, step.before);
		final Project stored = version.getProjectState();
		if (stored == null) {
			if (Files.exists(folder.getProjectFolder(project.getProjectId().getId())
				.resolve(VersionImpl.FILE_PREFIX_PROJECTSTATE + number + VersionImpl.FILE_EXTENSION_PROJECTSTATE))) {
				report("version " + number + ": the stored state can't be read"); //$NON-NLS-1$ //$NON-NLS-2$
			} else if (number == 0 && !trimmed || isLast(version)) {
				report("version " + number + ": the stored state is missing"); //$NON-NLS-1$ //$NON-NLS-2$
			}
		} else {
			compare(version, stored, "the stored state"); //$NON-NLS-1$
			if (result == null) {
				result = ModelUtil.clone(stored);
			}
		}
		return result;
	}

	private static boolean isLast(Version version) {
		return version.getNextVersion() == null;
	}

	// BEGIN SUPRESS CATCH EXCEPTION
	private Project apply(Version version, Project before) {
		final int number = version.getPrimarySpec().getIdentifier();
		try {
			final AbstractChangePackage changes = version.getChanges();
			if (changes == null) {
				report("version " + number + ": the changes are missing or can't be read"); //$NON-NLS-1$ //$NON-NLS-2$
				return null;
			}
			changes.apply(before);
		} catch (final RuntimeException ex) {
			ModelUtil.logException("Version " + number + " can't be rebuilt", ex); //$NON-NLS-1$ //$NON-NLS-2$
			report("version " + number + ": the changes can't be applied: " + ex.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
			return null;
		}
		return compare(version, before, "the result of the changes") ? before : null; //$NON-NLS-1$
	}
	// END SUPRESS CATCH EXCEPTION

	private boolean compare(Version version, Project project, String what) {
		final long expected = version.getPrimarySpec().getProjectStateChecksum();
		// the first version of a project has none, nor has any if the server is told not to compute them
		if (expected == 0 || expected == ModelUtil.NO_CHECKSUM) {
			return true;
		}
		final int number = version.getPrimarySpec().getIdentifier();
		try {
			if (ModelUtil.computeChecksum(project, ServerConfiguration.getChecksumTimeZone()) == expected) {
				return true;
			}
			report("version " + number + ": " + what + " doesn't match the checksum"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		} catch (final SerializationException ex) {
			report("version " + number + ": " + what + " can't be saved: " + ex.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		}
		return false;
	}
}
