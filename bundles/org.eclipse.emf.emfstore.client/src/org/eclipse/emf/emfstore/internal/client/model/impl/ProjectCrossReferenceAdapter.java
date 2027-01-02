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

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.impl.ENotificationImpl;
import org.eclipse.emf.ecore.util.ECrossReferenceAdapter;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;

/**
 * Knows which elements of a project refer to an element, including by references kept in feature maps.
 */
class ProjectCrossReferenceAdapter extends ECrossReferenceAdapter {

	@Override
	protected boolean isIncluded(EReference reference) {
		// a reference kept in a feature map is derived from it, but nothing else leads to its target
		return super.isIncluded(reference)
			|| reference.getEOpposite() == null && FeatureMaps.getStore(reference) != null;
	}

	/**
	 * When an entry of a feature map is replaced, EMF reports the new entry's value as a value of the old entry's
	 * feature, such as a text as a contained element. The notification about the map itself has the right features, so
	 * that one is used instead.
	 */
	@Override
	protected void selfAdapt(Notification notification) {
		if (notification.getEventType() != Notification.SET || !(notification.getNotifier() instanceof EObject)) {
			super.selfAdapt(notification);
			return;
		}
		final Object feature = notification.getFeature();
		if (FeatureMaps.isFeatureMap(feature)) {
			for (final FeatureMap.Entry entry : FeatureMaps.entriesIn(notification.getOldValue())) {
				adaptEntry(notification, Notification.REMOVE, entry);
			}
			for (final FeatureMap.Entry entry : FeatureMaps.entriesIn(notification.getNewValue())) {
				adaptEntry(notification, Notification.ADD, entry);
			}
			return;
		}
		// adding and removing the entry of a single-valued reference are reported as a change from and to null
		final boolean replaced = notification.getOldValue() != null && notification.getNewValue() != null;
		if (replaced && feature instanceof EReference
			&& FeatureMaps.getStore((EObject) notification.getNotifier(), (EReference) feature) != null) {
			return;
		}
		super.selfAdapt(notification);
	}

	private void adaptEntry(Notification notification, int eventType, FeatureMap.Entry entry) {
		final EStructuralFeature feature = entry.getEStructuralFeature();
		if (feature instanceof EReference && entry.getValue() != null) {
			final boolean added = eventType == Notification.ADD;
			super.selfAdapt(new ENotificationImpl((InternalEObject) notification.getNotifier(), eventType, feature,
				added ? null : entry.getValue(), added ? entry.getValue() : null));
		}
	}
}
