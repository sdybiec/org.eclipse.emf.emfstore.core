/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * chodnick
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.changeTracking;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.impl.ProjectImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.NotificationInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AttributeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.ContainmentType;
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
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.ReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.SingleReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.UnsetType;

/**
 * Converts an EMF notification to an Operation.
 *
 * @author chodnick
 */
public final class NotificationToOperationConverter {

	private final IdEObjectCollectionImpl project;

	/**
	 * Default constructor.
	 *
	 * @param project
	 *            project
	 */
	public NotificationToOperationConverter(IdEObjectCollectionImpl project) {
		this.project = project;
	}

	/**
	 * Converts given notification to an operation. May return null if the
	 * notification signifies a no-op.
	 *
	 * @param n
	 *            the notification to convert
	 * @return the operation or null
	 */
	// BEGIN COMPLEX CODE
	public AbstractOperation convert(NotificationInfo n) {

		if (n.isTouch() || n.isTransient() || !n.isValid()) {
			return null;
		}

		if (FeatureMaps.isFeatureMap(n.getFeature())) {
			return handleFeatureMap(n);
		}

		if (n.isReferenceNotification() && project.isLinksToOtherResourcesAllowed()) {
			if (!n.getReference().isMany()) {
				if (isOutside(n.getOldModelElementValue()) && isOutsideOrNull(n.getNewModelElementValue())
					|| isOutside(n.getNewModelElementValue()) && n.getOldModelElementValue() == null) {
					return null;
				}
			} else if (n.getEventType() != Notification.UNSET && hasOutsideValues(n)) {
				return handleListWithOutsideValues(n);
			}
		}

		switch (n.getEventType()) {

		case Notification.SET:
			if (n.isAttributeNotification()) {
				return handleSetAttribute(n);
			}
			return handleSetReference(n);

		case Notification.UNSET:
			if (n.isAttributeNotification()) {
				return handleUnsetAttribute(n);
			}
			return handleUnsetReference(n);

		case Notification.ADD:
			if (n.isAttributeNotification()) {
				return handleMultiAttribute(n);
			}
			return handleMultiReference(n);

		case Notification.ADD_MANY:
			if (n.isAttributeNotification()) {
				return handleMultiAttribute(n);
			}
			return handleMultiReference(n);

		case Notification.REMOVE:
			if (n.isAttributeNotification()) {
				return handleMultiAttribute(n);
			}
			return handleMultiReference(n);

		case Notification.REMOVE_MANY:
			if (n.isAttributeNotification()) {
				return handleMultiAttribute(n);
			}
			return handleMultiReference(n);

		case Notification.MOVE:
			if (n.isAttributeNotification()) {
				return handleAttributeMove(n);
			}
			return handleReferenceMove(n);

		default:
			return null;
		}
	}

	// END COMPLEX CODE

	private boolean isOutside(Object value) {
		return value instanceof EObject && !project.contains((EObject) value) // the quick answer for most
			&& project.getModelElementId((EObject) value) == null
			&& project.getDeletedModelElementId((EObject) value) == null;
	}

	private boolean isOutsideOrNull(Object value) {
		return value == null || isOutside(value);
	}

	private boolean hasOutside(Collection<?> values) {
		for (final Object value : values) {
			if (isOutside(value)) {
				return true;
			}
		}
		return false;
	}

	private boolean hasOutsideValues(NotificationInfo n) {
		// what an element contains is in the project with it, and there can be many thousands of children
		return !n.getReference().isContainment() && hasOutside(getList(n))
			|| hasOutside(asList(n.getOldValue())) || hasOutside(asList(n.getNewValue()));
	}

	private static List<?> asList(Object value) {
		return value instanceof Collection<?> ? new ArrayList<Object>((Collection<?>) value)
			: Collections.singletonList(value);
	}

	private static List<?> getList(NotificationInfo n) {
		final Object list = n.getNotifierModelElement().eGet(n.getReference(), false);
		return list instanceof InternalEList<?> ? ((InternalEList<?>) list).basicList() : (List<?>) list;
	}

