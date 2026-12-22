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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeature;

/**
 * Maps a metamodel's features to {@link SlotFeature}s. Features that are not saved have none, and neither has the end
 * of a two-way reference whose other end has the slots.
 */
final class SlotFeatures {

	/** A feature of a class and its slot feature. */
	record Entry(SlotFeature slotFeature, EStructuralFeature feature) {
	}

	private final Map<EClass, List<Entry>> entries = new HashMap<EClass, List<Entry>>();
	private final Map<EStructuralFeature, SlotFeature> slotFeatures = new HashMap<EStructuralFeature, SlotFeature>();
	private final Map<SlotFeature, EStructuralFeature> features = new HashMap<SlotFeature, EStructuralFeature>();
	private final Map<EClass, List<SlotFeature>> byClass = new HashMap<EClass, List<SlotFeature>>();
	private final Map<String, EStructuralFeature> names = new HashMap<String, EStructuralFeature>();
	private final Map<EClass, List<EStructuralFeature>> unsupported = //
		new HashMap<EClass, List<EStructuralFeature>>();

	/**
	 * @param eClass a class
	 * @return its features that the merge does not support: feature maps, and references that may have duplicates
	 */
	List<EStructuralFeature> unsupported(EClass eClass) {
		List<EStructuralFeature> result = unsupported.get(eClass);
		if (result == null) {
			result = new ArrayList<EStructuralFeature>();
			for (final EStructuralFeature feature : eClass.getEAllStructuralFeatures()) {
				if (isSaved(feature) && !isSupported(feature)) {
					result.add(feature);
				}
			}
			unsupported.put(eClass, result);
		}
		return result;
	}

	private static boolean isSupported(EStructuralFeature feature) {
		return feature instanceof EAttribute ? !FeatureMapUtil.isFeatureMap(feature)
			: !feature.isMany() || feature.isUnique();
	}

	/**
	 * @param eClass a class
	 * @return its features with slots
	 */
	List<SlotFeature> of(EClass eClass) {
		List<SlotFeature> result = byClass.get(eClass);
		if (result == null) {
			result = new ArrayList<SlotFeature>();
			for (final EStructuralFeature feature : eClass.getEAllStructuralFeatures()) {
				final SlotFeature slotFeature = of(feature);
				if (slotFeature != null) {
					result.add(slotFeature);
				}
			}
			byClass.put(eClass, result);
		}
		return result;
	}

	/**
	 * @param eClass a class
	 * @return its features with slots, each with its slot feature
	 */
	List<Entry> entries(EClass eClass) {
		List<Entry> result = entries.get(eClass);
		if (result == null) {
			result = new ArrayList<Entry>();
			for (final SlotFeature slotFeature : of(eClass)) {
				result.add(new Entry(slotFeature, feature(slotFeature)));
			}
			entries.put(eClass, result);
		}
		return result;
	}

	/**
	 * @param feature a feature
	 * @return its slot feature, or {@code null} if it has none
	 */
	SlotFeature of(EStructuralFeature feature) {
		if (!slotFeatures.containsKey(feature)) {
			final SlotFeature slotFeature = isSaved(feature) && isSupported(feature) ? create(feature) : null;
			slotFeatures.put(feature, slotFeature);
			if (slotFeature != null) {
				features.put(slotFeature, feature);
			}
		}
		return slotFeatures.get(feature);
	}

	/**
	 * @param slotFeature a slot feature from this object
	 * @return the feature it stands for
	 */
	EStructuralFeature feature(SlotFeature slotFeature) {
		return features.get(slotFeature);
	}

	/**
	 * @param reference a reference that is no containment and has no slot feature with members or a value
	 * @return the opposite that has the slots, or {@code null}
	 */
	SlotFeature primaryOpposite(EReference reference) {
		final EReference opposite = savedOpposite(reference);
		return opposite == null || isPrimary(reference, opposite) ? null : of(opposite);
	}

	private static boolean isSaved(EStructuralFeature feature) {
		return !feature.isTransient() && !feature.isDerived() && feature.isChangeable()
			&& !(feature instanceof EReference && ((EReference) feature).isContainer());
	}

	private static EReference savedOpposite(EReference reference) {
		final EReference opposite = reference.getEOpposite();
		return opposite != null && isSaved(opposite) && isSupported(opposite) ? opposite : null;
	}

	private SlotFeature create(EStructuralFeature feature) {
		final String name = name(feature);
		if (feature instanceof EAttribute) {
			return !feature.isMany() ? SlotFeature.attribute(name)
				: feature.isUnique() ? SlotFeature.attributes(name) : SlotFeature.list(name);
		}
		final EReference reference = (EReference) feature;
		if (reference.isContainment()) {
			return reference.isMany() ? SlotFeature.containsMany(name) : SlotFeature.containsOne(name);
		}
		final EReference opposite = savedOpposite(reference);
		if (opposite != null && !isPrimary(reference, opposite)) {
			return reference.isMany() ? SlotFeature.oppositeMany(name, name(opposite)) : null;
		}
		if (reference.isMany()) {
			return SlotFeature.references(name);
		}
		return reference.getEOpposite() != null && !reference.getEOpposite().isMany()
			? SlotFeature.exclusiveReference(name)
			: SlotFeature.reference(name);
	}

	/** Whether the first end of a two-way reference has the slots: the single-valued end, else the first by name. */
	private boolean isPrimary(EReference reference, EReference opposite) {
		if (reference.isMany() != opposite.isMany()) {
			return !reference.isMany();
		}
		// a reference may be its own opposite
		return name(reference).compareTo(name(opposite)) <= 0;
	}

	private String name(EStructuralFeature feature) {
		final EClass eClass = feature.getEContainingClass();
		final String shortName = eClass.getName() + "." + feature.getName(); //$NON-NLS-1$
		final EStructuralFeature other = names.get(shortName);
		if (other == null) {
			names.put(shortName, feature);
			return shortName;
		}
		return other == feature ? shortName : eClass.getEPackage().getNsURI() + "#" + shortName; //$NON-NLS-1$
	}
}
