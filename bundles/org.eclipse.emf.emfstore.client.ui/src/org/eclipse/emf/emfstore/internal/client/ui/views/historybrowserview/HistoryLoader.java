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
package org.eclipse.emf.emfstore.internal.client.ui.views.historybrowserview;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.server.model.impl.api.ESHistoryInfoImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.HistoryInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.HistoryQuery;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.internal.server.model.versioning.util.HistoryQueryBuilder;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.ESHistoryInfo;
import org.eclipse.emf.emfstore.server.model.query.ESHistoryQuery;

/**
 * Asks the server for one page of a project's history. It doesn't need the UI thread.
 */
final class HistoryLoader {

	/** How many versions a page shows above and below the version in its center. */
	private static final int ABOVE = 10;
	private static final int BELOW = 20;

	/** How many versions the server looks through at once for changes of an element. */
	private static final int WINDOW = 100;

	private final ProjectSpace projectSpace;
	private final boolean allBranches;
	private final boolean withChanges;

	/**
	 * @param projectSpace the project
	 * @param allBranches whether to show the versions of all branches, not only of the project's own
	 * @param withChanges whether to load what changed in each version, too
	 */
	HistoryLoader(ProjectSpace projectSpace, boolean allBranches, boolean withChanges) {
		this.projectSpace = projectSpace;
		this.allBranches = allBranches;
		this.withChanges = withChanges;
	}

	/**
	 * A part of the history.
	 *
	 * @param center the version that the page was asked for, or the newest one
	 * @param infos the versions, newest first
	 */
	record Page(PrimaryVersionSpec center, List<HistoryInfo> infos) {
	}

	/**
	 * Loads a page.
	 *
	 * @param center the version around which to load, or {@code null} for the newest versions
	 * @param elementId show only versions that changed this element; {@code null} for all versions
	 * @param monitor cancels the search for changes of an element
	 * @return the page
	 * @throws ESException if the server can't be asked
	 */
	Page load(PrimaryVersionSpec center, ModelElementId elementId, IProgressMonitor monitor) throws ESException {
		final PrimaryVersionSpec from = center != null ? center : projectSpace.resolveVersionSpec(
			allBranches ? Versions.createHEAD() : Versions.createHEAD(projectSpace.getBaseVersion()), monitor);
		if (elementId != null) {
			return new Page(from, findChangesOf(elementId, from, monitor));
		}
		return new Page(from, center == null ? versions(from, 0, ABOVE + BELOW, withChanges, monitor)
			: versions(from, ABOVE, BELOW, withChanges, monitor));
	}

	/**
	 * The server looks for the element only in the versions it is asked for, so go on with older ones until the page is
	 * full.
	 */
	private List<HistoryInfo> findChangesOf(ModelElementId elementId, PrimaryVersionSpec newest,
		IProgressMonitor monitor) throws ESException {
		final List<HistoryInfo> found = new ArrayList<HistoryInfo>();
		PrimaryVersionSpec from = newest;
		while (!monitor.isCanceled()) {
			final List<HistoryInfo> searched = versions(from, 0, WINDOW, false, monitor);
			for (final HistoryInfo info : ask(HistoryQueryBuilder.modelelementQuery(from,
				Collections.singletonList(elementId), 0, WINDOW, allBranches, withChanges), monitor)) {
				// the windows overlap by one version
				if (found.isEmpty() || number(info) < number(found.get(found.size() - 1))) {
					found.add(info);
				}
			}
			final PrimaryVersionSpec oldest = searched.get(searched.size() - 1).getPrimarySpec();
			if (oldest.getIdentifier() >= from.getIdentifier() || found.size() >= ABOVE + BELOW) {
				break;
			}
			from = oldest;
		}
		return found;
	}

	private static int number(HistoryInfo info) {
		return info.getPrimarySpec().getIdentifier();
	}

	private List<HistoryInfo> versions(PrimaryVersionSpec from, int above, int below, boolean changes,
		IProgressMonitor monitor) throws ESException {
		return ask(HistoryQueryBuilder.rangeQuery(from, above, below, allBranches, true, true, changes), monitor);
	}

	private List<HistoryInfo> ask(HistoryQuery<?> query, IProgressMonitor monitor) throws ESException {
		final ESLocalProject project = projectSpace.toAPI();
		final List<HistoryInfo> result = new ArrayList<HistoryInfo>();
		for (final ESHistoryInfo info : project.getHistoryInfos((ESHistoryQuery<?>) query.toAPI(), monitor)) {
			result.add(((ESHistoryInfoImpl) info).toInternalAPI());
		}
		return result;
	}
}