	/*
	 * Records what happens to a list of references that holds elements outside of the project as it looks without them:
	 * the others that apply the operation don't have them.
	 */
	private AbstractOperation handleListWithOutsideValues(NotificationInfo n) {
		final int index = countInside(getList(n), n.getPosition());
		final EObject owner = n.getNotifierModelElement();
		final EReference reference = n.getReference();
		final List<EObject> added = inside(n.getNewValue());
		final List<EObject> removed = inside(n.getOldValue());
		AbstractOperation operation = null;
		switch (n.getEventType()) {
		case Notification.ADD:
		case Notification.ADD_MANY:
			operation = added.isEmpty() ? null
				: createMultiReferenceOperation(project, owner, reference, added, true, index);
			break;
		case Notification.REMOVE:
		case Notification.REMOVE_MANY:
			operation = removed.isEmpty() ? null
				: createMultiReferenceOperation(project, owner, reference, removed, false, index);
			break;
		case Notification.SET:
			if (!added.isEmpty() && !removed.isEmpty()) {
				operation = handleSetReference(n);
				((MultiReferenceSetOperation) operation).setIndex(index);
			} else if (!added.isEmpty() || !removed.isEmpty()) {
				operation = createMultiReferenceOperation(project, owner, reference,
					added.isEmpty() ? removed : added, removed.isEmpty(), index);
			}
			break;
		case Notification.MOVE:
			if (!added.isEmpty()) {
				final List<Object> before = new ArrayList<Object>(getList(n));
				before.add((Integer) n.getOldValue(), before.remove(n.getPosition()));
				final int oldIndex = countInside(before, (Integer) n.getOldValue());
				operation = oldIndex == index ? null
					: createMultiReferenceMoveOperation(project, owner, reference, added.get(0), oldIndex, index);
			}
			break;
		default:
			break;
		}
		if (operation instanceof MultiReferenceOperation && n.wasUnset()) {
			((MultiReferenceOperation) operation).setUnset(UnsetType.WAS_UNSET);
		}
		return operation;
	}

	private int countInside(List<?> values, int end) {
		int count = 0;
		for (int i = 0; i < Math.min(end, values.size()); i++) {
			if (!isOutside(values.get(i))) {
				count++;
			}
		}
		return count;
	}

	private List<EObject> inside(Object values) {
		final List<EObject> inside = new ArrayList<EObject>();
		for (final Object value : asList(values)) {
			if (value instanceof EObject && !isOutside(value)) {
				inside.add((EObject) value);
			}
		}
		return inside;
	}

	private AbstractOperation handleFeatureMap(NotificationInfo n) {
		final EObject owner = n.getNotifierModelElement();
		final FeatureMapOperation operation = createFeatureMapOperation(project, owner, n.getAttribute());
		final int position = Math.max(n.getPosition(), 0);
		if (n.isMoveEvent()) {
			final FeatureMap.Entry entry = (FeatureMap.Entry) n.getNewValue();
			addValue(project, operation, operation.getOldValues(), owner, (Integer) n.getOldValue(), entry);
			addValue(project, operation, operation.getNewValues(), owner, position, entry);
		} else {
			int index = 0;
			for (final FeatureMap.Entry entry : FeatureMaps.entriesIn(n.getOldValue())) {
				addValue(project, operation, operation.getOldValues(), owner,
					n.getNewValue() instanceof int[] ? ((int[]) n.getNewValue())[index] : position + index, entry);
				index++;
			}
			index = 0;
			for (final FeatureMap.Entry entry : FeatureMaps.entriesIn(n.getNewValue())) {
				addValue(project, operation, operation.getNewValues(), owner, position + index, entry);
				index++;
			}
		}
		// references to elements outside of the project are not tracked
		return operation.getOldValues().isEmpty() && operation.getNewValues().isEmpty() ? null : operation;
	}

	/**
	 * Creates an operation for a change to a feature map, without any values yet.
	 *
	 * @param collection the collection the element is in
	 * @param owner the element with the feature map
	 * @param map the feature map
	 * @return the operation
	 */
	public static FeatureMapOperation createFeatureMapOperation(IdEObjectCollectionImpl collection, EObject owner,
		EAttribute map) {
		final FeatureMapOperation operation = OperationsFactory.eINSTANCE.createFeatureMapOperation();
		setCommonValues(collection, operation, owner);
		operation.setFeatureName(map.getName());
		return operation;
	}

