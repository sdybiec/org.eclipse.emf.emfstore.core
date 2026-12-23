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
package org.eclipse.emf.emfstore.internal.server.model.versioning.operations;

import org.eclipse.emf.ecore.EObject;

/**
 * <!-- begin-user-doc --> One entry of a feature map, as a {@link FeatureMapOperation} records it: its position, its
 * feature, and either a value or an element. <!-- end-user-doc -->
 *
 * @see org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsPackage#getFeatureMapValue()
 * @model
 * @generated
 */
public interface FeatureMapValue extends EObject {

	/**
	 * Returns the value of the '<em><b>Index</b></em>' attribute.
	 * <!-- begin-user-doc --> It is the position of the entry in the map, before the change for an old value and after it for a new one.
	 * <!-- end-user-doc -->
	 *
	 * @return the value of the '<em>Index</em>' attribute.
	 * @model
	 * @generated
	 */
	int getIndex();

	/**
	 * Sets the value of the '<em><b>Index</b></em>' attribute.
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @param value the new value of the '<em>Index</em>' attribute.
	 * @generated
	 */
	void setIndex(int value);

	/**
	 * Returns the value of the '<em><b>EntryFeature</b></em>' attribute.
	 * <!-- begin-user-doc --> It is the name of the feature of the entry, qualified if it belongs to another class than the map does.
	 * <!-- end-user-doc -->
	 *
	 * @return the value of the '<em>EntryFeature</em>' attribute.
	 * @model
	 * @generated
	 */
	String getEntryFeature();

	/**
	 * Sets the value of the '<em><b>EntryFeature</b></em>' attribute.
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @param value the new value of the '<em>EntryFeature</em>' attribute.
	 * @generated
	 */
	void setEntryFeature(String value);

	/**
	 * Returns the value of the '<em><b>Value</b></em>' attribute.
	 * <!-- begin-user-doc --> It is the value of an attribute, in the string form of its data type.
	 * <!-- end-user-doc -->
	 *
	 * @return the value of the '<em>Value</em>' attribute.
	 * @model
	 * @generated
	 */
	String getValue();

	/**
	 * Sets the value of the '<em><b>Value</b></em>' attribute.
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @param value the new value of the '<em>Value</em>' attribute.
	 * @generated
	 */
	void setValue(String value);

	/**
	 * Returns the value of the '<em><b>ElementId</b></em>' attribute.
	 * <!-- begin-user-doc --> It is the id of the contained or referenced element.
	 * <!-- end-user-doc -->
	 *
	 * @return the value of the '<em>ElementId</em>' attribute.
	 * @model
	 * @generated
	 */
	String getElementId();

	/**
	 * Sets the value of the '<em><b>ElementId</b></em>' attribute.
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @param value the new value of the '<em>ElementId</em>' attribute.
	 * @generated
	 */
	void setElementId(String value);

	/**
	 * Returns the value of the '<em><b>Containment</b></em>' attribute.
	 * <!-- begin-user-doc --> It is whether the entry contains the element.
	 * <!-- end-user-doc -->
	 *
	 * @return the value of the '<em>Containment</em>' attribute.
	 * @model
	 * @generated
	 */
	boolean isContainment();

	/**
	 * Sets the value of the '<em><b>Containment</b></em>' attribute.
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @param value the new value of the '<em>Containment</em>' attribute.
	 * @generated
	 */
	void setContainment(boolean value);

} // FeatureMapValue
