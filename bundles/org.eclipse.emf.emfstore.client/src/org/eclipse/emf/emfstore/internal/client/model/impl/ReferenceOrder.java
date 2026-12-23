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
package org.eclipse.emf.emfstore.internal.client.model.impl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceMoveOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceSetOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.SingleReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.UnsetType;

/**
 * Follows what operations do to one list of references where they are applied: on the server and on other clients.
 * <p>
 * Undoing a delete restores references to elements that are not back in the project yet. The operations recorded
 * meanwhile have positions that count those references, and setting one side of a two-way reference puts the other at
 * the end. So the list can end up in another order there than here.
 * </p>
 */
final class ReferenceOrder {

	private final String owner;
	private final String feature;
	private final String opposite;
	private final List<String> members;
	private final Set<String> missing;

	/**
	 * Creates a list as it is before the operations.
	 *
	 * @param owner the id of the element with the list
	 * @param reference the reference
	 * @param members the ids of the referenced elements
	 * @param missing the ids of elements that are not in the project
	 */
	ReferenceOrder(String owner, EReference reference, List<String> members, Set<String> missing) {
		this.owner = owner;
		feature = reference.getName();
		opposite = reference.getEOpposite() == null ? null : reference.getEOpposite().getName();
		this.members = new ArrayList<String>(members);
		this.missing = new HashSet<String>(missing);
		this.members.removeAll(missing);
	}

	/**
	 * Moves the members into an order.
	 *
	 * @param wanted the ids in order
	 * @return for each necessary move the index the member had, and the one it gets
	 */
	List<int[]> moveInto(List<String> wanted) {
		final List<int[]> moves = new ArrayList<int[]>();
		if (!new HashSet<String>(wanted).equals(new HashSet<String>(members))) {
			// not followed exactly: moving every member gives the order from any other
			members.clear();
			members.addAll(wanted);
			Collections.reverse(members);
			for (int i = 0; i < wanted.size(); i++) {
				moves.add(move(wanted, i));
			}
			return moves;
		}
		for (int i = 0; i < wanted.size(); i++) {
			if (!wanted.get(i).equals(members.get(i))) {
				moves.add(move(wanted, i));
			}
		}
		return moves;
	}

	private int[] move(List<String> wanted, int index) {
		final int from = members.indexOf(wanted.get(index));
		members.add(index, members.remove(from));
		return new int[] { from, index };
	}

	/**
	 * Follows operations.
	 *
	 * @param operations the operations in order
	 */
	void apply(Iterable<? extends AbstractOperation> operations) {
		for (final AbstractOperation operation : operations) {
			apply(operation);
		}
	}

	private void apply(AbstractOperation operation) {
		if (operation instanceof CompositeOperation) {
			apply(((CompositeOperation) operation).getSubOperations());
		} else if (operation instanceof CreateDeleteOperation) {
			createOrDelete((CreateDeleteOperation) operation);
		} else if (missing.contains(operation.getModelElementId().getId())) {
			return;
		} else if (operation instanceof MultiReferenceOperation) {
			addOrRemove((MultiReferenceOperation) operation);
		} else if (operation instanceof MultiReferenceMoveOperation) {
			move((MultiReferenceMoveOperation) operation);
		} else if (operation instanceof MultiReferenceSetOperation) {
			set((MultiReferenceSetOperation) operation);
		} else if (operation instanceof SingleReferenceOperation) {
			set((SingleReferenceOperation) operation);
		}
	}

	private void createOrDelete(CreateDeleteOperation operation) {
		final Map<EObject, ModelElementId> ids = operation.getEObjectToIdMap().map();
		if (operation.isDelete()) {
			apply(operation.getSubOperations());
			for (final ModelElementId id : ids.values()) {
				members.remove(id.getId());
				missing.add(id.getId());
			}
			return;
		}
		for (final Map.Entry<EObject, ModelElementId> entry : ids.entrySet()) {
			missing.remove(entry.getValue().getId());
			if (entry.getValue().getId().equals(owner)) {
				members.clear();
				for (final Object member : (List<?>) entry.getKey()
					.eGet(entry.getKey().eClass().getEStructuralFeature(feature))) {
					final ModelElementId id = ids.get(member);
					if (id != null) {
						members.add(id.getId());
					}
				}
			}
		}
		apply(operation.getSubOperations());
	}

	private boolean isList(String id, String featureName) {
		return owner.equals(id) && feature.equals(featureName);
	}

	private boolean isOpposite(String featureName) {
		return opposite != null && opposite.equals(featureName);
	}

	private void addOrRemove(MultiReferenceOperation operation) {
		final String id = operation.getModelElementId().getId();
		final List<String> referenced = new ArrayList<String>();
		for (final ModelElementId element : operation.getReferencedModelElements()) {
			referenced.add(element.getId());
		}
		referenced.removeAll(missing);
		if (isList(id, operation.getFeatureName())) {
			if (operation.getUnset() == UnsetType.IS_UNSET) {
				members.clear();
			}
			if (!operation.isAdd()) {
				members.removeAll(referenced);
				return;
			}
			int index = operation.getIndex() < 0 ? members.size() : operation.getIndex();
			for (final String element : referenced) {
				members.remove(element);
				members.add(Math.min(index, members.size()), element);
				index = Math.min(index + 1, members.size());
			}
		} else if (isOpposite(operation.getFeatureName())) {
			if (operation.getUnset() == UnsetType.IS_UNSET) {
				members.remove(id);
			}
			if (referenced.contains(owner)) {
				refer(id, operation.isAdd());
			}
		}
	}

	private void move(MultiReferenceMoveOperation operation) {
		if (isList(operation.getModelElementId().getId(), operation.getFeatureName())) {
			final int from = members.indexOf(operation.getReferencedModelElementId().getId());
			final int to = operation.getNewIndex();
			if (from >= 0 && to >= 0 && to < members.size()) {
				members.add(to, members.remove(from));
			}
		}
	}

	private void set(MultiReferenceSetOperation operation) {
		final String id = operation.getModelElementId().getId();
		final String newValue = idOf(operation.getNewValue());
		if (isList(id, operation.getFeatureName())) {
			final int index = members.indexOf(idOf(operation.getOldValue()));
			if (newValue != null && index >= 0) {
				members.set(index, newValue);
			}
		} else if (isOpposite(operation.getFeatureName())) {
			if (owner.equals(idOf(operation.getOldValue()))) {
				refer(id, false);
			}
			if (owner.equals(newValue)) {
				refer(id, true);
			}
		}
	}

	private void set(SingleReferenceOperation operation) {
		if (isOpposite(operation.getFeatureName())) {
			refer(operation.getModelElementId().getId(),
				owner.equals(idOf(operation.getNewValue())) && operation.getUnset() != UnsetType.IS_UNSET);
		}
	}

	/** Setting the opposite reference adds its element at the end, unless it is there already. */
	private void refer(String id, boolean refers) {
		if (!refers) {
			members.remove(id);
		} else if (!members.contains(id) && !missing.contains(owner)) {
			members.add(id);
		}
	}

	private String idOf(ModelElementId id) {
		return id == null || missing.contains(id.getId()) ? null : id.getId();
	}
}
