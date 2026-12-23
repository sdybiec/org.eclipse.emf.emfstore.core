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
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A version of a model as slot values: which elements exist, where they are, and the values of their features.
 * Immutable.
 */
public final class SlotState {

	/** An element's container and containing feature. */
	public record Place(String container, SlotFeature feature) {
		/** The project's top level. */
		public static final Place ROOT = new Place(null, null);

		@Override
		public String toString() {
			return container == null ? "root" : container + "." + feature; //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/** An element's place and feature values. A feature without a value, or with an empty list, is left out. */
	record Element(Place place, Map<SlotFeature, Object> values, Map<SlotFeature, List<Object>> lists) {

		List<Object> list(SlotFeature feature) {
			final List<Object> list = lists.get(feature);
			return list == null ? Collections.<Object> emptyList() : Collections.unmodifiableList(list);
		}

		@Override
		public String toString() {
			return place + " " + values + " " + lists; //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	private final Map<String, Element> elements;
	private final List<Object> roots;

	private SlotState(Map<String, Element> elements, List<Object> roots) {
		this.elements = elements;
		this.roots = roots;
	}

	/** @return the ids of all elements */
	public Set<String> elements() {
		return Collections.unmodifiableSet(elements.keySet());
	}

	/** @return the ids of the top-level elements, in order */
	public List<Object> roots() {
		return roots;
	}

	/**
	 * @param id an element's id
	 * @return whether it exists
	 */
	public boolean exists(Object id) {
		return elements.containsKey(id);
	}

	/**
	 * @param id the id of an element that exists
	 * @return its place
	 */
	public Place place(String id) {
		return elements.get(id).place();
	}

	/**
	 * @param id the id of an element that exists
	 * @param feature a single-valued feature that is not a containment
	 * @return its value, or {@code null}
	 */
	public Object value(String id, SlotFeature feature) {
		return elements.get(id).values().get(feature);
	}

	/**
	 * @param id the id of an element that exists
	 * @param feature a multi-valued feature
	 * @return its members, in order
	 */
	public List<Object> list(String id, SlotFeature feature) {
		return elements.get(id).list(feature);
	}

	/**
	 * @param id the id of an element that exists
	 * @return the features it has a value or members for, other than containments with room for one element
	 */
	public Set<SlotFeature> features(String id) {
		final Element element = elements.get(id);
		final Set<SlotFeature> features = new LinkedHashSet<SlotFeature>(element.values().keySet());
		features.addAll(element.lists().keySet());
		return features;
	}

	/**
	 * @param id an element's id
	 * @param other another version
	 * @return whether both versions have the element, in the same place and with the same values
	 */
	public boolean isSame(String id, SlotState other) {
		final Element element = elements.get(id);
		return element != null && element.equals(other.elements.get(id));
	}

	/**
	 * Describes the first difference to another version. The order of the top-level elements is left out: EMFStore
	 * does not record it.
	 *
	 * @param other another version
	 * @return the difference, or {@code null} if there is none
	 */
	public String differenceTo(SlotState other) {
		for (final Map.Entry<String, Element> entry : elements.entrySet()) {
			final Element element = other.elements.get(entry.getKey());
			if (!entry.getValue().equals(element)) {
				return entry.getKey() + " is " + entry.getValue() + " but not " + element; //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		for (final String id : other.elements.keySet()) {
			if (!elements.containsKey(id)) {
				return id + " is missing"; //$NON-NLS-1$
			}
		}
		return null;
	}

	Element element(String id) {
		return elements.get(id);
	}

	/**
	 * Shares the data of the elements that are the same in another version, which saves memory and makes the versions
	 * faster to compare.
	 *
	 * @param other another version
	 * @return this version
	 */
	public SlotState sharedWith(SlotState other) {
		final Map<String, Element> shared = new LinkedHashMap<String, Element>(elements.size() * 2);
		for (final Map.Entry<String, Element> entry : elements.entrySet()) {
			final Element element = other.elements.get(entry.getKey());
			shared.put(entry.getKey(), entry.getValue().equals(element) ? element : entry.getValue());
		}
		return new SlotState(shared, roots);
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof SlotState && elements.equals(((SlotState) other).elements)
			&& roots.equals(((SlotState) other).roots);
	}

	@Override
	public int hashCode() {
		return elements.hashCode();
	}

	@Override
	public String toString() {
		return "roots " + roots + ", elements " + elements; //$NON-NLS-1$ //$NON-NLS-2$
	}

	/** Builds a {@link SlotState}. */
	public static final class Builder {

		private final Map<String, Element> elements = new LinkedHashMap<String, Element>();
		private final List<Object> roots = new ArrayList<Object>();

		/**
		 * Adds an element at the top level, after those added before.
		 *
		 * @param id the element's id
		 * @return this
		 */
		public Builder root(String id) {
			place(id, Place.ROOT);
			roots.add(id);
			return this;
		}

		/**
		 * Adds an element inside another one, after those added there before.
		 *
		 * @param id the element's id
		 * @param container the id of its container, which has been added
		 * @param feature the containing feature
		 * @return this
		 */
		public Builder contained(String id, String container, SlotFeature feature) {
			place(id, new Place(container, feature));
			if (feature.kind() == SlotFeature.Kind.CONTAINS_MANY) {
				final Map<SlotFeature, List<Object>> lists = elements.get(container).lists();
				final SlotFeature list = feature.map() == null ? feature : feature.map();
				List<Object> siblings = lists.get(list);
				if (siblings == null) {
					siblings = new ArrayList<Object>();
					lists.put(list, siblings);
				}
				siblings.add(feature.map() == null ? id : new SlotFeature.Entry(feature, id, 0));
			}
			return this;
		}

		/**
		 * Sets a single value.
		 *
		 * @param id the id of an element that has been added
		 * @param feature a single-valued feature that is not a containment
		 * @param value the value, or {@code null}
		 * @return this
		 */
		public Builder value(String id, SlotFeature feature, Object value) {
			if (value == null) {
				elements.get(id).values().remove(feature);
			} else {
				elements.get(id).values().put(feature, value);
			}
			return this;
		}

		/**
		 * Sets the members of a multi-valued feature. For a containment this only sets the order: the members must be
		 * the elements placed there.
		 *
		 * @param id the id of an element that has been added
		 * @param feature a multi-valued feature
		 * @param members the members, in order
		 * @return this
		 */
		public Builder list(String id, SlotFeature feature, Collection<?> members) {
			if (members.isEmpty()) {
				elements.get(id).lists().remove(feature);
			} else {
				elements.get(id).lists().put(feature, new ArrayList<Object>(members));
			}
			return this;
		}

		/** Adds an element without adding it to its container's list. */
		Builder place(String id, Place place) {
			elements.put(id, new Element(place, new LinkedHashMap<SlotFeature, Object>(),
				new LinkedHashMap<SlotFeature, List<Object>>()));
			return this;
		}

		/** Adds an element as it is in another version. */
		Builder element(String id, Element element) {
			elements.put(id, element);
			return this;
		}

		Builder roots(Collection<?> members) {
			roots.clear();
			roots.addAll(members);
			return this;
		}

		/** @return the state; this builder must not be used afterwards */
		public SlotState build() {
			return new SlotState(elements, Collections.unmodifiableList(roots));
		}
	}
}
