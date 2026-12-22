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
package org.eclipse.emf.emfstore.internal.client.model.merge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Function;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.merge.Slot;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict.Side;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;

/**
 * Merges local and incoming changes property by property, with {@link SlotMerge}. An update shows this object the
 * project three times: with the local changes, with those reverted, and with the incoming changes applied. The merge
 * then changes the last of these into the merged version.
 */
public final class ProjectMerge {

	private final Function<SlotConflict, Side> resolver;
	private final SlotMerge.OrderMode orderMode;
	private final Callable<AbstractChangePackage> operationMerge;
	private final SlotFeatures features = new SlotFeatures();
	private final Map<String, EClass> classes = new HashMap<String, EClass>();
	private ProjectState mine;
	private ProjectState base;
	private ProjectState theirs;
	private SlotMerge.Result result;
	private List<Set<Slot>> myGroups;

	/**
	 * @param resolver decides a conflict
	 * @param orderMode what to do when both sides changed the order of the same list
	 * @param operationMerge merges by operation instead, for a model this merge does not support; returns the local
	 *            operations to apply on top of the incoming ones
	 */
	public ProjectMerge(Function<SlotConflict, Side> resolver, SlotMerge.OrderMode orderMode,
		Callable<AbstractChangePackage> operationMerge) {
		this.resolver = resolver;
		this.orderMode = orderMode;
		this.operationMerge = operationMerge;
	}

	/** @param project the project with the local changes */
	public void readMine(Project project) {
		mine = read(project);
	}

	/** @param project the project without the local changes */
	public void readBase(Project project) {
		base = read(project);
	}

	/** @param project the project with the incoming changes and without the local ones */
	public void readTheirs(Project project) {
		theirs = read(project);
	}

	private ProjectState read(Project project) {
		final ProjectState state = ProjectState.of(project, features);
		for (final Map.Entry<String, EObject> entry : state.objects().entrySet()) {
			classes.put(entry.getKey(), entry.getValue().eClass());
		}
		return state;
	}

	/**
	 * @return a feature with a value in one of the versions that this merge does not support: a feature map, or a
	 *         reference that may have duplicates; {@code null} if there is none
	 */
	public String getUnsupported() {
		for (final ProjectState state : new ProjectState[] { mine, base, theirs }) {
			if (state.unsupported() != null) {
				return state.unsupported();
			}
		}
		return null;
	}

	/**
	 * Merges by operation instead.
	 *
	 * @return the local operations to apply on top of the incoming ones
	 * @throws Exception if a conflict is not resolved
	 */
	// BEGIN SUPRESS CATCH EXCEPTION
	public AbstractChangePackage mergeOperations() throws Exception {
		// END SUPRESS CATCH EXCEPTION
		return operationMerge.call();
	}

	/**
	 * Merges the three versions.
	 *
	 * @param localChanges the local changes
	 * @param incomingChanges the incoming changes
	 */
	public void merge(AbstractChangePackage localChanges, List<AbstractChangePackage> incomingChanges) {
		final OperationSlots slots = new OperationSlots(features, classes);
		myGroups = groups(slots, Collections.singletonList(localChanges));
		result = SlotMerge.merge(base.state(), mine.state(), theirs.state(), myGroups,
			groups(slots, incomingChanges), resolver, orderMode);
	}

	private static List<Set<Slot>> groups(OperationSlots slots, List<AbstractChangePackage> changePackages) {
		final List<Set<Slot>> groups = new ArrayList<Set<Slot>>();
		for (final AbstractChangePackage changePackage : changePackages) {
			final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
			try {
				groups.addAll(slots.groups(operations.iterable()));
			} finally {
				operations.close();
			}
		}
		return groups;
	}

	/** @return the merge's result */
	public SlotMerge.Result getResult() {
		return result;
	}

	/**
	 * Changes the project, which has the incoming changes, into the merged version.
	 *
	 * @param project the project
	 */
	public void write(Project project) {
		new ProjectWriter(project, features, classes, theirs, result.state()).write();
	}

	/**
	 * Makes what is left of each local composite operation a composite operation again, so that it wins or loses as a
	 * whole in the next update too.
	 *
	 * @param recorded the operations recorded while writing the merged version
	 * @return the operations to keep instead
	 */
	public List<AbstractOperation> regroup(List<AbstractOperation> recorded) {
		final List<Set<Slot>> kept = new ArrayList<Set<Slot>>();
		for (final Set<Slot> group : myGroups) {
			boolean lost = false;
			for (final SlotConflict conflict : result.conflicts()) {
				lost |= conflict.winner() == Side.THEIRS && !Collections.disjoint(conflict.mine(), group);
			}
			if (!lost) {
				kept.add(group);
			}
		}
		return kept.isEmpty() ? recorded : new OperationSlots(features, classes).regroup(recorded, kept);
	}

	/**
	 * Compares the project with the merged version.
	 *
	 * @param project the project
	 * @return the first difference, or {@code null}
	 */
	public String verify(Project project) {
		return read(project).state().differenceTo(result.state());
	}
}
