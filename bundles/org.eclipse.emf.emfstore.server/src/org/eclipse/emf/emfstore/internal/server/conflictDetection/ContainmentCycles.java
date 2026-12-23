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
package org.eclipse.emf.emfstore.internal.server.conflictDetection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.ContainmentType;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapValue;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceSetOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.ReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.SingleReferenceOperation;

/**
 * Finds local operations that, together with incoming ones, would put an element inside one of its own
 * descendants. Each side alone is free of cycles, so such operations change the containment of different
 * elements and reserve nothing in common: without this check they are not reported as a conflict, and
 * applying the local operations after the incoming ones fails on every update.
 * <p>
 * It replays only the containment changes, over a map of parents: the local operations backwards to reach
 * the common base, then the incoming ones, then the local ones again. A local operation that would close a
 * cycle conflicts with the incoming operations that last moved an element on the path it would close.
 */
public final class ContainmentCycles {

	/** A local operation that would close a cycle, and the incoming operations it conflicts with. */
	public static final class Cycle {
		private final AbstractOperation myOperation;
		private final Set<AbstractOperation> theirOperations;

		Cycle(AbstractOperation myOperation, Set<AbstractOperation> theirOperations) {
			this.myOperation = myOperation;
			this.theirOperations = theirOperations;
		}

		/** @return the local operation that would close the cycle */
		public AbstractOperation getMyOperation() {
			return myOperation;
		}

		/** @return the incoming operations that moved an element on the path it would close */
		public Set<AbstractOperation> getTheirOperations() {
			return theirOperations;
		}
	}

	/** One containment change: a child added to or removed from a parent. */
	private static final class Change {
		final String child;
		final String parent;
		final boolean add;

		Change(String child, String parent, boolean add) {
			this.child = child;
			this.parent = parent;
			this.add = add;
		}
	}

	private final ModelElementIdToEObjectMapping mapping;
	// the parents changed by the replay; a null value means the element has no parent element
	private final Map<String, String> parents = new HashMap<String, String>();
	// the incoming operation that last set each element's parent
	private final Map<String, AbstractOperation> theirMovers = new HashMap<String, AbstractOperation>();

	private ContainmentCycles(ModelElementIdToEObjectMapping mapping) {
		this.mapping = mapping;
	}

	/**
	 * Finds the cycles.
	 *
	 * @param myOperations the local operations, in the order they were made
	 * @param theirOperations the incoming operations, in the order they were made
	 * @param mapping finds the elements of the local project and of both sides' operations
	 * @return the local operations that would close a cycle, with the incoming operations involved
	 */
	public static List<Cycle> find(List<AbstractOperation> myOperations, List<AbstractOperation> theirOperations,
		ModelElementIdToEObjectMapping mapping) {
		return find(myOperations, theirOperations, myOperations, mapping);
	}

	/**
	 * Finds the cycles that operations applied after the incoming ones would close, as an update applies a
	 * merge result: it takes back the local operations, applies the incoming ones, then the merge result.
	 *
	 * @param localOperations the local operations the project holds now, in the order they were made
	 * @param theirOperations the incoming operations, in the order they were made
	 * @param applied the operations applied after the incoming ones
	 * @param mapping finds the elements of the local project and of the operations
	 * @return the operations in {@code applied} that would close a cycle, with the incoming operations involved
	 */
	public static List<Cycle> find(List<AbstractOperation> localOperations,
		List<AbstractOperation> theirOperations, List<AbstractOperation> applied,
		ModelElementIdToEObjectMapping mapping) {
		final ContainmentCycles cycles = new ContainmentCycles(mapping);
		final Map<AbstractOperation, List<Change>> localChanges = changesOf(localOperations);
		final Map<AbstractOperation, List<Change>> theirChanges = changesOf(theirOperations);
		final Map<AbstractOperation, List<Change>> myChanges = changesOf(applied);
		if (myChanges.isEmpty() || theirChanges.isEmpty()) {
			return new ArrayList<Cycle>();
		}
		// back to the common base
		final List<AbstractOperation> local = new ArrayList<AbstractOperation>(localChanges.keySet());
		for (int i = local.size() - 1; i >= 0; i--) {
			final List<Change> changes = localChanges.get(local.get(i));
			for (int j = changes.size() - 1; j >= 0; j--) {
				cycles.undo(changes.get(j));
			}
		}
		for (final Map.Entry<AbstractOperation, List<Change>> entry : theirChanges.entrySet()) {
			for (final Change change : entry.getValue()) {
				cycles.apply(change);
				cycles.theirMovers.put(change.child, entry.getKey());
			}
		}
		final List<Cycle> found = new ArrayList<Cycle>();
		for (final Map.Entry<AbstractOperation, List<Change>> entry : myChanges.entrySet()) {
			Set<AbstractOperation> involved = null;
			for (final Change change : entry.getValue()) {
				final Set<AbstractOperation> closing = change.add ? cycles.closedBy(change) : null;
				if (closing == null) {
					cycles.apply(change);
					// the element's place is now this side's doing
					cycles.theirMovers.remove(change.child);
				} else {
					// leave it out of the replay: whichever side wins, the cycle is not made
					if (involved == null) {
						involved = new LinkedHashSet<AbstractOperation>();
					}
					involved.addAll(closing);
				}
			}
			if (involved != null && !involved.isEmpty()) {
				found.add(new Cycle(entry.getKey(), involved));
			}
		}
		return found;
	}

