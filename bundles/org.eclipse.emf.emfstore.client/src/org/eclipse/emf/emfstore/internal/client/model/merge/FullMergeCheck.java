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

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.merge.OperationSlots;
import org.eclipse.emf.emfstore.internal.server.merge.ProjectState;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict.Side;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeatures;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMergeRounds;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMergeRounds.Question;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;

/**
 * Merges complete versions of the project and fails if a merge of only the elements it needs differs in anything. This
 * takes much longer, so it only runs in tests: see {@link #isEnabled()}.
 */
final class FullMergeCheck {

	private static final String VERIFY_PROPERTY = "emfstore.merge.verify"; //$NON-NLS-1$

	private final SlotFeatures features = new SlotFeatures();
	private final Map<String, EClass> classes = new HashMap<String, EClass>();
	private final SlotState mine;
	private SlotState base;
	private SlotState theirs;
	private SlotMergeRounds rounds;

	/**
	 * @param project the project with the local changes
	 */
	FullMergeCheck(Project project) {
		mine = read(project);
	}

	/** @return whether {@code emfstore.merge.verify} is {@code fail} */
	static boolean isEnabled() {
		return "fail".equals(System.getProperty(VERIFY_PROPERTY)); //$NON-NLS-1$
	}

	private SlotState read(Project project) {
		final ProjectState state = ProjectState.of(project, features);
		for (final Map.Entry<String, EObject> entry : state.objects().entrySet()) {
			classes.put(entry.getKey(), entry.getValue().eClass());
		}
		return state.state();
	}

	/**
	 * @param copy the project without the local changes
	 */
	void readBase(Project copy) {
		base = read(copy);
	}

	/**
	 * Compares the versions.
	 *
	 * @param copy the project with the incoming changes and without the local ones
	 * @param versions the versions to check
	 */
	void readTheirs(Project copy, ProjectVersions versions) {
		theirs = read(copy);
		final Set<String> all = new HashSet<String>(mine.elements());
		all.addAll(base.elements());
		all.addAll(theirs.elements());
		for (final String id : all) {
			if (versions.mine().exists(id) || versions.base().exists(id) || versions.theirs().exists(id)) {
				checkElement("My version", id, mine, versions.mine()); //$NON-NLS-1$
				checkElement("The base version", id, base, versions.base()); //$NON-NLS-1$
				checkElement("Their version", id, theirs, versions.theirs()); //$NON-NLS-1$
			} else if (!mine.isSame(id, base) || !base.isSame(id, theirs)) {
				throw new IllegalStateException("The merge missed that " + id + " changed"); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
	}

	private static void checkElement(String version, String id, SlotState expected, SlotState actual) {
		if (expected.exists(id) ? !expected.isSame(id, actual) : actual.exists(id)) {
			throw new IllegalStateException(version + " of " + id + " was read wrong"); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/**
	 * Merges the complete versions with the choices made so far.
	 *
	 * @param localChanges the local changes
	 * @param incomingChanges the incoming changes
	 * @param orderMode what to do when both sides changed the order of the same list
	 * @param questions the open conflicts to check
	 */
	void merge(AbstractChangePackage localChanges, List<AbstractChangePackage> incomingChanges,
		SlotMerge.OrderMode orderMode, List<Question> questions) {
		if (rounds == null) {
			final OperationSlots slots = new OperationSlots(features, classes);
			rounds = new SlotMergeRounds(base, mine, theirs,
				ProjectMerge.groups(slots, Collections.singletonList(localChanges)),
				ProjectMerge.groups(slots, incomingChanges), orderMode);
		}
		final Set<Question> expected = new HashSet<Question>(rounds.merge());
		if (!expected.equals(new HashSet<Question>(questions))) {
			throw new IllegalStateException("The conflicts are " + questions + " but not " + expected); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/**
	 * @param question an open conflict
	 * @param side the side that wins it
	 */
	void choose(Question question, Side side) {
		rounds.choose(question, side);
	}

	/**
	 * Compares the merged versions.
	 *
	 * @param result the result to check
	 */
	void checkResult(SlotState result) {
		final SlotState expected = rounds.getResult().state();
		for (final String id : result.elements()) {
			if (!result.isSame(id, expected)) {
				throw new IllegalStateException(id + " is merged into another state than by a full merge: " //$NON-NLS-1$
					+ result.differenceTo(expected));
			}
		}
	}

	/**
	 * @param project the project after the merge
	 * @return how it differs from the merged version, or {@code null}
	 */
	String verify(Project project) {
		return read(project).differenceTo(rounds.getResult().state());
	}
}
