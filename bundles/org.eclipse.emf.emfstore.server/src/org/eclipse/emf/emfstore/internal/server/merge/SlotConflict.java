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

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Changes of both sides that are decided together, for one of the sides.
 *
 * @param mine the slots this client changed
 * @param theirs the slots the server's version changed
 * @param winner the side whose changes are kept, or {@code null} while it is being decided
 */
public record SlotConflict(Set<Slot> mine, Set<Slot> theirs, Side winner) {

	/** The two sides of a merge. */
	public enum Side {
		/** This client's changes. */
		MINE,
		/** The server's changes. */
		THEIRS;

		/** @return the other side */
		public Side other() {
			return this == MINE ? THEIRS : MINE;
		}
	}

	/** @return the ids of the elements decided together */
	public Set<String> elements() {
		final Set<String> elements = new LinkedHashSet<String>();
		for (final Slot slot : mine) {
			elements.add(slot.element());
		}
		for (final Slot slot : theirs) {
			elements.add(slot.element());
		}
		// the order of the top-level elements belongs to no element
		elements.remove(null);
		return elements;
	}
}