	/**
	 * Adds an entry to the old or the new values of an operation, in order of index. An entry that refers to an element
	 * outside of the project is left out.
	 *
	 * @param collection the collection the owner is in
	 * @param operation the operation
	 * @param values its old or its new values
	 * @param owner the element with the feature map
	 * @param index the position of the entry
	 * @param entry the entry
	 */
	public static void addValue(IdEObjectCollectionImpl collection, FeatureMapOperation operation,
		List<FeatureMapValue> values, EObject owner, int index, FeatureMap.Entry entry) {
		final EStructuralFeature feature = entry.getEStructuralFeature();
		final FeatureMapValue value = OperationsFactory.eINSTANCE.createFeatureMapValue();
		value.setIndex(index);
		value.setEntryFeature(FeatureMaps.nameOf(owner.eClass(), feature));
		if (feature instanceof EAttribute) {
			value.setValue(entry.getValue() == null ? null
				: EcoreUtil.convertToString(((EAttribute) feature).getEAttributeType(), entry.getValue()));
		} else {
			final EObject element = (EObject) entry.getValue();
			ModelElementId id = collection.getModelElementId(element);
			if (id == null) {
				id = collection.getDeletedModelElementId(element);
			}
			if (id == null) {
				if (element != null && ModelUtil.getProject(element) == collection) {
					throw new IllegalStateException(
						Messages.NotificationToOperationConverter_Element_Has_No_ID + element);
				}
				return;
			}
			value.setElementId(id.getId());
			final EReference reference = (EReference) feature;
			if (reference.isContainment()) {
				value.setContainment(true);
				operation.setContainmentType(ContainmentType.CONTAINMENT);
			}
			if (reference.getEOpposite() != null) {
				operation.setBidirectional(true);
				operation.setOppositeFeatureName(reference.getEOpposite().getName());
			}
		}
		int place = values.size();
		while (place > 0 && values.get(place - 1).getIndex() > index) {
			place--;
		}
		values.add(place, value);
	}

	@SuppressWarnings("unchecked")
	private AbstractOperation handleMultiAttribute(NotificationInfo n) {
		final MultiAttributeOperation operation = OperationsFactory.eINSTANCE.createMultiAttributeOperation();
		setCommonValues(project, operation, n.getNotifierModelElement());
		operation.setFeatureName(n.getAttribute().getName());
		operation.setAdd(n.isAddEvent() || n.isAddManyEvent());
		// operation.setIndex(n.getPosition());

		List<Object> list = null;

		switch (n.getEventType()) {

		case Notification.ADD:
			list = new ArrayList<Object>();
			operation.getIndexes().add(n.getPosition());
			list.add(n.getNewValue());
			break;
		case Notification.ADD_MANY:
			list = (List<Object>) n.getNewValue();
			for (int i = 0; i < list.size(); i++) {
				operation.getIndexes().add(n.getPosition() + i);
			}
			break;
		case Notification.REMOVE:
			list = new ArrayList<Object>();
			operation.getIndexes().add(n.getPosition());
			list.add(n.getOldValue());
			break;
		case Notification.REMOVE_MANY:
			list = (List<Object>) n.getOldValue();
			if (n.getNewValue() == null) {
				for (int i = 0; i < list.size(); i++) {
					operation.getIndexes().add(i);
				}
			} else {
				for (final int value : (int[]) n.getNewValue()) {
					operation.getIndexes().add(value);
				}
			}
			break;
		default:
			break;
		}

		if (list != null) {
			for (final Object valueElement : list) {
				operation.getReferencedValues().add(valueElement);
			}
		}

		if (n.wasUnset()) {
			operation.setUnset(UnsetType.WAS_UNSET);
		}

		return operation;
	}

	@SuppressWarnings("unchecked")
	private AbstractOperation handleMultiReference(NotificationInfo n) {

		List<EObject> list = new ArrayList<EObject>();

		switch (n.getEventType()) {
		case Notification.ADD:
			list.add(n.getNewModelElementValue());
			break;
		case Notification.ADD_MANY:
			list = (List<EObject>) n.getNewValue();
			break;
		case Notification.REMOVE:
			list.add(n.getOldModelElementValue());
			break;
		case Notification.REMOVE_MANY:
			list = (List<EObject>) n.getOldValue();
			break;
		default:
			break;
		}

		final boolean isAdd = n.isAddEvent() || n.isAddManyEvent();
		final MultiReferenceOperation multiRefOp = createMultiReferenceOperation(project, n.getNotifierModelElement(),
			n.getReference(), list, isAdd,
			n.getPosition());

		if (n.wasUnset()) {
			multiRefOp.setUnset(UnsetType.WAS_UNSET);
		}

		return multiRefOp;
	}

