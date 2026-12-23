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

import org.eclipse.emf.common.util.EList;

/**
 * <!-- begin-user-doc --> A change to a feature map. The old values are the entries that it removes, with their
 * positions before the change; the new values are the entries that it adds, with their positions after the change. A
 * move has the same entry as its only old and its only new value. <!-- end-user-doc -->
 *
 * @see org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsPackage#getFeatureMapOperation()
 * @model
 * @generated
 */
public interface FeatureMapOperation extends ReferenceOperation {

	/**
	 * Returns the value of the '<em><b>Old Values</b></em>' containment reference list, in ascending order of index.
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @return the value of the '<em>Old Values</em>' containment reference list.
	 * @model containment="true"
	 * @generated
	 */
	EList<FeatureMapValue> getOldValues();

	/**
	 * Returns the value of the '<em><b>New Values</b></em>' containment reference list, in ascending order of index.
	 * <!-- begin-user-doc --> <!-- end-user-doc -->
	 *
	 * @return the value of the '<em>New Values</em>' containment reference list.
	 * @model containment="true"
	 * @generated
	 */
	EList<FeatureMapValue> getNewValues();

	/**
	 * Whether the change only moves an entry to another position.
	 *
	 * @return whether the only old value and the only new value are the same entry
	 * @generated NOT
	 */
	boolean isMove();

} // FeatureMapOperation
