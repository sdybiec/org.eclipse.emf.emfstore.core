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
package org.eclipse.emf.emfstore.internal.common;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.ExtendedMetaData;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import java.util.Set;

/**
 * Helpers for models with feature maps. A feature map is an attribute whose entries each name a feature and hold a
 * value for it. The named features are declared transient, because the map stores their values: they look like
 * features that are not saved, but they are.
 */
public final class FeatureMaps {

	private FeatureMaps() {
	}

	/**
	 * Returns the feature map that stores the values of a feature.
	 *
	 * @param feature a feature
	 * @return the saved feature map, or {@code null} if the feature stores its own values, or none
	 */
	public static EAttribute getStore(EStructuralFeature feature) {
		if (!feature.isTransient() || !feature.isVolatile() || feature.getEContainingClass() == null) {
			return null;
		}
		final ExtendedMetaData metaData = ExtendedMetaData.INSTANCE;
		EStructuralFeature store = metaData.getGroup(feature);
		if (store == null && metaData.getFeatureKind(feature) >= ExtendedMetaData.ELEMENT_FEATURE) {
			// all elements of a type with mixed content are in its map of text and elements
			store = metaData.getMixedFeature(feature.getEContainingClass());
		}
		if (store == null || store == feature) {
			return null;
		}
		if (!store.isTransient()) {
			return isFeatureMap(store) ? (EAttribute) store : null;
		}
		return getStore(store);
	}

	/**
	 * Returns the feature map that stores the values an element has for a feature, which may belong to another class.
	 *
	 * @param owner an element
	 * @param feature a feature
	 * @return the saved feature map, or {@code null} if the values are not in one
	 */
	public static EAttribute getStore(EObject owner, EStructuralFeature feature) {
		if (owner.eClass().getFeatureID(feature) != -1) {
			return getStore(feature);
		}
		for (final EAttribute map : getFeatureMaps(owner.eClass())) {
			for (final FeatureMap.Entry entry : (FeatureMap) owner.eGet(map)) {
				if (entry.getEStructuralFeature() == feature) {
					return map;
				}
			}
		}
		return null;
	}

	/**
	 * Returns the feature maps of a class that are saved.
	 *
	 * @param eClass a class
	 * @return its feature maps, often none
	 */
	public static List<EAttribute> getFeatureMaps(EClass eClass) {
		List<EAttribute> result = null;
		for (final EAttribute attribute : eClass.getEAllAttributes()) {
			if (FeatureMapUtil.isFeatureMap(attribute) && !attribute.isTransient() && !attribute.isDerived()) {
				if (result == null) {
					result = new ArrayList<EAttribute>();
				}
				result.add(attribute);
			}
		}
		return result == null ? Collections.<EAttribute> emptyList() : result;
	}

	/**
	 * Returns the references that an element can have values for: those of its class, and those of other classes that
	 * entries of its feature maps name.
	 *
	 * @param element an element
	 * @return the references
	 */
	public static Collection<EReference> getReferences(EObject element) {
		final EClass eClass = element.eClass();
		Set<EReference> result = null;
		for (final EAttribute map : getFeatureMaps(eClass)) {
			for (final FeatureMap.Entry entry : (FeatureMap) element.eGet(map)) {
				final EStructuralFeature feature = entry.getEStructuralFeature();
				if (feature instanceof EReference && eClass.getFeatureID(feature) == -1) {
					if (result == null) {
						result = new LinkedHashSet<EReference>(eClass.getEAllReferences());
					}
					result.add((EReference) feature);
				}
			}
		}
		return result == null ? eClass.getEAllReferences() : result;
	}

	/**
	 * Whether a feature is a map that stores its own entries.
	 *
	 * @param feature a feature
	 * @return whether the feature is a feature map
	 */
	public static boolean isFeatureMap(Object feature) {
		return feature instanceof EAttribute && FeatureMapUtil.isFeatureMap((EAttribute) feature);
	}

	/**
	 * Whether the values of a feature are saved, by itself or in a feature map.
	 *
	 * @param feature a feature
	 * @return whether its values are part of the saved state
	 */
	public static boolean isSaved(EStructuralFeature feature) {
		return !feature.isTransient() || getStore(feature) != null;
	}

	/**
	 * Whether an element is saved with its container, in a containment reference or in a feature map.
	 *
	 * @param element an element
	 * @return whether it is saved with its container; {@code true} if it has none
	 */
	public static boolean isSavedInContainer(EObject element) {
		final EStructuralFeature feature = element.eContainingFeature();
		if (feature == null || isSaved(feature)) {
			return true;
		}
		// a feature of another class can only be in a feature map
		return element.eContainer().eClass().getFeatureID(feature) == -1;
	}

	/**
	 * Whether an entry of a feature map contains its value.
	 *
	 * @param entry an entry
	 * @return whether the entry contains its value
	 */
	public static boolean isContainment(FeatureMap.Entry entry) {
		return entry.getEStructuralFeature() instanceof EReference
			&& ((EReference) entry.getEStructuralFeature()).isContainment();
	}

	/**
	 * Returns the entries that a notification about a feature map mentions.
	 *
	 * @param value the old or the new value of the notification
	 * @return the entries, none if the value holds none
	 */
	@SuppressWarnings("unchecked")
	public static List<FeatureMap.Entry> entriesIn(Object value) {
		if (value instanceof FeatureMap.Entry) {
			return Collections.singletonList((FeatureMap.Entry) value);
		}
		if (value instanceof List<?> && !((Collection<?>) value).isEmpty()
			&& ((List<?>) value).get(0) instanceof FeatureMap.Entry) {
			return (List<FeatureMap.Entry>) value;
		}
		return Collections.emptyList();
	}

	/**
	 * Names the feature of an entry, so that it can be found again for another element of the same class.
	 *
	 * @param owner the class of the element with the feature map
	 * @param feature the feature of an entry
	 * @return the name of the feature, with its class and package if it is not a feature of the owner
	 */
	public static String nameOf(EClass owner, EStructuralFeature feature) {
		if (owner.getFeatureID(feature) != -1) {
			return feature.getName();
		}
		final EClass containingClass = feature.getEContainingClass();
		if (containingClass == null || containingClass.getEPackage() == null) {
			throw new IllegalArgumentException("Feature " + feature.getName() + " belongs to no package"); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return containingClass.getEPackage().getNsURI() + '#' + containingClass.getName() + '/' + feature.getName();
	}

	/**
	 * Finds the feature of an entry by the name {@link #nameOf(EClass, EStructuralFeature)} gave it.
	 *
	 * @param owner the class of the element with the feature map
	 * @param name the name
	 * @return the feature, or {@code null} if there is none
	 */
	public static EStructuralFeature featureOf(EClass owner, String name) {
		final int hash = name.lastIndexOf('#');
		if (hash == -1) {
			return owner.getEStructuralFeature(name);
		}
		final int slash = name.indexOf('/', hash);
		EPackage ePackage = EPackage.Registry.INSTANCE.getEPackage(name.substring(0, hash));
		if (ePackage == null && owner.getEPackage() != null
			&& name.substring(0, hash).equals(owner.getEPackage().getNsURI())) {
			ePackage = owner.getEPackage();
		}
		if (ePackage == null || !(ePackage.getEClassifier(name.substring(hash + 1, slash)) instanceof EClass)) {
			return null;
		}
		return ((EClass) ePackage.getEClassifier(name.substring(hash + 1, slash)))
			.getEStructuralFeature(name.substring(slash + 1));
	}
}