	/**
	 * Creates a multi reference operation based on the given information.
	 *
	 * @param collection
	 *            the collection the <code>modelElement</code> is contained in
	 * @param modelElement
	 *            the model element holding the reference
	 * @param reference
	 *            the actual reference
	 * @param referencedElements
	 *            the elements referenced by the reference
	 * @param isAdd
	 *            whether any referenced model elements were added to the <code>collection</code>
	 * @param position
	 *            the index of the model element within the <code>referenceElements</code> affected by
	 *            the generated operation
	 * @return a multi reference operation
	 */
	public static MultiReferenceOperation createMultiReferenceOperation(IdEObjectCollectionImpl collection,
		EObject modelElement, EReference reference, List<EObject> referencedElements, boolean isAdd, int position) {
		final MultiReferenceOperation op = OperationsFactory.eINSTANCE.createMultiReferenceOperation();
		setCommonValues(collection, op, modelElement);
		setBidirectionalAndContainmentInfo(op, reference);
		op.setFeatureName(reference.getName());
		op.setAdd(isAdd);
		op.setIndex(position);
		final List<ModelElementId> referencedModelElements = op.getReferencedModelElements();

		for (final EObject valueElement : referencedElements) {
			ModelElementId id = collection.getModelElementId(valueElement);
			if (id == null) {
				id = collection.getDeletedModelElementId(valueElement);
			}
			if (id != null) {
				referencedModelElements.add(id);
			} else if (ModelUtil.getProject(valueElement) == collection) {
				throw new IllegalStateException(
					Messages.NotificationToOperationConverter_Element_Has_No_ID + valueElement);
			}
			// ignore value elements outside of the current project, they are
			// not tracked
		}
		return op;

	}

	private AbstractOperation handleReferenceMove(NotificationInfo n) {

		final MultiReferenceMoveOperation op = OperationsFactory.eINSTANCE.createMultiReferenceMoveOperation();
		setCommonValues(project, op, n.getNotifierModelElement());
		op.setFeatureName(n.getReference().getName());
		op.setReferencedModelElementId(project.getModelElementId(n.getNewModelElementValue()));
		op.setNewIndex(n.getPosition());
		op.setOldIndex((Integer) n.getOldValue());

		return op;
	}

	private AbstractOperation handleAttributeMove(NotificationInfo n) {
		final MultiAttributeMoveOperation operation = OperationsFactory.eINSTANCE.createMultiAttributeMoveOperation();
		setCommonValues(project, operation, n.getNotifierModelElement());
		operation.setFeatureName(n.getAttribute().getName());
		operation.setNewIndex(n.getPosition());
		operation.setOldIndex((Integer) n.getOldValue());
		operation.setReferencedValue(n.getNewValue());
		return operation;
	}

	private AbstractOperation handleSetAttribute(NotificationInfo n) {

		if (!n.getAttribute().isMany()) {
			AttributeOperation op = null;
			// special handling for diagram layout changes
			op = OperationsFactory.eINSTANCE.createAttributeOperation();

			setCommonValues(project, op, n.getNotifierModelElement());
			op.setFeatureName(n.getAttribute().getName());
			op.setNewValue(n.getNewValue());
			op.setOldValue(n.getOldValue());

			if (n.wasUnset()) {
				op.setUnset(UnsetType.WAS_UNSET);
			}
			return op;
		}
		final MultiAttributeSetOperation setOperation = OperationsFactory.eINSTANCE
			.createMultiAttributeSetOperation();
		setCommonValues(project, setOperation, n.getNotifierModelElement());
		setOperation.setFeatureName(n.getAttribute().getName());
		setOperation.setNewValue(n.getNewValue());
		setOperation.setOldValue(n.getOldValue());
		setOperation.setIndex(n.getPosition());

		if (n.wasUnset()) {
			setOperation.setUnset(UnsetType.WAS_UNSET);
		}

		return setOperation;
	}

	/**
	 * Creates an operation that moves an element within a list of references.
	 *
	 * @param collection the collection with the elements
	 * @param modelElement the element with the list
	 * @param reference the reference
	 * @param referencedElement the element to move
	 * @param oldIndex its position
	 * @param newIndex its new position
	 * @return the operation
	 */
	public static MultiReferenceMoveOperation createMultiReferenceMoveOperation(IdEObjectCollectionImpl collection,
		EObject modelElement, EReference reference, EObject referencedElement, int oldIndex, int newIndex) {
		final MultiReferenceMoveOperation op = OperationsFactory.eINSTANCE.createMultiReferenceMoveOperation();
		setCommonValues(collection, op, modelElement);
		op.setFeatureName(reference.getName());
		op.setReferencedModelElementId(collection.getModelElementId(referencedElement));
		op.setOldIndex(oldIndex);
		op.setNewIndex(newIndex);
		return op;
	}

