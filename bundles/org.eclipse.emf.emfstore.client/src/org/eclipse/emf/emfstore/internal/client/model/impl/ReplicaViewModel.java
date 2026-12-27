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

import java.text.MessageFormat;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESReplicaIndex;
import org.eclipse.emf.emfstore.client.ESReplicaModel;
import org.eclipse.emf.emfstore.client.ESReplicaView;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/** The model as a view sees it: refuses to find elements that the view didn't say it depends on. */
final class ReplicaViewModel implements ESReplicaModel {

	private final ReplicaState model;
	private final ESReplicaView<?, ?> view;

	ReplicaViewModel(ReplicaState model, ESReplicaView<?, ?> view) {
		this.model = model;
		this.view = view;
	}

	private static boolean isCovered(ESReplicaView<?, ?> view, Class<?> type) {
		return view.getTypes().isEmpty() || view.getTypes().stream().anyMatch(any -> any.isAssignableFrom(type));
	}

	private static void check(ESReplicaView<?, ?> view, Class<?> type) {
		if (!isCovered(view, type)) {
			throw new IllegalStateException(MessageFormat.format(
				"The view {0} reads elements of {1}, but doesn''t depend on this class. Add it to ESReplicaView.dependingOn.", //$NON-NLS-1$
				view, type.getName()));
		}
	}

	/** Checks that a view depends on all that another one depends on, whose result it uses. */
	static void checkUses(ESReplicaView<?, ?> user, ESReplicaView<?, ?> used) {
		if (used.getTypes().isEmpty()) {
			check(user, EObject.class);
		}
		for (final Class<?> type : used.getTypes()) {
			check(user, type);
		}
	}

	/**
	 * {@inheritDoc}
	 */
	public ESPrimaryVersionSpec getVersion() {
		if (!view.getTypes().isEmpty()) {
			throw new IllegalStateException(MessageFormat.format(
				"The view {0} doesn''t depend on the whole model, so its result would show an old version.", view)); //$NON-NLS-1$
		}
		return model.getVersion();
	}

	/**
	 * {@inheritDoc}
	 */
	public <K, E extends EObject> List<E> find(ESReplicaIndex<K, E> index, K key) {
		check(view, index.getType());
		return model.find(index, key);
	}

	/**
	 * {@inheritDoc}
	 */
	public EObject getModelElement(ESModelElementId modelElementId) {
		final EObject element = model.getModelElement(modelElementId);
		if (element != null) {
			check(view, element.getClass());
		}
		return element;
	}

	/**
	 * {@inheritDoc}
	 */
	public ESModelElementId getModelElementId(EObject modelElement) {
		return model.getModelElementId(modelElement);
	}

	/**
	 * {@inheritDoc}
	 */
	public EList<EObject> getModelElements() {
		check(view, EObject.class);
		return model.getModelElements();
	}

	/**
	 * {@inheritDoc}
	 */
	public Set<EObject> getAllModelElements() {
		check(view, EObject.class);
		return model.getAllModelElements();
	}

	/**
	 * {@inheritDoc}
	 */
	public boolean contains(ESModelElementId modelElementId) {
		return getModelElement(modelElementId) != null;
	}

	/**
	 * {@inheritDoc}
	 */
	public boolean contains(EObject modelElement) {
		check(view, modelElement.getClass());
		return model.contains(modelElement);
	}

	/**
	 * {@inheritDoc}
	 */
	public <U extends EObject> Set<U> getAllModelElementsByClass(Class<U> modelElementClass,
		Boolean includeSubclasses) {
		check(view, modelElementClass);
		return model.getAllModelElementsByClass(modelElementClass, includeSubclasses);
	}

	/**
	 * {@inheritDoc}
	 */
	public <U extends EObject> Set<U> getAllModelElementsByClass(Class<U> modelElementClass) {
		check(view, modelElementClass);
		return model.getAllModelElementsByClass(modelElementClass);
	}
}
