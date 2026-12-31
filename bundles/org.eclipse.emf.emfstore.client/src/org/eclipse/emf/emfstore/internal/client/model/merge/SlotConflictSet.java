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
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ChangeConflictSet;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ConflictBucket;
import org.eclipse.emf.emfstore.internal.server.merge.OperationSlots;
import org.eclipse.emf.emfstore.internal.server.merge.Slot;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMergeRounds.Question;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;

/**
 * Presents conflicts between slots as conflicts between operations, which applications and the merge dialog know: each
 * has the operations of both sides that change its slots, and links the elements it decides together.
 */
final class SlotConflictSet {

	private final Map<ConflictBucket, Question> conflicts = new LinkedHashMap<ConflictBucket, Question>();
	private final Set<String> localIdentifiers = new HashSet<String>();
	private final ChangeConflictSet conflictSet;

	/**
	 * @param questions the open conflicts
	 * @param slots finds the slots an operation changes
	 * @param localChanges the local changes
	 * @param incomingChanges the incoming changes
	 * @param idToEObjectMapping finds the elements of both sides
	 */
	SlotConflictSet(List<Question> questions, OperationSlots slots, AbstractChangePackage localChanges,
		List<AbstractChangePackage> incomingChanges, ModelElementIdToEObjectMapping idToEObjectMapping) {
		final List<AbstractChangePackage> localChangePackages = Collections.singletonList(localChanges);
		final Map<AbstractOperation, Set<Slot>> mine = slots(slots, localChangePackages);
		final Map<AbstractOperation, Set<Slot>> theirs = slots(slots, incomingChanges);
		final Map<Slot, Set<AbstractOperation>> myChanges = bySlot(mine);
		final Map<Slot, Set<AbstractOperation>> theirChanges = bySlot(theirs);
		final Set<AbstractOperation> notInvolved = new LinkedHashSet<AbstractOperation>(mine.keySet());
		for (final AbstractOperation operation : mine.keySet()) {
			localIdentifiers.add(operation.getIdentifier());
		}
		for (final Question question : questions) {
			final SlotConflict conflict = question.affected();
			final Set<AbstractOperation> myOperations = operations(mine, myChanges, conflict.mine(),
				conflict.elements());
			final Set<AbstractOperation> theirOperations = operations(theirs, theirChanges, conflict.theirs(),
				conflict.elements());
			final ConflictBucket bucket = new ConflictBucket(myOperations, theirOperations);
			bucket.setLinkedElements(ids(conflict.elements()));
			selectMainOperations(bucket, question.conflict(), mine, theirs);
			notInvolved.removeAll(myOperations);
			conflicts.put(bucket, question);
		}
		conflictSet = new ChangeConflictSet(new LinkedHashSet<ConflictBucket>(conflicts.keySet()), notInvolved,
			idToEObjectMapping, localChangePackages, incomingChanges);
	}

	/** @return the conflicts, for a callback to resolve */
	ChangeConflictSet toConflictSet() {
		return conflictSet;
	}

	/** @return what each conflict is about */
	Map<ConflictBucket, Question> getConflicts() {
		return conflicts;
	}

	/** @return the identifiers of the local operations */
	Set<String> getLocalIdentifiers() {
		return localIdentifiers;
	}

	private static Map<AbstractOperation, Set<Slot>> slots(OperationSlots slots,
		List<AbstractChangePackage> changePackages) {
		final Map<AbstractOperation, Set<Slot>> result = new LinkedHashMap<AbstractOperation, Set<Slot>>();
		for (final AbstractChangePackage changePackage : changePackages) {
			final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
			try {
				for (final AbstractOperation operation : operations.iterable()) {
					result.put(operation, slots.of(operation));
				}
			} finally {
				operations.close();
			}
		}
		return result;
	}

