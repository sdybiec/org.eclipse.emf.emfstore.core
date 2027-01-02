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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.core.helper.ResourceHelper;
import org.eclipse.emf.emfstore.internal.server.core.subinterfaces.ProjectSubInterfaceImpl;
import org.eclipse.emf.emfstore.internal.server.exceptions.FatalESException;
import org.eclipse.emf.emfstore.internal.server.exceptions.StorageException;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;
import org.eclipse.emf.emfstore.internal.server.model.versioning.BranchInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Version;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.FileBasedChangePackageImpl;
import org.eclipse.emf.emfstore.server.ESServerURIUtil;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * Deletes the content of old versions. The versions themselves stay in the history with their time, user and message,
 * because a version's number is its position in the list. From the first complete version on, everything works as
 * before. An older version can only be checked out if it has a tag, or if a branch still builds on it.
 */
final class HistoryTrimmer {

	static final long DEFAULT_DAYS = 90;

	private static final int NOT_FOUND = 404;
	private static final int NOT_IMPLEMENTED = 501;

	private final ServerSpace serverSpace;
	private final ClientPositions positions;

	/** What to keep. */
	record Limits(Long days, Long versions, boolean force) {
	}

	/** What a trim does to one project. */
	private static final class Plan {
		private int target;
		private final List<Object> heldBackBy = new ArrayList<Object>();
		private final List<Version> newStates = new ArrayList<Version>();
		private final List<File> files = new ArrayList<File>();
		private long bytes;
	}

	HistoryTrimmer(ServerSpace serverSpace, ClientPositions positions) {
		this.serverSpace = serverSpace;
		this.positions = positions;
	}

	/**
	 * Trims projects, or tells what trimming would do.
	 *
	 * @param projectId the project, or <code>null</code> for all
	 * @param limits what to keep
	 * @param run whether to delete anything
	 * @return what was or would be deleted, for each project
	 * @throws AdminException if there is no such project
	 * @throws ESException if a project can't be trimmed
	 * @throws IOException if the files can't be read
	 */
	List<Object> trim(String projectId, final Limits limits, final boolean run)
		throws AdminException, ESException, IOException {
		final Resource resource = serverSpace.eResource();
		if (!resource.getResourceSet().getURIConverter().normalize(resource.getURI()).isFile()) {
			throw new AdminException(NOT_IMPLEMENTED,
				"This server doesn't keep its data in files, so its history can't be trimmed."); //$NON-NLS-1$
		}
		final List<String> ids = new ArrayList<String>();
		alone(() -> {
			for (final ProjectHistory project : serverSpace.getProjects()) {
				if (projectId == null || projectId.equals(project.getProjectId().getId())) {
					ids.add(project.getProjectId().getId());
				}
			}
			return null;
		});
		if (projectId != null && ids.isEmpty()) {
			throw new AdminException(NOT_FOUND, "There is no project with the id " + projectId + '.'); //$NON-NLS-1$
		}
		final List<Object> result = new ArrayList<Object>();
		for (final String id : ids) {
			// one by one, so that clients wait as short as possible
			final Object row = alone(() -> {
				for (final ProjectHistory project : serverSpace.getProjects()) {
					if (id.equals(project.getProjectId().getId())) {
						return trim(project, limits, run);
					}
				}
				// deleted meanwhile
				return null;
			});
			if (row != null) {
				result.add(row);
			}
		}
		return result;
	}

	private static <T> T alone(Callable<T> work) throws ESException, IOException {
		// BEGIN SUPRESS CATCH EXCEPTION
		try {
			return ServerLocks.runAlone(work);
		} catch (final ESException | IOException | RuntimeException ex) {
			throw ex;
		} catch (final Exception ex) {
			throw new IOException(ex);
		}
		// END SUPRESS CATCH EXCEPTION
	}

