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
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESReplicaIndex;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;

/**
 * Finds the elements of one model of a replica by class and by the keys of the application's indexes. Like the model, it
 * is only changed while nobody reads.
 */
final class ReplicaIndexes {

	private final Map<EClass, Set<EObject>> byClass = new HashMap<EClass, Set<EObject>>();
	private final Map<ESReplicaIndex<?, ?>, Entries<?, ?>> byIndex = new IdentityHashMap<ESReplicaIndex<?, ?>, Entries<?, ?>>();

	/**
	 * @param indexes the application's indexes
	 */
	ReplicaIndexes(Collection<ESReplicaIndex<?, ?>> indexes) {
		for (final ESReplicaIndex<?, ?> index : indexes) {
			byIndex.put(index, entriesOf(index));
		}
	}

	private static <K, E extends EObject> Entries<K, E> entriesOf(ESReplicaIndex<K, E> index) {
		return new Entries<K, E>(index);
	}

	/**
	 * Adds an element, or brings its keys up to date.
	 *
	 * @param element the element
	 */
	void put(EObject element) {
		byClass.computeIfAbsent(element.eClass(), eClass -> new LinkedHashSet<EObject>()).add(element);
		for (final Entries<?, ?> entries : byIndex.values()) {
			entries.put(element);
		}
	}

	/**
	 * Removes an element, if it is there.
	 *
	 * @param element the element
	 */
	void remove(EObject element) {
		final Set<EObject> elements = byClass.get(element.eClass());
		if (elements != null && elements.remove(element) && elements.isEmpty()) {
			byClass.remove(element.eClass());
		}
		for (final Entries<?, ?> entries : byIndex.values()) {
			entries.remove(element);
		}
	}

	/**
	 * @param <T> the type of the elements
	 * @param type a Java class
	 * @return all its instances, in a set of their own
	 */
	<T extends EObject> Set<T> getInstances(Class<T> type) {
		final Set<T> result = new LinkedHashSet<T>();
		for (final Set<EObject> elements : byClass.values()) {
			// they all have the same Java class
			if (type.isInstance(elements.iterator().next())) {
				for (final EObject element : elements) {
					result.add(type.cast(element));
				}
			}
		}
		return result;
	}

	/**
	 * @param <K> the type of the keys
	 * @param <E> the type of the elements
	 * @param index one of the indexes
	 * @param key a key
	 * @return the elements with this key
	 */
	<K, E extends EObject> List<E> find(ESReplicaIndex<K, E> index, K key) {
		// put there with the same type
		@SuppressWarnings("unchecked")
		final Entries<K, E> entries = (Entries<K, E>) byIndex.get(index);
		if (entries == null) {
			throw new IllegalArgumentException("The replica was opened without this index"); //$NON-NLS-1$
		}
		return List.copyOf(entries.elements.getOrDefault(key, Set.of()));
	}

	/** The content of one index. */
	private static final class Entries<K, E extends EObject> {
		private final ESReplicaIndex<K, E> index;
		/** Most keys have one element, for which a set that can grow would take four times the memory. */
		private final Map<K, Set<E>> elements = new HashMap<K, Set<E>>();
		private final Map<EObject, Set<K>> keys = new IdentityHashMap<EObject, Set<K>>();
		private boolean failed;

		Entries(ESReplicaIndex<K, E> index) {
			this.index = index;
		}

		void put(EObject changed) {
			if (!index.getType().isInstance(changed)) {
				return;
			}
			final E element = index.getType().cast(changed);
			final Set<K> newKeys = keysOf(element);
			if (newKeys.equals(keys.get(element))) {
				return;
			}
			remove(element);
			if (newKeys.isEmpty()) {
				return;
			}
			keys.put(element, newKeys);
			for (final K key : newKeys) {
				elements.merge(key, Collections.singleton(element), Entries::union);
			}
		}

		private static <E> Set<E> union(Set<E> present, Set<E> added) {
			final Set<E> result = present instanceof LinkedHashSet ? present : new LinkedHashSet<E>(present);
			result.addAll(added);
			return result;
		}

		void remove(EObject element) {
			final Set<K> oldKeys = keys.remove(element);
			if (oldKeys == null) {
				return;
			}
			for (final K key : oldKeys) {
				final Set<E> same = elements.get(key);
				if (same.size() == 1) {
					elements.remove(key);
				} else {
					same.remove(element);
				}
			}
		}

		private Set<K> keysOf(E element) {
			try {
				return Set.copyOf(index.getKeys(element));
			} catch (final RuntimeException ex) {
				// SUPPRESS CHECKSTYLE IllegalCatch: code of the application, which must not stop the replica
				if (!failed) {
					failed = true;
					WorkspaceUtil.logException(MessageFormat.format(
						"An index of a replica failed for an element of class {0}, which can''t be found with it. Further failures of this index are not logged.", //$NON-NLS-1$
						element.eClass().getName()), ex);
				}
				return Set.of();
			}
		}
	}
}