	private static Map<Slot, Set<AbstractOperation>> bySlot(Map<AbstractOperation, Set<Slot>> slots) {
		final Map<Slot, Set<AbstractOperation>> result = new HashMap<Slot, Set<AbstractOperation>>();
		for (final Map.Entry<AbstractOperation, Set<Slot>> entry : slots.entrySet()) {
			for (final Slot slot : entry.getValue()) {
				Set<AbstractOperation> operations = result.get(slot);
				if (operations == null) {
					operations = new LinkedHashSet<AbstractOperation>();
					result.put(slot, operations);
				}
				operations.add(entry.getKey());
			}
		}
		return result;
	}

	/**
	 * The operations that change any of the slots. A side of a conflict always has operations: accepting none of them
	 * means giving it up. So where none changes a slot directly (the order of a list can follow from other changes),
	 * these are the operations that involve the elements, or else all.
	 */
	private static Set<AbstractOperation> operations(Map<AbstractOperation, Set<Slot>> all,
		Map<Slot, Set<AbstractOperation>> bySlot, Set<Slot> slots, Set<String> elements) {
		final Set<AbstractOperation> changing = new LinkedHashSet<AbstractOperation>();
		for (final Slot slot : slots) {
			if (bySlot.containsKey(slot)) {
				changing.addAll(bySlot.get(slot));
			}
		}
		if (changing.size() == 1) {
			return changing;
		}
		// in the order they were made
		final Set<AbstractOperation> result = new LinkedHashSet<AbstractOperation>();
		if (!changing.isEmpty()) {
			for (final AbstractOperation operation : all.keySet()) {
				if (changing.contains(operation)) {
					result.add(operation);
				}
			}
		}
		if (result.isEmpty()) {
			for (final AbstractOperation operation : all.keySet()) {
				for (final ModelElementId id : operation.getAllInvolvedModelElements()) {
					if (elements.contains(id.getId())) {
						result.add(operation);
						break;
					}
				}
			}
		}
		return result.isEmpty() ? new LinkedHashSet<AbstractOperation>(all.keySet()) : result;
	}

	private static Set<ModelElementId> ids(Collection<String> elements) {
		final Set<ModelElementId> ids = new LinkedHashSet<ModelElementId>();
		for (final String element : elements) {
			final ModelElementId id = ModelFactory.eINSTANCE.createModelElementId();
			id.setId(element);
			ids.add(id);
		}
		return ids;
	}

	/**
	 * Selects the two operations the merge dialog describes the conflict with: the last ones that change the same slot,
	 * or else a deletion and the last change it conflicts with.
	 */
	private static void selectMainOperations(ConflictBucket bucket, SlotConflict conflict,
		Map<AbstractOperation, Set<Slot>> mine, Map<AbstractOperation, Set<Slot>> theirs) {
		final List<AbstractOperation> myOperations = lastFirst(bucket.getMyOperations());
		final List<AbstractOperation> theirOperations = lastFirst(bucket.getTheirOperations());
		final Set<Slot> shared = new HashSet<Slot>(conflict.mine());
		shared.retainAll(conflict.theirs());
		for (final Slot slot : shared) {
			final AbstractOperation my = changing(myOperations, mine, slot);
			final AbstractOperation their = changing(theirOperations, theirs, slot);
			if (my != null && their != null) {
				bucket.setMyOperation(my);
				bucket.setTheirOperation(their);
				return;
			}
		}
		bucket.setMyOperation(deletionOrFirst(myOperations));
		bucket.setTheirOperation(deletionOrFirst(theirOperations));
	}

	private static List<AbstractOperation> lastFirst(Set<AbstractOperation> operations) {
		final List<AbstractOperation> result = new ArrayList<AbstractOperation>(operations);
		Collections.reverse(result);
		return result;
	}

	private static AbstractOperation changing(List<AbstractOperation> operations,
		Map<AbstractOperation, Set<Slot>> slots, Slot slot) {
		for (final AbstractOperation operation : operations) {
			if (slots.get(operation).contains(slot)) {
				return operation;
			}
		}
		return null;
	}

	private static AbstractOperation deletionOrFirst(List<AbstractOperation> operations) {
		for (final AbstractOperation operation : operations) {
			if (operation instanceof CreateDeleteOperation && ((CreateDeleteOperation) operation).isDelete()) {
				return operation;
			}
		}
		return operations.get(0);
	}
}
