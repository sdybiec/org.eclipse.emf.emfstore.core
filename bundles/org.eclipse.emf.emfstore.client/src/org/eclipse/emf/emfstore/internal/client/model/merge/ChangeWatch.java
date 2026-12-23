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

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.ModelElementIdAdapter;
import org.eclipse.emf.emfstore.internal.common.model.util.IdEObjectCollectionChangeObserver;

/**
 * Watches a project for the elements that change. It may name some that end up as they were, but misses none.
 */
final class ChangeWatch implements IdEObjectCollectionChangeObserver {

	private final Project project;
	private final Map<String, EObject> before;
	private final Set<String> changed = new LinkedHashSet<String>();

	/**
	 * @param project the project, which is watched from now on
	 */
	ChangeWatch(Project project) {
		this.project = project;
		before = new HashMap<String, EObject>(project.getIdToEObjectMapping());
		project.addIdEObjectCollectionChangeObserver(this);
	}

	/**
	 * Stops watching.
	 *
	 * @return the ids of the elements that were changed, added or removed
	 */
	Set<String> stop() {
		project.removeIdEObjectCollectionChangeObserver(this);
		// An element added or removed together with its container is not notified on its own. One that was removed and
		// created again is another object.
		final Map<String, EObject> now = project.getIdToEObjectMapping();
		for (final Map.Entry<String, EObject> entry : before.entrySet()) {
			if (now.get(entry.getKey()) != entry.getValue()) {
				changed.add(entry.getKey());
			}
		}
		for (final String id : now.keySet()) {
			if (!before.containsKey(id)) {
				changed.add(id);
			}
		}
		return changed;
	}

	/** {@inheritDoc} */
	public void notify(Notification notification, IdEObjectCollection collection, EObject modelElement) {
		add(modelElement);
		// an element that moves changes its place, but is not notified itself
		add(notification.getOldValue());
		add(notification.getNewValue());
	}

	private void add(Object value) {
		if (value instanceof FeatureMap.Entry) {
			add(((FeatureMap.Entry) value).getValue());
		} else if (value instanceof Collection<?>) {
			for (final Object member : (Collection<?>) value) {
				add(member);
			}
		} else if (value instanceof EObject) {
			final String id = ModelElementIdAdapter.getId((EObject) value);
			if (id != null) {
				changed.add(id);
			}
		}
	}

	/** {@inheritDoc} */
	public void modelElementAdded(IdEObjectCollection collection, EObject eObject) {
		add(eObject);
	}

	/** {@inheritDoc} */
	public void modelElementRemoved(IdEObjectCollection collection, EObject eObject) {
		add(eObject);
	}

	/** {@inheritDoc} */
	public void collectionDeleted(IdEObjectCollection collection) {
		// the watched project is not deleted
	}
}
