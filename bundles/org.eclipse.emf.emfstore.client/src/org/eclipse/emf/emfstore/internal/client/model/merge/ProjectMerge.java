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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ChangeConflictSet;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ConflictBucket;
import org.eclipse.emf.emfstore.internal.server.merge.OperationSlots;
import org.eclipse.emf.emfstore.internal.server.merge.ProjectWriter;
import org.eclipse.emf.emfstore.internal.server.merge.Slot;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict.Side;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeatures;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMergeRounds;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMergeRounds.Question;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;

/**
 * Merges local and incoming changes property by property, with {@link SlotMerge}. The merge is worked out on a copy, so
 * that its conflicts can be resolved before the project changes. The update then reverts the local changes, applies the
 * incoming ones, and lets the merge change the result into the merged version.
 */
public final class ProjectMerge {

	/** With fewer elements for each operation, a partial copy saves little, and finding the elements takes time too. */
	private static final int MIN_ELEMENTS_PER_OPERATION = 10;
	private static final int MAX_PARTIAL_COPIES = 5;

	private final SlotMerge.OrderMode orderMode;
	private final AbstractChangePackage localChanges;
	private final List<AbstractChangePackage> incomingChanges;
	private final SlotFeatures features = new SlotFeatures();
	private final Map<String, EClass> classes = new HashMap<String, EClass>();
	private final OperationSlots slots = new OperationSlots(features, classes);
	private final Map<String, AbstractOperation> addedOperations = new LinkedHashMap<String, AbstractOperation>();
	private ProjectVersions versions;
	private PartialCopy partialRemote;
	private Project remote;
	private FullMergeCheck check;
	private List<Set<Slot>> myGroups;
	private SlotMergeRounds rounds;
	private SlotConflictSet open;

	/**
	 * @param orderMode what to do when both sides changed the order of the same list
	 * @param localChanges the local changes
	 * @param incomingChanges the incoming changes
	 */
	public ProjectMerge(SlotMerge.OrderMode orderMode, AbstractChangePackage localChanges,
		List<AbstractChangePackage> incomingChanges) {
		this.orderMode = orderMode;
		this.localChanges = localChanges;
		this.incomingChanges = incomingChanges;
	}

	/**
	 * Works out the three versions to merge. The project itself does not change.
	 *
	 * @param project the project with the local changes
	 */
	public void read(Project project) {
		check = FullMergeCheck.isEnabled() ? new FullMergeCheck(project) : null;
		if (!readPartially(project)) {
			readCompletely(project);
		} else if (check != null) {
			final ProjectVersions versionsRead = versions;
			final PartialCopy copyRead = partialRemote;
			readCompletely(project);
			versions = versionsRead;
			partialRemote = copyRead;
			check.readTheirs(remote, versions);
			remote = null;
		}
		myGroups = groups(slots, Collections.singletonList(localChanges));
		rounds = new SlotMergeRounds(versions.base(), versions.mine(), versions.theirs(), myGroups,
			groups(slots, incomingChanges), orderMode);
	}

	/** Replays the changes on a copy of the whole project. */
	private void readCompletely(Project project) {
		versions = new ProjectVersions(project, features, classes);
		partialRemote = null;
		remote = ModelUtil.clone(project);
		ChangeWatch watch = new ChangeWatch(remote);
		ProjectStates.undo(remote, localChanges);
		versions.readBase(remote, watch.stop());
		if (check != null) {
			check.readBase(remote);
		}
		watch = new ChangeWatch(remote);
		for (final AbstractChangePackage changePackage : incomingChanges) {
			changePackage.apply(remote);
		}
		versions.readTheirs(remote, watch.stop());
		if (check != null) {
			check.readTheirs(remote, versions);
		}
	}

	/**
	 * Replays the changes on a copy of the elements they involve.
	 *
	 * @return whether that was possible
	 */
	private boolean readPartially(Project project) {
		int operations = localChanges.size();
		for (final AbstractChangePackage changePackage : incomingChanges) {
			operations += changePackage.size();
		}
		final int size = project.getIdToEObjectMapping().size();
		// a check uses the partial copy for projects of any size
		if (check == null && operations > size / MIN_ELEMENTS_PER_OPERATION) {
			return false;
		}
		final List<AbstractChangePackage> changes = new ArrayList<AbstractChangePackage>(incomingChanges);
		changes.add(localChanges);
		final Set<String> involved = PartialCopy.involved(changes);
		try {
			for (int attempt = 0; attempt < MAX_PARTIAL_COPIES; attempt++) {
				if (check == null && involved.size() > size / 2) {
					return false;
				}
				final PartialCopy partial = PartialCopy.of(project, involved);
				if (partial == null) {
					return false;
				}
				final Set<String> missed = replay(project, partial);
				if (missed.isEmpty()) {
					partialRemote = partial;
					return true;
				}
				involved.addAll(missed);
			}
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			if (check != null) {
				throw e;
			}
			// for example a model with code that needs more than the changed elements; the complete copy has everything
			ModelUtil.logWarning("The changes could not be replayed on a part of the project; using all of it", e); //$NON-NLS-1$
		}
		return false;
	}

