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

/**
 * A feature as the slot merge sees it: how its value splits into slots.
 *
 * @param name a name that is unique among the features of a model, such as {@code Class.feature}
 * @param kind how the value splits into slots
 * @param reference whether the values are ids of elements
 * @param exclusive whether at most one element may have a given value, as for a one-to-one opposite reference
 * @param opposite for {@link Kind#OPPOSITE_MANY}, the name of the feature that holds the references; else {@code null}
 */
public record SlotFeature(String name, Kind kind, boolean reference, boolean exclusive, String opposite) {

	/** How a feature's value splits into slots. */
	public enum Kind {
		/** One value, one slot. */
		VALUE,
		/** A list without duplicates: one slot per member and one for the order. */
		MEMBERS,
		/** A list that may have duplicates: one slot for the whole list. */
		LIST,
		/** Holds at most one contained element; the contained element's place is the slot. */
		CONTAINS_ONE,
		/** Holds contained elements; their places are the slots, and there is one for the order. */
		CONTAINS_MANY,
		/** The other end of a reference; that reference has the slots, and there is one here for the order. */
		OPPOSITE_MANY
	}

	/**
	 * @param name the feature's name
	 * @return a single-valued attribute
	 */
	public static SlotFeature attribute(String name) {
		return new SlotFeature(name, Kind.VALUE, false, false, null);
	}

	/**
	 * @param name the feature's name
	 * @return a single-valued reference that is not a containment
	 */
	public static SlotFeature reference(String name) {
		return new SlotFeature(name, Kind.VALUE, true, false, null);
	}

	/**
	 * @param name the feature's name
	 * @return the primary side of a one-to-one reference
	 */
	public static SlotFeature exclusiveReference(String name) {
		return new SlotFeature(name, Kind.VALUE, true, true, null);
	}

	/**
	 * @param name the feature's name
	 * @return a multi-valued unique attribute, or a feature map with its entries as members
	 */
	public static SlotFeature attributes(String name) {
		return new SlotFeature(name, Kind.MEMBERS, false, false, null);
	}

	/**
	 * @param name the feature's name
	 * @return a multi-valued reference that is not a containment
	 */
	public static SlotFeature references(String name) {
		return new SlotFeature(name, Kind.MEMBERS, true, false, null);
	}

	/**
	 * @param name the feature's name
	 * @return a multi-valued attribute that may have duplicates
	 */
	public static SlotFeature list(String name) {
		return new SlotFeature(name, Kind.LIST, false, false, null);
	}

	/**
	 * @param name the feature's name
	 * @return a containment with room for one element
	 */
	public static SlotFeature containsOne(String name) {
		return new SlotFeature(name, Kind.CONTAINS_ONE, true, false, null);
	}

	/**
	 * @param name the feature's name
	 * @return a containment with room for many elements
	 */
	public static SlotFeature containsMany(String name) {
		return new SlotFeature(name, Kind.CONTAINS_MANY, true, false, null);
	}

	/**
	 * @param name the feature's name
	 * @param opposite the name of the opposite feature, which holds the references
	 * @return the multi-valued other end of a reference
	 */
	public static SlotFeature oppositeMany(String name, String opposite) {
		return new SlotFeature(name, Kind.OPPOSITE_MANY, true, false, opposite);
	}

	@Override
	public String toString() {
		return name;
	}
}
