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
package org.eclipse.emf.emfstore.internal.client.model.keys;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.Project;

/**
 * The references with keys that the elements of a project have.
 */
final class KeyedReferences {

	private final Map<EClass, List<EReference>> references = new HashMap<EClass, List<EReference>>();
	private boolean isEmpty = true;
	private boolean hasOneWayLinks;

	/**
	 * @param project the project whose elements to look at
	 */
	KeyedReferences(Project project) {
		for (final EObject element : project.getIdToEObjectMapping().values()) {
			if (!references.containsKey(element.eClass())) {
				add(element.eClass());
			}
		}
	}

	private void add(EClass eClass) {
		final List<EReference> keyed = new ArrayList<EReference>();
		for (final EReference reference : eClass.getEAllReferences()) {
			if (isKeyed(reference)) {
				keyed.add(reference);
				isEmpty = false;
				hasOneWayLinks |= isOneWayLink(reference);
			}
		}
		references.put(eClass, keyed);
	}

	/**
	 * @param eClass the class of an element of the project
	 * @return its references with keys
	 */
	List<EReference> of(EClass eClass) {
		final List<EReference> keyed = references.get(eClass);
		return keyed == null ? Collections.<EReference> emptyList() : keyed;
	}

	/** @return whether no element has a reference with keys */
	boolean isEmpty() {
		return isEmpty;
	}

	/** @return whether there is a reference with keys that only an index of all references leads back from */
	boolean hasOneWayLinks() {
		return hasOneWayLinks;
	}

	/**
	 * @param reference a reference
	 * @return whether it is neither a containment nor has an opposite
	 */
	static boolean isOneWayLink(EReference reference) {
		return !reference.isContainment() && reference.getEOpposite() == null;
	}

	/**
	 * @param feature a feature, or {@code null}
	 * @return whether it is a reference to many elements that is part of the shared model and has keys
	 */
	static boolean isKeyed(EStructuralFeature feature) {
		if (!(feature instanceof EReference) || !feature.isMany()) {
			return false;
		}
		final EReference reference = (EReference) feature;
		return !reference.getEKeys().isEmpty() && FeatureMaps.isSaved(reference)
			&& (!reference.isDerived() || FeatureMaps.getStore(reference) != null)
			// a metamodel can name attributes that the elements do not have
			&& reference.getEReferenceType().getEAllAttributes().containsAll(reference.getEKeys());
	}
}