	/**
	 * Creates a single reference operation based on the given information.
	 *
	 * @param collection
	 *            the collection the <code>modelElement</code> is contained in
	 * @param oldReference
	 *            the {@link ModelElementId} of the model element the reference was pointing to
	 * @param newReference
	 *            the {@link ModelElementId} of the model element the reference is now pointing to
	 * @param reference
	 *            the actual reference
	 * @param modelElement
	 *            the model element holding the reference
	 * @return a single reference operation
	 */
	public static SingleReferenceOperation createSingleReferenceOperation(IdEObjectCollectionImpl collection,
		ModelElementId oldReference, ModelElementId newReference, EReference reference, EObject modelElement) {

		final SingleReferenceOperation op = OperationsFactory.eINSTANCE.createSingleReferenceOperation();
		setCommonValues(collection, op, modelElement);
		op.setFeatureName(reference.getName());
		setBidirectionalAndContainmentInfo(op, reference);

		op.setOldValue(oldReference);
		op.setNewValue(newReference);

		return op;
	}

	private AbstractOperation handleSetReference(NotificationInfo n) {

		ModelElementId oldModelElementId = project.getModelElementId(n.getOldModelElementValue());
		ModelElementId newModelElementId = project.getModelElementId(n.getNewModelElementValue());

		if (oldModelElementId == null) {
			oldModelElementId = ((ProjectImpl) project).getDeletedModelElementId(n.getOldModelElementValue());
		}

		if (newModelElementId == null) {
			newModelElementId = ((ProjectImpl) project).getDeletedModelElementId(n.getNewModelElementValue());
		}

		if (!n.getReference().isMany()) {
			final SingleReferenceOperation singleRefOperation = createSingleReferenceOperation(project,
				oldModelElementId,
				newModelElementId, n.getReference(),
				n.getNotifierModelElement());

			if (n.wasUnset()) {
				singleRefOperation.setUnset(UnsetType.WAS_UNSET);
			}

			return singleRefOperation;

		}
		final MultiReferenceSetOperation setOperation = OperationsFactory.eINSTANCE
			.createMultiReferenceSetOperation();
		setCommonValues(project, setOperation, (EObject) n.getNotifier());
		setOperation.setFeatureName(n.getReference().getName());
		setBidirectionalAndContainmentInfo(setOperation, n.getReference());

		setOperation.setIndex(n.getPosition());

		if (n.getOldValue() != null) {
			setOperation.setOldValue(oldModelElementId);
		}

		if (n.getNewValue() != null) {
			setOperation.setNewValue(newModelElementId);
		}

		if (n.wasUnset()) {
			setOperation.setUnset(UnsetType.WAS_UNSET);
		}

		return setOperation;
	}

	// utility methods
	private static void setCommonValues(IdEObjectCollectionImpl collection, AbstractOperation operation,
		EObject modelElement) {
		operation.setClientDate(new Date());
		ModelElementId id = collection.getModelElementId(modelElement);
		if (id == null) {
			id = collection.getDeletedModelElementId(modelElement);
		}
		if (id == null) {
			WorkspaceUtil.handleException(new IllegalStateException(
				Messages.NotificationToOperationConverter_Element_Has_No_ID
					+ modelElement));
		}
		operation.setModelElementId(id);
	}

	private static void setBidirectionalAndContainmentInfo(ReferenceOperation referenceOperation,
		EReference reference) {
		if (reference.getEOpposite() != null) {
			referenceOperation.setBidirectional(true);
			referenceOperation.setOppositeFeatureName(reference.getEOpposite().getName());
		} else {
			referenceOperation.setBidirectional(false);
		}
		if (reference.isContainer()) {
			referenceOperation.setContainmentType(ContainmentType.CONTAINER);
		}
		if (reference.isContainment()) {
			referenceOperation.setContainmentType(ContainmentType.CONTAINMENT);
		}
	}

	private AbstractOperation handleUnsetAttribute(NotificationInfo n) {
		final FeatureOperation op = (FeatureOperation) handleSetAttribute(n);
		op.setUnset(UnsetType.IS_UNSET);
		return op;
	}

	private AbstractOperation handleUnsetReference(NotificationInfo n) {
		FeatureOperation op;
		if (!n.getReference().isMany()) {
			op = (FeatureOperation) handleSetReference(n);
		} else {
			op = (FeatureOperation) handleMultiReference(n);
		}
		op.setUnset(UnsetType.IS_UNSET);
		return op;
	}

}
