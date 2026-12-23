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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.merge.Slot;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeature;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AttributeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapValue;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiAttributeMoveOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiAttributeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiAttributeSetOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceMoveOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceSetOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.SingleReferenceOperation;

/**
 * Finds the slots operations change, to carry composite operations through a merge: a composite's changes win or lose
 * together, and what is left of it is a composite again.
 */
final class OperationSlots {

	private final SlotFeatures features;
	private final Map<String, EClass> classes;

	/**
	 * @param features the features
	 * @param classes the class of every element, by id
	 */
	OperationSlots(SlotFeatures features, Map<String, EClass> classes) {
		this.features = features;
		this.classes = classes;
	}

	/**
	 * @param operations operations
	 * @return the slots of each composite among them that changes more than one
	 */
	List<Set<Slot>> groups(Iterable<AbstractOperation> operations) {
		final List<Set<Slot>> groups = new ArrayList<Set<Slot>>();
		for (final AbstractOperation operation : operations) {
			if (operation instanceof CompositeOperation) {
				final Set<Slot> group = of(operation);
				if (group.size() > 1) {
					groups.add(group);
				}
			}
		}
		return groups;
	}

	/**
	 * @param operation an operation
	 * @return the slots it changes
	 */
	Set<Slot> of(AbstractOperation operation) {
		final Set<Slot> slots = new LinkedHashSet<Slot>();
		add(operation, slots);
		return slots;
	}

	private void add(AbstractOperation operation, Set<Slot> slots) {
		if (operation instanceof CompositeOperation) {
			for (final AbstractOperation subOperation : ((CompositeOperation) operation).getSubOperations()) {
				add(subOperation, slots);
			}
		} else if (operation instanceof CreateDeleteOperation) {
			final CreateDeleteOperation createDelete = (CreateDeleteOperation) operation;
			for (final ModelElementId id : createDelete.getEObjectToIdMap().values()) {
				slots.add(createDelete.isDelete() ? Slot.existence(id.getId()) : Slot.place(id.getId()));
			}
			for (final AbstractOperation subOperation : createDelete.getSubOperations()) {
				add(subOperation, slots);
			}
		} else if (operation instanceof FeatureOperation && operation.getModelElementId() != null) {
			addFeature((FeatureOperation) operation, slots);
		}
	}

	private void addFeature(FeatureOperation operation, Set<Slot> slots) {
		final String id = operation.getModelElementId().getId();
		final EClass eClass = classes.get(id);
		// an element that no version has was created and deleted again
		final EStructuralFeature feature = eClass == null ? null
			: eClass.getEStructuralFeature(operation.getFeatureName());
		if (feature == null) {
			return;
		}
		final SlotFeature slotFeature = features.of(feature);
		if (operation instanceof FeatureMapOperation) {
			addEntries((FeatureMapOperation) operation, id, eClass, slotFeature, slots);
		} else if (feature instanceof EReference) {
			addReference(operation, id, (EReference) feature, slotFeature, slots);
		} else if (slotFeature == null) {
			return;
		} else if (slotFeature.kind() != SlotFeature.Kind.MEMBERS) {
			slots.add(Slot.value(id, slotFeature));
		} else if (operation instanceof MultiAttributeMoveOperation) {
			slots.add(Slot.order(id, slotFeature));
		} else {
			for (final Object value : attributeValues(operation)) {
				slots.add(Slot.member(id, slotFeature, ProjectState.fromAttribute(value)));
			}
		}
	}

	private void addEntries(FeatureMapOperation operation, String id, EClass eClass, SlotFeature map, Set<Slot> slots) {
		if (map == null) {
			return;
		}
		if (operation.isMove()) {
			slots.add(Slot.order(id, map));
			return;
		}
		final List<FeatureMapValue> values = new ArrayList<FeatureMapValue>(operation.getOldValues());
		values.addAll(operation.getNewValues());
		for (final FeatureMapValue value : values) {
			final EStructuralFeature feature = FeatureMaps.featureOf(eClass, value.getEntryFeature());
			if (value.isContainment()) {
				slots.add(Slot.place(value.getElementId()));
			} else if (feature != null) {
				final Object content = value.getElementId() != null ? value.getElementId()
					: ProjectState.fromAttribute(value.getValue() == null ? null
						: EcoreUtil.createFromString(((EAttribute) feature).getEAttributeType(), value.getValue()));
				final SlotFeature entryFeature = features.entry(map, feature);
				final int last = features.lastOccurrence(new SlotFeature.Entry(entryFeature, content, 0));
				for (int i = 0; i <= last; i++) {
					// the operation does not say which of several equal entries it changes
					slots.add(Slot.member(id, map, new SlotFeature.Entry(entryFeature, content, i)));
				}
			}
		}
	}

	private static Collection<Object> attributeValues(FeatureOperation operation) {
		final List<Object> values = new ArrayList<Object>();
		if (operation instanceof MultiAttributeOperation) {
			values.addAll(((MultiAttributeOperation) operation).getReferencedValues());
		} else if (operation instanceof MultiAttributeSetOperation) {
			values.add(((MultiAttributeSetOperation) operation).getOldValue());
			values.add(((MultiAttributeSetOperation) operation).getNewValue());
		} else if (operation instanceof AttributeOperation) {
			values.add(((AttributeOperation) operation).getOldValue());
			values.add(((AttributeOperation) operation).getNewValue());
		}
		return values;
	}