	/** @return the elements that the changes reached, but that were not copied completely */
	private Set<String> replay(Project project, PartialCopy partial) {
		versions = new ProjectVersions(project, features, classes);
		final Project copy = partial.getProject();
		ChangeWatch watch = new ChangeWatch(copy);
		ProjectStates.undo(copy, localChanges);
		Set<String> changed = watch.stop();
		final Set<String> missed = partial.getMissed(changed);
		if (!missed.isEmpty()) {
			return missed;
		}
		versions.readBase(copy, changed);
		watch = new ChangeWatch(copy);
		for (final AbstractChangePackage changePackage : incomingChanges) {
			changePackage.apply(copy);
		}
		changed = watch.stop();
		missed.addAll(partial.getMissed(changed));
		if (missed.isEmpty()) {
			versions.readTheirs(copy, changed);
		}
		return missed;
	}

	/**
	 * Finds an element as it is on the server, without the local changes.
	 *
	 * @param id its id
	 * @param complete makes a copy of the whole project in its remote state
	 * @return the element. Others that it refers to have an id, but may have no values. It is {@code null} if the server
	 *         does not have the element.
	 */
	public EObject getRemoteElement(String id, Supplier<Project> complete) {
		final Project project = partialRemote != null && partialRemote.isComplete(id) ? partialRemote.getProject()
			: complete.get();
		return project.getIdToEObjectMapping().get(id);
	}

	/** @return the project in its remote state if reading it took a complete copy, or {@code null} */
	public Project getRemote() {
		return remote;
	}

	/**
	 * @return a feature with a value in an element that either side changed that this merge does not support: a
	 *         feature map entry that cannot be merged on its own, or a reference that may have duplicates;
	 *         {@code null} if there is none
	 */
	public String getUnsupported() {
		return versions.unsupported();
	}

	/**
	 * Merges the three versions with the choices made so far.
	 *
	 * @param idToEObjectMapping finds the elements of both sides
	 * @return the conflicts to resolve before merging again, or {@code null} if the merge is complete. A choice can
	 *         lead to a further conflict, for example when two elements then share a place for one.
	 */
	public ChangeConflictSet merge(ModelElementIdToEObjectMapping idToEObjectMapping) {
		final List<Question> questions = rounds.merge();
		if (check != null) {
			check.merge(localChanges, incomingChanges, orderMode, questions);
		}
		if (questions.isEmpty()) {
			includeAllIfMoved();
			if (check != null) {
				check.checkResult(rounds.getResult().state());
			}
			return null;
		}
		open = new SlotConflictSet(questions, slots, localChanges, incomingChanges, idToEObjectMapping);
		return open.toConflictSet();
	}

	/** An element that the merge puts at the top level can leave a container that neither side changed. */
	private void includeAllIfMoved() {
		if (!versions.isAll() && !rounds.getResult().movedToRoot().isEmpty()) {
			versions.includeAll();
			rounds.replace(versions.base(), versions.mine(), versions.theirs());
		}
	}

	/**
	 * Takes over how the conflicts returned last were resolved. My side wins a conflict if any local operation was
	 * accepted, and theirs if none was. An accepted operation that is not among the local ones, such as an edited text
	 * from the merge dialog, is applied on top.
	 *
	 * @return whether all are resolved
	 */
	public boolean takeChoices() {
		for (final Map.Entry<ConflictBucket, Question> entry : open.getConflicts().entrySet()) {
			if (!entry.getKey().isResolved()) {
				return false;
			}
			final Set<AbstractOperation> accepted = entry.getKey().getAcceptedLocalOperations();
			final Side side = accepted.isEmpty() ? Side.THEIRS : Side.MINE;
			rounds.choose(entry.getValue(), side);
			if (check != null) {
				check.choose(entry.getValue(), side);
			}
			for (final AbstractOperation operation : accepted) {
				if (!open.getLocalIdentifiers().contains(operation.getIdentifier())) {
					addedOperations.put(operation.getIdentifier(), operation);
				}
			}
		}
		return true;
	}

	/**
	 * Takes the version with the incoming changes from the project itself. It normally is the one worked out before; if
	 * something else changed the elements to merge meanwhile, the versions are merged again with the choices made.
	 *
	 * @param project the project with the incoming changes and without the local ones
	 * @return how the project differs from what the merge expected, or {@code null}
	 */
	public String readTheirs(Project project) {
		final String difference = versions.replaceTheirs(project);
		if (difference != null) {
			// the versions to check against are out of date
			check = null;
			rounds.replace(versions.base(), versions.mine(), versions.theirs());
			includeAllIfMoved();
		}
		return difference;
	}

	static List<Set<Slot>> groups(OperationSlots slots, List<AbstractChangePackage> changePackages) {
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

	/**
	 * Changes the project, which has the incoming changes, into the merged version.
	 *
	 * @param project the project
	 */
	public void write(Project project) {
		new ProjectWriter(project, features, classes, versions.theirs(), rounds.getResult().state()).write();
	}

	/**
	 * Applies the operations that resolving the conflicts added.
	 *
	 * @param project the project, in the merged version
	 */
	public void applyAddedOperations(Project project) {
		for (final AbstractOperation operation : addedOperations.values()) {
			operation.apply(project);
		}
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
			for (final SlotConflict conflict : rounds.getResult().conflicts()) {
				lost |= conflict.winner() == Side.THEIRS && !Collections.disjoint(conflict.mine(), group);
			}
			if (!lost) {
				kept.add(group);
			}
		}
		return kept.isEmpty() ? recorded : slots.regroup(recorded, kept);
	}

	/**
	 * Compares the merged elements in the project with the merged version, unless resolving the conflicts added operations.
	 *
	 * @param project the project
	 * @return the first difference, or {@code null}
	 */
	public String verify(Project project) {
		if (!addedOperations.isEmpty()) {
			return null;
		}
		return check != null ? check.verify(project)
			: versions.read(project).differenceTo(rounds.getResult().state());
	}
}