	private Map<String, Object> trim(ProjectHistory project, Limits limits, boolean run)
		throws ESException, IOException {
		final Plan plan = plan(project, limits);
		if (run) {
			execute(project, plan, limits.force());
		}
		final String id = project.getProjectId().getId();
		return Json.object("name", project.getProjectName(), "id", id, //$NON-NLS-1$ //$NON-NLS-2$
			"latest", project.getVersions().size() - 1, "completeFrom", plan.target, //$NON-NLS-1$ //$NON-NLS-2$
			"bytes", plan.bytes, "heldBackBy", plan.heldBackBy, "clientsKnownSince", positions.getSince(id)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	// ---- what to delete

	private Plan plan(ProjectHistory project, Limits limits) throws IOException {
		final Plan plan = new Plan();
		final int wanted = getTarget(project, limits);
		plan.target = wanted;
		if (!limits.force()) {
			holdBack(project, plan, wanted);
		}
		// what is deleted can't come back; files that a crash left behind are deleted now
		plan.target = Math.max(plan.target, project.getTrimmedTo());
		if (plan.target == 0) {
			return plan;
		}
		final Set<Version> keepStates = getNeededStates(project, plan.target);
		for (final Version version : project.getVersions().subList(0, plan.target + 1)) {
			final File state = file(ESServerURIUtil.createProjectStateURI(project.getProjectId(),
				version.getPrimarySpec()));
			if (!keepStates.contains(version)) {
				add(plan, state);
			} else if (!state.exists() && version.getPrimarySpec().getIdentifier() > project.getTrimmedTo()) {
				plan.newStates.add(version);
			}
			final File changes = file(ESServerURIUtil.createChangePackageURI(project.getProjectId(),
				version.getPrimarySpec()));
			add(plan, changes);
			add(plan, new File(changes.getPath() + FileBasedChangePackageImpl.FILE_OP_INDEX));
		}
		return plan;
	}

	private static void add(Plan plan, File file) {
		if (file.exists()) {
			plan.files.add(file);
			plan.bytes += file.length();
		}
	}

	private File file(URI uri) {
		return new File(serverSpace.eResource().getResourceSet().getURIConverter().normalize(uri).toFileString());
	}

	private static int getTarget(ProjectHistory project, Limits limits) {
		final int latest = project.getVersions().size() - 1;
		int result = latest;
		if (limits.versions() != null) {
			result = (int) Math.max(0, latest - Math.min(latest, limits.versions()));
		}
		if (limits.days() != null || limits.versions() == null) {
			final Date limit = Date.from(Instant.now()
				.minus(Duration.ofDays(limits.days() == null ? DEFAULT_DAYS : limits.days())));
			// the version that a client had which synced at that time
			while (result > 0 && !isBefore(project.getVersions().get(result), limit)) {
				result--;
			}
		}
		return result;
	}

	private static boolean isBefore(Version version, Date limit) {
		return version.getLogMessage() != null && version.getLogMessage().getDate() != null
			&& version.getLogMessage().getDate().before(limit);
	}

	private void holdBack(ProjectHistory project, Plan plan, int wanted) throws IOException {
		final Set<String> users = new HashSet<String>();
		for (final ACUser user : serverSpace.getUsers()) {
			users.add(user.getName());
		}
		for (final ClientPositions.Position position : positions.get(project.getProjectId().getId())) {
			if (position.version() < wanted && users.contains(position.user())) {
				plan.heldBackBy.add(position.user() + " got version " + position.version() + " on " //$NON-NLS-1$ //$NON-NLS-2$
					+ position.at() + " and nothing since"); //$NON-NLS-1$
				plan.target = (int) Math.min(plan.target, position.version());
			}
		}
		for (final BranchInfo branch : project.getBranches()) {
			if (!VersionSpec.BRANCH_DEFAULT_NAME.equals(branch.getName())
				&& branch.getSource().getIdentifier() < wanted) {
				plan.heldBackBy.add("branch " + branch.getName() + " starts at version " //$NON-NLS-1$ //$NON-NLS-2$
					+ branch.getSource().getIdentifier() + ", and merging it needs the changes since then"); //$NON-NLS-1$
				plan.target = Math.min(plan.target, branch.getSource().getIdentifier());
			}
		}
	}

	/* the versions that later ones are built from, and those with a tag */
	private static Set<Version> getNeededStates(ProjectHistory project, int target) {
		final Set<Version> result = new HashSet<Version>();
		result.add(project.getVersions().get(target));
		for (final Version version : project.getVersions()) {
			if (version.getPrimarySpec().getIdentifier() <= target) {
				if (!version.getTagSpecs().isEmpty()) {
					result.add(version);
				}
				continue;
			}
			final Version previous = version.getPreviousVersion() != null ? version.getPreviousVersion()
				: version.getAncestorVersion();
			if (previous != null && previous.getPrimarySpec().getIdentifier() <= target) {
				result.add(previous);
			}
		}
		final Set<Integer> heads = new TreeSet<Integer>();
		for (final BranchInfo branch : project.getBranches()) {
			heads.add(branch.getHead().getIdentifier());
		}
		for (final int head : heads) {
			if (head <= target) {
				result.add(project.getVersions().get(head));
			}
		}
		return result;
	}

	// ---- deleting it

	/* a damaged history has to be trimmable too, but only if the administrator insists */
	private static Project getState(Version version, boolean force) throws ESException {
		try {
			// a copy, because it is going to be saved
			return ModelUtil.clone(ProjectSubInterfaceImpl.getProjectFromVersion(version));
		} catch (final ESException ex) {
			if (!force) {
				throw ex;
			}
			ModelUtil.logWarning("Version " + version.getPrimarySpec().getIdentifier() //$NON-NLS-1$
				+ " can't be read and is lost", ex); //$NON-NLS-1$
			return null;
		}
	}

	/* The new states and the new limit are stored together. Only then the files go, so a crash loses nothing. */
	private void execute(ProjectHistory project, final Plan plan, boolean force) throws ESException {
		if (plan.files.isEmpty() && plan.target == project.getTrimmedTo()) {
			return;
		}
		final int before = project.getTrimmedTo();
		final ProjectId id = project.getProjectId();
		boolean done = false;
		try (AtomicFileGroup files = AtomicFileGroup.beginFor(project.eResource())) {
			final ResourceHelper helper = new ResourceHelper(serverSpace);
			for (final Version version : plan.newStates) {
				final Project state = getState(version, force);
				if (state == null) {
					continue;
				}
				helper.createResourceForProject(state, version.getPrimarySpec(), id);
				version.setProjectStateResource(state.eResource());
				helper.compressProjectState(version);
			}
			project.setTrimmedTo(plan.target);
			helper.save(project);
			files.commit();
			done = true;
		} catch (final FatalESException | IOException ex) {
			throw new StorageException(StorageException.NOSAVE, ex);
		} finally {
			if (!done) {
				project.setTrimmedTo(before);
				for (final Version version : plan.newStates) {
					version.setProjectStateResource(null);
				}
			}
		}
		final Set<Version> keepStates = getNeededStates(project, plan.target);
		for (final Version version : project.getVersions().subList(0, plan.target + 1)) {
			version.setChangeResource(null);
			if (!keepStates.contains(version)) {
				version.setProjectStateResource(null);
			}
		}
		for (final File file : plan.files) {
			try {
				final Path path = file.toPath();
				Files.deleteIfExists(path);
			} catch (final IOException ex) {
				// harmless, and the next trim tries again
				ModelUtil.logWarning("Could not delete " + file, ex); //$NON-NLS-1$
			}
		}
	}
}