	private void addReference(FeatureOperation operation, String id, EReference reference, SlotFeature slotFeature,
		Set<Slot> slots) {
		if (reference.isContainer()) {
			slots.add(Slot.place(id));
			return;
		}
		if (operation instanceof MultiReferenceMoveOperation) {
			if (slotFeature != null) {
				slots.add(Slot.order(id, slotFeature));
			}
			return;
		}
		final SlotFeature primary = reference.isContainment() ? null : features.primaryOpposite(reference);
		for (final String target : targets(operation)) {
			if (reference.isContainment()) {
				slots.add(Slot.place(target));
			} else if (primary != null) {
				slots.add(reference(target, primary, id));
			} else if (slotFeature != null) {
				slots.add(reference(id, slotFeature, target));
			}
		}
	}

	private static Slot reference(String holder, SlotFeature feature, String target) {
		return feature.kind() == SlotFeature.Kind.VALUE ? Slot.value(holder, feature)
			: Slot.member(holder, feature, target);
	}

	private static List<String> targets(FeatureOperation operation) {
		final List<ModelElementId> ids = new ArrayList<ModelElementId>();
		if (operation instanceof MultiReferenceOperation) {
			ids.addAll(((MultiReferenceOperation) operation).getReferencedModelElements());
		} else if (operation instanceof MultiReferenceSetOperation) {
			ids.add(((MultiReferenceSetOperation) operation).getOldValue());
			ids.add(((MultiReferenceSetOperation) operation).getNewValue());
		} else if (operation instanceof SingleReferenceOperation) {
			ids.add(((SingleReferenceOperation) operation).getOldValue());
			ids.add(((SingleReferenceOperation) operation).getNewValue());
		}
		final List<String> targets = new ArrayList<String>();
		for (final ModelElementId id : ids) {
			if (id != null) {
				targets.add(id.getId());
			}
		}
		return targets;
	}

	/**
	 * Puts the operations that change a group's slots into one composite, for each group. An operation recorded
	 * between them that does not belong to the group stays outside if it can go before or after the composite, which it
	 * can if it has no element in common with those it would pass; otherwise it goes into the composite too.
	 *
	 * @param operations operations, in order; they must not be contained elsewhere
	 * @param groups the slots of each group
	 * @return the operations, in an order with the same result
	 */
	List<AbstractOperation> regroup(List<AbstractOperation> operations, Collection<? extends Set<Slot>> groups) {
		List<AbstractOperation> result = operations;
		for (final Set<Slot> group : groups) {
			result = regroup(result, group);
		}
		return result;
	}

	private List<AbstractOperation> regroup(List<AbstractOperation> operations, Set<Slot> group) {
		final Set<AbstractOperation> members = new LinkedHashSet<AbstractOperation>();
		int first = -1;
		int last = -1;
		for (int i = 0; i < operations.size(); i++) {
			for (final Slot slot : of(operations.get(i))) {
				if (group.contains(slot)) {
					members.add(operations.get(i));
					first = first < 0 ? i : first;
					last = i;
					break;
				}
			}
		}
		if (members.size() < 2) {
			return operations;
		}
		final List<AbstractOperation> before = new ArrayList<AbstractOperation>(operations.subList(0, first));
		final List<AbstractOperation> rest = new ArrayList<AbstractOperation>();
		Set<ModelElementId> passed = new LinkedHashSet<ModelElementId>();
		for (final AbstractOperation operation : operations.subList(first, last + 1)) {
			final Set<ModelElementId> involved = operation.getAllInvolvedModelElements();
			if (members.contains(operation) || isOverlapping(involved, passed)) {
				rest.add(operation);
				passed.addAll(involved);
			} else {
				before.add(operation);
			}
		}
		final List<AbstractOperation> inside = new ArrayList<AbstractOperation>();
		final List<AbstractOperation> after = new ArrayList<AbstractOperation>();
		passed = new LinkedHashSet<ModelElementId>();
		for (int i = rest.size() - 1; i >= 0; i--) {
			final AbstractOperation operation = rest.get(i);
			final Set<ModelElementId> involved = operation.getAllInvolvedModelElements();
			if (members.contains(operation) || isOverlapping(involved, passed)) {
				inside.add(0, operation);
				passed.addAll(involved);
			} else {
				after.add(0, operation);
			}
		}
		before.add(composite(inside));
		before.addAll(after);
		before.addAll(operations.subList(last + 1, operations.size()));
		return before;
	}

	private static boolean isOverlapping(Set<ModelElementId> some, Set<ModelElementId> others) {
		for (final ModelElementId id : some) {
			if (others.contains(id)) {
				return true;
			}
		}
		return false;
	}

	private static AbstractOperation composite(List<AbstractOperation> operations) {
		final CompositeOperation composite = OperationsFactory.eINSTANCE.createCompositeOperation();
		final AbstractOperation main = operations.get(operations.size() - 1);
		composite.getSubOperations().addAll(operations);
		composite.setMainOperation(main);
		composite.setModelElementId(ModelUtil.clone(main.getModelElementId()));
		return composite;
	}
}
