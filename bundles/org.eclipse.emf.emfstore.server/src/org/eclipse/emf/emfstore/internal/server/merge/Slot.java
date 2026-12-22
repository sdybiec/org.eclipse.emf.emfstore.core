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
 * One property of one element: the unit in which the slot merge compares and decides.
 *
 * @param kind the kind of property
 * @param element the id of the element, or {@code null} for the order of the project's top-level elements
 * @param feature the feature; {@code null} for {@link Kind#EXISTENCE}, {@link Kind#PLACE} and the top-level order
 * @param member for {@link Kind#MEMBER}, the member; else {@code null}
 */
public record Slot(Kind kind, String element, SlotFeature feature, Object member) {

	/** The kinds of slot. */
	public enum Kind {
		/** Whether the element exists. */
		EXISTENCE,
		/** The element's container and containing feature. */
		PLACE,
		/** The value of a feature that is one slot. */
		VALUE,
		/** Whether a multi-valued feature has a member. */
		MEMBER,
		/** The order of a multi-valued feature's members. */
		ORDER
	}

	/**
	 * @param element an element's id
	 * @return the slot for whether it exists
	 */
	public static Slot existence(String element) {
		return new Slot(Kind.EXISTENCE, element, null, null);
	}

	/**
	 * @param element an element's id
	 * @return the slot for its container
	 */
	public static Slot place(String element) {
		return new Slot(Kind.PLACE, element, null, null);
	}

	/**
	 * @param element an element's id
	 * @param feature a feature whose value is one slot
	 * @return the slot for the value
	 */
	public static Slot value(String element, SlotFeature feature) {
		return new Slot(Kind.VALUE, element, feature, null);
	}

	/**
	 * @param element an element's id
	 * @param feature a multi-valued feature
	 * @param member a possible member
	 * @return the slot for whether the feature has the member
	 */
	public static Slot member(String element, SlotFeature feature, Object member) {
		return new Slot(Kind.MEMBER, element, feature, member);
	}

	/**
	 * @param element an element's id, or {@code null} for the top-level elements
	 * @param feature a multi-valued feature, or {@code null} for the top-level elements
	 * @return the slot for the order
	 */
	public static Slot order(String element, SlotFeature feature) {
		return new Slot(Kind.ORDER, element, feature, null);
	}
}
