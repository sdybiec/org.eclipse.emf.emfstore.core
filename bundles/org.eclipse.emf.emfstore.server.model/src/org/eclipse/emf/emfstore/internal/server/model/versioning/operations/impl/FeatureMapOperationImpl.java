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
package org.eclipse.emf.emfstore.internal.server.model.versioning.operations.impl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.notify.NotificationChain;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EObjectContainmentEList;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapValue;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsPackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.UnkownFeatureException;

/**
 * <!-- begin-user-doc --> An implementation of the model object '<em><b>Feature Map Operation</b></em>'. <!--
 * end-user-doc -->
 *
 * @generated
 */
public class FeatureMapOperationImpl extends ReferenceOperationImpl implements FeatureMapOperation {

	/**
	 * The cached value of the '{@link #getOldValues() <em>Old Values</em>}' containment reference list.
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @see #getOldValues()
	 * @generated
	 * @ordered
	 */
	protected EList<FeatureMapValue> oldValues;

	/**
	 * The cached value of the '{@link #getNewValues() <em>New Values</em>}' containment reference list.
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @see #getNewValues()
	 * @generated
	 * @ordered
	 */
	protected EList<FeatureMapValue> newValues;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected FeatureMapOperationImpl() {
		super();
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	@Override
	protected EClass eStaticClass() {
		return OperationsPackage.Literals.FEATURE_MAP_OPERATION;
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public EList<FeatureMapValue> getOldValues() {
		if (oldValues == null) {
			oldValues = new EObjectContainmentEList<FeatureMapValue>(FeatureMapValue.class, this,
				OperationsPackage.FEATURE_MAP_OPERATION__OLD_VALUES);
		}
		return oldValues;
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public EList<FeatureMapValue> getNewValues() {
		if (newValues == null) {
			newValues = new EObjectContainmentEList<FeatureMapValue>(FeatureMapValue.class, this,
				OperationsPackage.FEATURE_MAP_OPERATION__NEW_VALUES);
		}
		return newValues;
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	@Override
	public NotificationChain eInverseRemove(InternalEObject otherEnd, int featureID, NotificationChain msgs) {
		switch (featureID) {
		case OperationsPackage.FEATURE_MAP_OPERATION__OLD_VALUES:
			return ((InternalEList<?>) getOldValues()).basicRemove(otherEnd, msgs);
		case OperationsPackage.FEATURE_MAP_OPERATION__NEW_VALUES:
			return ((InternalEList<?>) getNewValues()).basicRemove(otherEnd, msgs);
		default:
			return super.eInverseRemove(otherEnd, featureID, msgs);
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	@Override
	public Object eGet(int featureID, boolean resolve, boolean coreType) {
		switch (featureID) {
		case OperationsPackage.FEATURE_MAP_OPERATION__OLD_VALUES:
			return getOldValues();
		case OperationsPackage.FEATURE_MAP_OPERATION__NEW_VALUES:
			return getNewValues();
		default:
			return super.eGet(featureID, resolve, coreType);
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	@SuppressWarnings("unchecked")
	@Override
	public void eSet(int featureID, Object newValue) {
		switch (featureID) {
		case OperationsPackage.FEATURE_MAP_OPERATION__OLD_VALUES:
			getOldValues().clear();
			getOldValues().addAll((Collection<? extends FeatureMapValue>) newValue);
			return;
		case OperationsPackage.FEATURE_MAP_OPERATION__NEW_VALUES:
			getNewValues().clear();
			getNewValues().addAll((Collection<? extends FeatureMapValue>) newValue);
			return;
		default:
			super.eSet(featureID, newValue);
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	@Override
	public void eUnset(int featureID) {
		switch (featureID) {
		case OperationsPackage.FEATURE_MAP_OPERATION__OLD_VALUES:
			getOldValues().clear();
			return;
		case OperationsPackage.FEATURE_MAP_OPERATION__NEW_VALUES:
			getNewValues().clear();
			return;
		default:
			super.eUnset(featureID);
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	@Override
	public boolean eIsSet(int featureID) {
		switch (featureID) {
		case OperationsPackage.FEATURE_MAP_OPERATION__OLD_VALUES:
			return oldValues != null && !oldValues.isEmpty();
		case OperationsPackage.FEATURE_MAP_OPERATION__NEW_VALUES:
			return newValues != null && !newValues.isEmpty();
		default:
			return super.eIsSet(featureID);
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @generated NOT
	 */
	public boolean isMove() {
		if (getOldValues().size() != 1 || getNewValues().size() != 1) {
			return false;
		}
		final FeatureMapValue oldValue = getOldValues().get(0);
		final FeatureMapValue newValue = getNewValues().get(0);
		return isEqual(oldValue.getEntryFeature(), newValue.getEntryFeature())
			&& isEqual(oldValue.getValue(), newValue.getValue())
			&& isEqual(oldValue.getElementId(), newValue.getElementId());
	}

	private static boolean isEqual(String first, String second) {
		return first == null ? second == null : first.equals(second);
	}

	/**
	 * Changes the map as recorded. If the map has changed since, each entry to remove is the nearest one with the
	 * same feature and value, and each entry to add goes as near to its recorded position as possible.
	 *
	 * @generated NOT
	 */
	public void apply(IdEObjectCollection project) {
		final EObject owner = project.getModelElement(getModelElementId());
		if (owner == null) {
			// fail silently, as the other operations do
			return;
		}
		final EStructuralFeature feature;
		try {
			feature = getFeature(owner);
		} catch (final UnkownFeatureException e) {
			return;
		}
		if (!FeatureMaps.isFeatureMap(feature)) {
			return;
		}
		final FeatureMap map = (FeatureMap) owner.eGet(feature);
		if (isMove()) {
			final int position = find(project, owner, map, getOldValues().get(0), Collections.<Integer> emptySet());
			if (position != -1) {
				move(map, position, getNewValues().get(0).getIndex());
			}
			return;
		}

		final Map<EObject, ModelElementId> released = removeOldValues(project, owner, map);
		for (final FeatureMapValue value : getNewValues()) {
			add(project, owner, map, value);
		}

		// an element taken out of its container stays in the project until an operation deletes or places it
		for (final Map.Entry<EObject, ModelElementId> entry : released.entrySet()) {
			if (entry.getKey().eContainer() == null) {
				project.allocateModelElementIds(Collections.singletonMap(entry.getKey(), entry.getValue()));
				project.addModelElement(entry.getKey());
			}
		}
	}

	private Map<EObject, ModelElementId> removeOldValues(IdEObjectCollection project, EObject owner, FeatureMap map) {
		final Set<Integer> positions = new LinkedHashSet<Integer>();
		for (final FeatureMapValue value : getOldValues()) {
			final int position = find(project, owner, map, value, positions);
			if (position != -1) {
				positions.add(position);
			}
		}
		final Map<EObject, ModelElementId> released = new LinkedHashMap<EObject, ModelElementId>();
		final List<Integer> descending = new ArrayList<Integer>(positions);
		Collections.sort(descending, Collections.reverseOrder());
		for (final int position : descending) {
			final FeatureMap.Entry entry = map.get(position);
			if (FeatureMaps.isContainment(entry)) {
				final EObject element = (EObject) entry.getValue();
				final ModelElementId id = project.getModelElementId(element);
				if (id != null) {
					released.put(element, ModelUtil.clone(id));
				}
			}
			map.remove(position);
		}
		return released;
	}

	private static void add(IdEObjectCollection project, EObject owner, FeatureMap map, FeatureMapValue value) {
		final EStructuralFeature entryFeature = FeatureMaps.featureOf(owner.eClass(), value.getEntryFeature());
		if (entryFeature == null) {
			return;
		}
		final Object content;
		if (entryFeature instanceof EAttribute) {
			content = value.getValue() == null ? null
				: EcoreUtil.createFromString(((EAttribute) entryFeature).getEAttributeType(), value.getValue());
		} else {
			content = getElement(project, value);
			if (content == null) {
				return;
			}
		}
		if (FeatureMapUtil.isMany(owner, entryFeature)) {
			if (entryFeature.isUnique()) {
				final int position = indexOf(map, entryFeature, content);
				if (position != -1) {
					// the other end of a two-way reference has added it already
					move(map, position, value.getIndex());
					return;
				}
			}
		} else {
			// at most one entry of the map can have this feature
			final FeatureMapUtil.Validator validator = FeatureMapUtil.getValidator(owner.eClass(), entryFeature);
			for (int i = 0; i < map.size(); i++) {
				if (validator.isValid(map.getEStructuralFeature(i))) {
					map.set(i, FeatureMapUtil.createEntry(entryFeature, content));
					return;
				}
			}
		}
		map.add(Math.max(0, Math.min(value.getIndex(), map.size())), FeatureMapUtil.createEntry(entryFeature, content));
	}

	private static void move(FeatureMap map, int from, int to) {
		final int target = Math.max(0, Math.min(to, map.size() - 1));
		if (from != target) {
			map.move(target, from);
		}
	}

	private static int indexOf(FeatureMap map, EStructuralFeature entryFeature, Object content) {
		for (int i = 0; i < map.size(); i++) {
			final Object existing = map.getValue(i);
			if (map.getEStructuralFeature(i) == entryFeature
				&& (existing == null ? content == null : existing.equals(content))) {
				return i;
			}
		}
		return -1;
	}

	private static EObject getElement(IdEObjectCollection project, FeatureMapValue value) {
		if (value.getElementId() == null) {
			return null;
		}
		final ModelElementId id = createId(value.getElementId());
		final EObject element = project.getModelElement(id);
		return element != null ? element : ((IdEObjectCollectionImpl) project).getDeletedModelElement(id);
	}

	/** The position of the entry nearest to where the value was recorded, except the positions already taken. */
	private static int find(IdEObjectCollection project, EObject owner, FeatureMap map, FeatureMapValue value,
		Set<Integer> taken) {
		final EStructuralFeature entryFeature = FeatureMaps.featureOf(owner.eClass(), value.getEntryFeature());
		if (entryFeature == null) {
			return -1;
		}
		final EObject element = getElement(project, value);
		for (int distance = 0; distance < map.size() + Math.abs(value.getIndex()); distance++) {
			for (final int position : new int[] { value.getIndex() - distance, value.getIndex() + distance }) {
				if (position >= 0 && position < map.size() && !taken.contains(position)
					&& map.getEStructuralFeature(position) == entryFeature
					&& holds(map.getValue(position), value, entryFeature, element)) {
					return position;
				}
			}
		}
		return -1;
	}

	private static boolean holds(Object content, FeatureMapValue value, EStructuralFeature entryFeature,
		EObject element) {
		if (entryFeature instanceof EAttribute) {
			return isEqual(value.getValue(), content == null ? null
				: EcoreUtil.convertToString(((EAttribute) entryFeature).getEAttributeType(), content));
		}
		return element != null && content == element;
	}

	private static ModelElementId createId(String id) {
		final ModelElementId result = ModelFactory.eINSTANCE.createModelElementId();
		result.setId(id);
		return result;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @generated NOT
	 */
	@Override
	public AbstractOperation reverse() {
		final FeatureMapOperation operation = OperationsFactory.eINSTANCE.createFeatureMapOperation();
		super.reverse(operation);
		operation.getOldValues().addAll(EcoreUtil.copyAll(getNewValues()));
		operation.getNewValues().addAll(EcoreUtil.copyAll(getOldValues()));
		return operation;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @generated NOT
	 */
	@Override
	public Set<ModelElementId> getOtherInvolvedModelElements() {
		final Set<ModelElementId> result = new LinkedHashSet<ModelElementId>();
		addIds(getOldValues(), result);
		addIds(getNewValues(), result);
		return result;
	}

	private static void addIds(List<FeatureMapValue> values, Set<ModelElementId> result) {
		for (final FeatureMapValue value : values) {
			if (value.getElementId() != null) {
				result.add(createId(value.getElementId()));
			}
		}
	}

} // FeatureMapOperationImpl
