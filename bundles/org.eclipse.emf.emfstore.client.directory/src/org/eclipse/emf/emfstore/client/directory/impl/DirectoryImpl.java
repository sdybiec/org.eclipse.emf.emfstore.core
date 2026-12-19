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

import java.util.Collection;

import org.eclipse.emf.common.notify.NotificationChain;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EObjectContainmentEList;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.emfstore.client.directory.Directory;
import org.eclipse.emf.emfstore.client.directory.DirectoryPackage;
import org.eclipse.emf.emfstore.client.directory.Node;

/**
 * A folder.
 */
public class DirectoryImpl extends NodeImpl implements Directory {

	private EList<Node> children;

	@Override
	protected EClass eStaticClass() {
		return DirectoryPackage.eINSTANCE.getDirectory();
	}

	public EList<Node> getChildren() {
		if (children == null) {
			children = new EObjectContainmentEList<Node>(Node.class, this, DirectoryPackage.DIRECTORY__CHILDREN);
		}
		return children;
	}

	public Node getChild(String name) {
		if (name == null) {
			return null;
		}
		for (final Node child : getChildren()) {
			if (name.equals(child.getName())) {
				return child;
			}
		}
		return null;
	}

	@Override
	public NotificationChain eInverseRemove(InternalEObject otherEnd, int featureID, NotificationChain msgs) {
		if (featureID == DirectoryPackage.DIRECTORY__CHILDREN) {
			return ((InternalEList<?>) getChildren()).basicRemove(otherEnd, msgs);
		}
		return super.eInverseRemove(otherEnd, featureID, msgs);
	}

	@Override
	public Object eGet(int featureID, boolean resolve, boolean coreType) {
		if (featureID == DirectoryPackage.DIRECTORY__CHILDREN) {
			return getChildren();
		}
		return super.eGet(featureID, resolve, coreType);
	}

	@SuppressWarnings("unchecked")
	@Override
	public void eSet(int featureID, Object newValue) {
		if (featureID == DirectoryPackage.DIRECTORY__CHILDREN) {
			getChildren().clear();
			getChildren().addAll((Collection<? extends Node>) newValue);
			return;
		}
		super.eSet(featureID, newValue);
	}

	@Override
	public void eUnset(int featureID) {
		if (featureID == DirectoryPackage.DIRECTORY__CHILDREN) {
			getChildren().clear();
			return;
		}
		super.eUnset(featureID);
	}

	@Override
	public boolean eIsSet(int featureID) {
		if (featureID == DirectoryPackage.DIRECTORY__CHILDREN) {
			return children != null && !children.isEmpty();
		}
		return super.eIsSet(featureID);
	}
}