	/** The operations, each with its containment changes, leaving out those that change none. */
	private static Map<AbstractOperation, List<Change>> changesOf(List<AbstractOperation> operations) {
		final Map<AbstractOperation, List<Change>> result = new LinkedHashMap<AbstractOperation, List<Change>>();
		for (final AbstractOperation operation : operations) {
			final List<Change> changes = new ArrayList<Change>();
			collect(operation, changes);
			if (!changes.isEmpty()) {
				result.put(operation, changes);
			}
		}
		return result;
	}

	private static void collect(AbstractOperation operation, List<Change> changes) {
		if (operation instanceof CompositeOperation) {
			for (final AbstractOperation sub : ((CompositeOperation) operation).getSubOperations()) {
				collect(sub, changes);
			}
		} else if (operation instanceof CreateDeleteOperation) {
			for (final AbstractOperation sub : ((CreateDeleteOperation) operation).getSubOperations()) {
				collect(sub, changes);
			}
		} else if (operation instanceof ReferenceOperation) {
			collectReference((ReferenceOperation) operation, changes);
		}
	}

	private static void collectReference(ReferenceOperation operation, List<Change> changes) {
		final String element = id(operation.getModelElementId());
		if (operation instanceof FeatureMapOperation) {
			for (final FeatureMapValue value : ((FeatureMapOperation) operation).getOldValues()) {
				if (value.isContainment()) {
					addChange(changes, value.getElementId(), element, false);
				}
			}
			for (final FeatureMapValue value : ((FeatureMapOperation) operation).getNewValues()) {
				if (value.isContainment()) {
					addChange(changes, value.getElementId(), element, true);
				}
			}
		} else if (operation.getContainmentType() == ContainmentType.CONTAINMENT) {
			if (operation instanceof SingleReferenceOperation) {
				final SingleReferenceOperation single = (SingleReferenceOperation) operation;
				addChange(changes, id(single.getOldValue()), element, false);
				addChange(changes, id(single.getNewValue()), element, true);
			} else if (operation instanceof MultiReferenceSetOperation) {
				final MultiReferenceSetOperation set = (MultiReferenceSetOperation) operation;
				addChange(changes, id(set.getOldValue()), element, false);
				addChange(changes, id(set.getNewValue()), element, true);
			} else if (operation instanceof MultiReferenceOperation) {
				final MultiReferenceOperation multi = (MultiReferenceOperation) operation;
				for (final ModelElementId child : multi.getReferencedModelElements()) {
					addChange(changes, id(child), element, multi.isAdd());
				}
			}
		} else if (operation.getContainmentType() == ContainmentType.CONTAINER
			&& operation instanceof SingleReferenceOperation) {
			final SingleReferenceOperation single = (SingleReferenceOperation) operation;
			addChange(changes, element, id(single.getOldValue()), false);
			addChange(changes, element, id(single.getNewValue()), true);
		}
	}

	private static void addChange(List<Change> changes, String child, String parent, boolean add) {
		if (child != null && parent != null) {
			changes.add(new Change(child, parent, add));
		}
	}

	private static String id(ModelElementId id) {
		return id == null ? null : id.getId();
	}

	private void apply(Change change) {
		if (change.add) {
			parents.put(change.child, change.parent);
		} else if (change.parent.equals(parentOf(change.child))) {
			parents.put(change.child, null);
		}
	}

	private void undo(Change change) {
		if (change.add) {
			if (change.parent.equals(parentOf(change.child))) {
				parents.put(change.child, null);
			}
		} else {
			parents.put(change.child, change.parent);
		}
	}

	/**
	 * Whether adding the child under the parent would put the child inside itself, and if so the incoming
	 * operations that moved an element on the path from the parent up to the child; {@code null} if it would
	 * not.
	 */
	private Set<AbstractOperation> closedBy(Change change) {
		final Set<AbstractOperation> movers = new LinkedHashSet<AbstractOperation>();
		final Set<String> visited = new HashSet<String>();
		for (String element = change.parent; element != null && visited.add(element); element = parentOf(element)) {
			if (element.equals(change.child)) {
				return movers;
			}
			final AbstractOperation mover = theirMovers.get(element);
			if (mover != null) {
				movers.add(mover);
			}
		}
		return null;
	}

	private String parentOf(String element) {
		if (parents.containsKey(element)) {
			return parents.get(element);
		}
		final EObject eObject = mapping.get(idOf(element));
		if (eObject == null || eObject.eContainer() == null) {
			return null;
		}
		final EObject container = eObject.eContainer();
		// the parent of an element in the local project or in a copy held by an operation
		for (EObject ancestor = container; ancestor != null; ancestor = ancestor.eContainer()) {
			if (ancestor instanceof IdEObjectCollection) {
				if (ancestor == container) {
					return null;
				}
				final ModelElementId containerId = ((IdEObjectCollection) ancestor).getModelElementId(container);
				return containerId == null ? null : containerId.getId();
			}
			if (ancestor instanceof CreateDeleteOperation) {
				final ModelElementId containerId = ((CreateDeleteOperation) ancestor).getEObjectToIdMap().get(container);
				return containerId == null ? null : containerId.getId();
			}
		}
		return null;
	}

	private static ModelElementId idOf(String id) {
		final ModelElementId result = ModelFactory.eINSTANCE.createModelElementId();
		result.setId(id);
		return result;
	}
}
