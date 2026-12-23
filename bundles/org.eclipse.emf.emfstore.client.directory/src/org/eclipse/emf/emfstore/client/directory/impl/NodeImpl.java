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
package org.eclipse.emf.emfstore.client.directory.impl;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.impl.ENotificationImpl;
import org.eclipse.emf.ecore.impl.MinimalEObjectImpl;
import org.eclipse.emf.emfstore.client.directory.Directory;
import org.eclipse.emf.emfstore.client.directory.DirectoryPackage;
import org.eclipse.emf.emfstore.client.directory.Node;

/**
 * An entry of the folder tree.
 */
public abstract class NodeImpl extends MinimalEObjectImpl.Container implements Node {

	private static final String SEPARATOR = "/"; //$NON-NLS-1$

	private String name;

	@Override
	protected EClass eStaticClass() {
		return DirectoryPackage.eINSTANCE.getNode();
	}

	public String getName() {
		return name;
	}

	public void setName(String newName) {
		final String oldName = name;
		name = newName;
		if (eNotificationRequired()) {
			eNotify(new ENotificationImpl(this, Notification.SET, DirectoryPackage.NODE__NAME, oldName, name));
		}
	}

	public Directory getParent() {
		return eContainer() instanceof Directory ? (Directory) eContainer() : null;
	}

	public String getPath() {
		final Directory parent = getParent();
		if (parent == null) {
			return SEPARATOR;
		}
		final String parentPath = parent.getPath();
		return (parentPath.endsWith(SEPARATOR) ? parentPath : parentPath + SEPARATOR) + name;
	}

	@Override
	public Object eGet(int featureID, boolean resolve, boolean coreType) {
		if (featureID == DirectoryPackage.NODE__NAME) {
			return getName();
		}
		return super.eGet(featureID, resolve, coreType);
	}

	@Override
	public void eSet(int featureID, Object newValue) {
		if (featureID == DirectoryPackage.NODE__NAME) {
			setName((String) newValue);
			return;
		}
		super.eSet(featureID, newValue);
	}

	@Override
	public void eUnset(int featureID) {
		if (featureID == DirectoryPackage.NODE__NAME) {
			setName(null);
			return;
		}
		super.eUnset(featureID);
	}

	@Override
	public boolean eIsSet(int featureID) {
		if (featureID == DirectoryPackage.NODE__NAME) {
			return name != null;
		}
		return super.eIsSet(featureID);
	}

	@Override
	public String toString() {
		if (eIsProxy()) {
			return super.toString();
		}
		return getClass().getSimpleName() + " " + getPath(); //$NON-NLS-1$
	}
}
