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

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

/**
 * Remembers when elements of each class changed last. The time is counted in states: each new version of the model, and
 * each time that it is loaded again, is a new one. Unlike the numbers of versions, it never goes back.
 */
final class ReplicaChanges {

	/** What was known at one time. It never changes. */
	record Snapshot(long state, long replaced, Map<EClass, Long> changed) {

		/**
		 * @param types the classes that something depends on, or an empty set if it depends on the whole model
		 * @return the state in which elements of these classes changed last
		 */
		long lastChange(Set<Class<? extends EObject>> types) {
			if (types.isEmpty()) {
				return state;
			}
			long last = replaced;
			for (final Map.Entry<EClass, Long> entry : changed.entrySet()) {
				if (entry.getValue() > last && isAny(entry.getKey().getInstanceClass(), types)) {
					last = entry.getValue();
				}
			}
			return last;
		}

		private static boolean isAny(Class<?> changed, Set<Class<? extends EObject>> types) {
			if (changed == null) {
				// a dynamic model, whose elements all have the same Java class
				return true;
			}
			for (final Class<?> type : types) {
				// the second case is an implementation class instead of the interface
				if (type.isAssignableFrom(changed) || changed.isAssignableFrom(type)) {
					return true;
				}
			}
			return false;
		}
	}

	private volatile Snapshot current = new Snapshot(0, 0, Map.of());

	Snapshot get() {
		return current;
	}

	/**
	 * Has to be called before readers can see the new state. Only one thread at a time may do so.
	 *
	 * @param types the classes of the changed elements
	 * @return the new state
	 */
	long changed(Collection<EClass> types) {
		final Snapshot old = current;
		final long state = old.state + 1;
		final Map<EClass, Long> changed = new HashMap<EClass, Long>(old.changed);
		for (final EClass type : types) {
			changed.put(type, state);
		}
		current = new Snapshot(state, old.replaced, changed);
		return state;
	}

	/**
	 * Like {@link #changed}, after the whole model was replaced.
	 *
	 * @return the new state
	 */
	long replaced() {
		final long state = current.state + 1;
		current = new Snapshot(state, state, Map.of());
		return state;
	}
}
