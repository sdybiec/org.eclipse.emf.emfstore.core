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
package org.eclipse.emf.emfstore.internal.server.merge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;

/**
 * Maps a metamodel's features to {@link SlotFeature}s. Features that are not saved have none, and neither has the end
 * of a two-way reference whose other end has the slots.
 */
public final class SlotFeatures {

	/**
	 * The source of an annotation on a containment reference with many values. Its detail {@link #KEEP_CONTENTS}, set to
	 * {@code true}, makes the contents stay if one side deletes their container and the other changes or moves it.
	 */
	public static final String ANNOTATION = "http://eclipse.org/emf/emfstore/merge"; //$NON-NLS-1$

	/** See {@link #ANNOTATION}. */
	public static final String KEEP_CONTENTS = "keepContents"; //$NON-NLS-1$

	/** A feature of a class and its slot feature. */
	public record Entry(SlotFeature slotFeature, EStructuralFeature feature) {
	}

	private final Map<EClass, List<Entry>> entries = new HashMap<EClass, List<Entry>>();
	private final Map<EStructuralFeature, SlotFeature> slotFeatures = new HashMap<EStructuralFeature, SlotFeature>();
	private final Map<SlotFeature, EStructuralFeature> features = new HashMap<SlotFeature, EStructuralFeature>();
	private final Map<SlotFeature, Map<EStructuralFeature, SlotFeature>> entryFeatures = //
		new HashMap<SlotFeature, Map<EStructuralFeature, SlotFeature>>();
	private final Map<SlotFeature.Entry, Integer> lastOccurrences = new HashMap<SlotFeature.Entry, Integer>();
	private final Map<EClass, List<SlotFeature>> byClass = new HashMap<EClass, List<SlotFeature>>();
	private final Map<String, EStructuralFeature> names = new HashMap<String, EStructuralFeature>();
	private final Map<EClass, List<EStructuralFeature>> unsupported = //
		new HashMap<EClass, List<EStructuralFeature>>();

	/**
	 * @param eClass a class
	 * @return its features that the merge does not support: feature maps, and references that may have duplicates
	 */
	public List<EStructuralFeature> unsupported(EClass eClass) {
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
		return feature instanceof EAttribute || !feature.isMany() || feature.isUnique();
	}

	/**
	 * @param eClass a class
	 * @return its features with slots
	 */
	public List<SlotFeature> of(EClass eClass) {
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
	public List<Entry> entries(EClass eClass) {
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
	public SlotFeature of(EStructuralFeature feature) {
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
	public EStructuralFeature feature(SlotFeature slotFeature) {
		return features.get(slotFeature);
	}

	/**
	 * @param reference a reference that is no containment and has no slot feature with members or a value
	 * @return the opposite that has the slots, or {@code null}
	 */
	public SlotFeature primaryOpposite(EReference reference) {
		final EReference opposite = savedOpposite(reference);
		return opposite == null || isPrimary(reference, opposite) ? null : of(opposite);
	}

	private static boolean isSaved(EStructuralFeature feature) {
		return !feature.isTransient() && !feature.isDerived() && feature.isChangeable()
			&& !(feature instanceof EReference && ((EReference) feature).isContainer());
	}

	/**
	 * Finds the feature of an entry of a feature map.
	 *
	 * @param map the feature map
	 * @param feature the feature the entry is for
	 * @return the feature within the map
	 */
	public SlotFeature entry(SlotFeature map, EStructuralFeature feature) {
		Map<EStructuralFeature, SlotFeature> ofMap = entryFeatures.get(map);
		if (ofMap == null) {
			ofMap = new HashMap<EStructuralFeature, SlotFeature>();
			entryFeatures.put(map, ofMap);
		}
		SlotFeature result = ofMap.get(feature);
		if (result == null) {
			result = SlotFeature.entry(name(feature), feature instanceof EReference,
				feature instanceof EReference && ((EReference) feature).isContainment(), map);
			ofMap.put(feature, result);
			features.put(result, feature);
		}
		return result;
	}

	/**
	 * Whether an entry of a feature map can be merged on its own. One that the map can only have once, or that has
	 * another end elsewhere, cannot.
	 */
	public static boolean isSupportedEntry(EObject owner, EStructuralFeature feature) {
		if (!FeatureMapUtil.isMany(owner, feature)) {
			return false;
		}
		final EReference opposite = feature instanceof EReference ? ((EReference) feature).getEOpposite() : null;
		return opposite == null || opposite.isContainer();
	}

	/**
	 * Lists the entries of a feature map, numbering the equal ones.
	 *
	 * @param owner the element with the map
	 * @param map the feature map
	 * @param slotFeature the map
	 * @param toValue turns the content of an entry into the value to compare
	 * @return the entries, in order
	 */
	public List<Object> mapEntries(EObject owner, EStructuralFeature map, SlotFeature slotFeature,
		BiFunction<EStructuralFeature, Object, Object> toValue) {
		final List<Object> result = new ArrayList<Object>();
		final Map<SlotFeature.Entry, Integer> numbers = new HashMap<SlotFeature.Entry, Integer>();
		for (final FeatureMap.Entry entry : (FeatureMap) owner.eGet(map)) {
			final EStructuralFeature feature = entry.getEStructuralFeature();
			final SlotFeature.Entry first = new SlotFeature.Entry(entry(slotFeature, feature),
				toValue.apply(feature, entry.getValue()), 0);
			final int number = numbers.containsKey(first) ? numbers.get(first).intValue() + 1 : 0;
			numbers.put(first, Integer.valueOf(number));
			result.add(new SlotFeature.Entry(first.feature(), first.value(), number));
			if (number > 0 && number > lastOccurrence(first)) {
				lastOccurrences.put(first, Integer.valueOf(number));
			}
		}
		return result;
	}

	/**
	 * Returns the highest number any map gives to entries that are equal to one.
	 *
	 * @param first an entry with number 0
	 * @return the number
	 */
	public int lastOccurrence(SlotFeature.Entry first) {
		final Integer last = lastOccurrences.get(first);
		return last == null ? 0 : last.intValue();
	}

	private static EReference savedOpposite(EReference reference) {
		final EReference opposite = reference.getEOpposite();
		return opposite != null && isSaved(opposite) && isSupported(opposite) ? opposite : null;
	}

	private SlotFeature create(EStructuralFeature feature) {
		final String name = name(feature);
		if (FeatureMapUtil.isFeatureMap(feature)) {
			return SlotFeature.entries(name);
		}
		if (feature instanceof EAttribute) {
			return !feature.isMany() ? SlotFeature.attribute(name)
				: feature.isUnique() ? SlotFeature.attributes(name) : SlotFeature.list(name);
		}
		final EReference reference = (EReference) feature;
		if (reference.isContainment()) {
			return reference.isMany()
				? keepsContents(reference) ? SlotFeature.keepsMany(name) : SlotFeature.containsMany(name)
				: reference.isRequired() ? SlotFeature.containsRequired(name) : SlotFeature.containsOne(name);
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

	private static boolean keepsContents(EReference reference) {
		return Boolean.parseBoolean(EcoreUtil.getAnnotation(reference, ANNOTATION, KEEP_CONTENTS));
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
