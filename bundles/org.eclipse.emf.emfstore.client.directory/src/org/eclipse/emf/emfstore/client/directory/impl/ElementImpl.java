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
import org.eclipse.emf.common.notify.NotificationChain;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.impl.ENotificationImpl;
import org.eclipse.emf.emfstore.client.directory.DirectoryPackage;
import org.eclipse.emf.emfstore.client.directory.Element;

/**
 * An entry holding one model element.
 */
public class ElementImpl extends NodeImpl implements Element {

	private EObject content;

	@Override
	protected EClass eStaticClass() {
		return DirectoryPackage.eINSTANCE.getElement();
	}

	public EObject getContent() {
		return content;
	}

	private NotificationChain basicSetContent(EObject newContent, NotificationChain msgs) {
		final EObject oldContent = content;
		content = newContent;
		NotificationChain chain = msgs;
		if (eNotificationRequired()) {
			final ENotificationImpl notification = new ENotificationImpl(this, Notification.SET,
				DirectoryPackage.ELEMENT__CONTENT, oldContent, newContent);
			if (chain == null) {
				chain = notification;
			} else {
				chain.add(notification);
			}
		}
		return chain;
	}

	public void setContent(EObject newContent) {
		if (newContent != content) {
			NotificationChain msgs = null;
			if (content != null) {
				msgs = ((InternalEObject) content).eInverseRemove(this,
					EOPPOSITE_FEATURE_BASE - DirectoryPackage.ELEMENT__CONTENT, null, msgs);
			}
			if (newContent != null) {
				msgs = ((InternalEObject) newContent).eInverseAdd(this,
					EOPPOSITE_FEATURE_BASE - DirectoryPackage.ELEMENT__CONTENT, null, msgs);
			}
			msgs = basicSetContent(newContent, msgs);
			if (msgs != null) {
				msgs.dispatch();
			}
		} else if (eNotificationRequired()) {
			eNotify(new ENotificationImpl(this, Notification.SET, DirectoryPackage.ELEMENT__CONTENT, newContent,
				newContent));
		}
	}

	@Override
	public NotificationChain eInverseRemove(InternalEObject otherEnd, int featureID, NotificationChain msgs) {
		if (featureID == DirectoryPackage.ELEMENT__CONTENT) {
			return basicSetContent(null, msgs);
		}
		return super.eInverseRemove(otherEnd, featureID, msgs);
	}

	@Override
	public Object eGet(int featureID, boolean resolve, boolean coreType) {
		if (featureID == DirectoryPackage.ELEMENT__CONTENT) {
			return getContent();
		}
		return super.eGet(featureID, resolve, coreType);
	}

	@Override
	public void eSet(int featureID, Object newValue) {
		if (featureID == DirectoryPackage.ELEMENT__CONTENT) {
			setContent((EObject) newValue);
			return;
		}
		super.eSet(featureID, newValue);
	}

	@Override
	public void eUnset(int featureID) {
		if (featureID == DirectoryPackage.ELEMENT__CONTENT) {
			setContent(null);
			return;
		}
		super.eUnset(featureID);
	}

	@Override
	public boolean eIsSet(int featureID) {
		if (featureID == DirectoryPackage.ELEMENT__CONTENT) {
			return content != null;
		}
		return super.eIsSet(featureID);
	}
}
