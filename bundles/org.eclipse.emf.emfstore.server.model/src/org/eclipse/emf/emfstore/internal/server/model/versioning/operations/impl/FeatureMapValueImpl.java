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

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.impl.ENotificationImpl;
import org.eclipse.emf.ecore.impl.EObjectImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapValue;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsPackage;

/**
 * <!-- begin-user-doc --> An implementation of the model object '<em><b>Feature Map Value</b></em>'. <!--
 * end-user-doc -->
 *
 * @generated
 */
public class FeatureMapValueImpl extends EObjectImpl implements FeatureMapValue {

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected static final int INDEX_EDEFAULT = 0;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected int index = INDEX_EDEFAULT;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected static final String ENTRY_FEATURE_EDEFAULT = null;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected String entryFeature = ENTRY_FEATURE_EDEFAULT;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected static final String VALUE_EDEFAULT = null;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected String value = VALUE_EDEFAULT;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected static final String ELEMENT_ID_EDEFAULT = null;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected String elementId = ELEMENT_ID_EDEFAULT;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected static final boolean CONTAINMENT_EDEFAULT = false;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected boolean containment = CONTAINMENT_EDEFAULT;

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	protected FeatureMapValueImpl() {
		super();
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	@Override
	protected EClass eStaticClass() {
		return OperationsPackage.Literals.FEATURE_MAP_VALUE;
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public int getIndex() {
		return index;
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public void setIndex(int newIndex) {
		final int oldIndex = index;
		index = newIndex;
		if (eNotificationRequired()) {
			eNotify(new ENotificationImpl(this, Notification.SET,
				OperationsPackage.FEATURE_MAP_VALUE__INDEX, oldIndex, index));
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public String getEntryFeature() {
		return entryFeature;
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public void setEntryFeature(String newEntryFeature) {
		final String oldEntryFeature = entryFeature;
		entryFeature = newEntryFeature;
		if (eNotificationRequired()) {
			eNotify(new ENotificationImpl(this, Notification.SET,
				OperationsPackage.FEATURE_MAP_VALUE__ENTRY_FEATURE, oldEntryFeature, entryFeature));
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public String getValue() {
		return value;
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public void setValue(String newValue) {
		final String oldValue = value;
		value = newValue;
		if (eNotificationRequired()) {
			eNotify(new ENotificationImpl(this, Notification.SET,
				OperationsPackage.FEATURE_MAP_VALUE__VALUE, oldValue, value));
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public String getElementId() {
		return elementId;
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public void setElementId(String newElementId) {
		final String oldElementId = elementId;
		elementId = newElementId;
		if (eNotificationRequired()) {
			eNotify(new ENotificationImpl(this, Notification.SET,
				OperationsPackage.FEATURE_MAP_VALUE__ELEMENT_ID, oldElementId, elementId));
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public boolean isContainment() {
		return containment;
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	public void setContainment(boolean newContainment) {
		final boolean oldContainment = containment;
		containment = newContainment;
		if (eNotificationRequired()) {
			eNotify(new ENotificationImpl(this, Notification.SET,
				OperationsPackage.FEATURE_MAP_VALUE__CONTAINMENT, oldContainment, containment));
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
		case OperationsPackage.FEATURE_MAP_VALUE__INDEX:
			return getIndex();
		case OperationsPackage.FEATURE_MAP_VALUE__ENTRY_FEATURE:
			return getEntryFeature();
		case OperationsPackage.FEATURE_MAP_VALUE__VALUE:
			return getValue();
		case OperationsPackage.FEATURE_MAP_VALUE__ELEMENT_ID:
			return getElementId();
		case OperationsPackage.FEATURE_MAP_VALUE__CONTAINMENT:
			return isContainment();
		default:
			return super.eGet(featureID, resolve, coreType);
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	@Override
	public void eSet(int featureID, Object newValue) {
		switch (featureID) {
		case OperationsPackage.FEATURE_MAP_VALUE__INDEX:
			setIndex((Integer) newValue);
			return;
		case OperationsPackage.FEATURE_MAP_VALUE__ENTRY_FEATURE:
			setEntryFeature((String) newValue);
			return;
		case OperationsPackage.FEATURE_MAP_VALUE__VALUE:
			setValue((String) newValue);
			return;
		case OperationsPackage.FEATURE_MAP_VALUE__ELEMENT_ID:
			setElementId((String) newValue);
			return;
		case OperationsPackage.FEATURE_MAP_VALUE__CONTAINMENT:
			setContainment((Boolean) newValue);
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
		case OperationsPackage.FEATURE_MAP_VALUE__INDEX:
			setIndex(INDEX_EDEFAULT);
			return;
		case OperationsPackage.FEATURE_MAP_VALUE__ENTRY_FEATURE:
			setEntryFeature(ENTRY_FEATURE_EDEFAULT);
			return;
		case OperationsPackage.FEATURE_MAP_VALUE__VALUE:
			setValue(VALUE_EDEFAULT);
			return;
		case OperationsPackage.FEATURE_MAP_VALUE__ELEMENT_ID:
			setElementId(ELEMENT_ID_EDEFAULT);
			return;
		case OperationsPackage.FEATURE_MAP_VALUE__CONTAINMENT:
			setContainment(CONTAINMENT_EDEFAULT);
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
		case OperationsPackage.FEATURE_MAP_VALUE__INDEX:
			return index != INDEX_EDEFAULT;
		case OperationsPackage.FEATURE_MAP_VALUE__ENTRY_FEATURE:
			return entryFeature != null;
		case OperationsPackage.FEATURE_MAP_VALUE__VALUE:
			return value != null;
		case OperationsPackage.FEATURE_MAP_VALUE__ELEMENT_ID:
			return elementId != null;
		case OperationsPackage.FEATURE_MAP_VALUE__CONTAINMENT:
			return containment != CONTAINMENT_EDEFAULT;
		default:
			return super.eIsSet(featureID);
		}
	}

	/**
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @generated
	 */
	@Override
	public String toString() {
		if (eIsProxy()) {
			return super.toString();
		}
		final StringBuffer result = new StringBuffer(super.toString());
		result.append(" (index: "); //$NON-NLS-1$
		result.append(index);
		result.append(", entryFeature: "); //$NON-NLS-1$
		result.append(entryFeature);
		result.append(", value: "); //$NON-NLS-1$
		result.append(value);
		result.append(", elementId: "); //$NON-NLS-1$
		result.append(elementId);
		result.append(", containment: "); //$NON-NLS-1$
		result.append(containment);
		result.append(')');
		return result.toString();
	}

} // FeatureMapValueImpl
