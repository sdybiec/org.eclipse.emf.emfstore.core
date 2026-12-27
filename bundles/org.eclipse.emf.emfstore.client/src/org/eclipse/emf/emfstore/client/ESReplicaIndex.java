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
package org.eclipse.emf.emfstore.client;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.function.Function;

import org.eclipse.emf.ecore.EObject;

/**
 * Finds elements of a {@link ESReplica} by a key, such as an article number, without searching the whole model. Pass it to
 * {@link ESReplicaOptions#addIndex(ESReplicaIndex)} and use it with {@link ESReplicaModel#find(ESReplicaIndex, Object)}.
 * <p>
 * The replica keeps the index up to date by computing the keys of the elements that changed. So <b>a key must depend only
 * on the attributes and references of the element itself</b>, not on attributes of other elements, not even of its
 * container or its content. Keys need {@code equals} and {@code hashCode}, and must not change.
 * </p>
 *
 * @param <K> the type of the keys
 * @param <E> the type of the elements
 *
 * @since 2.8
 */
public final class ESReplicaIndex<K, E extends EObject> {

	private final Class<E> type;
	private final Function<? super E, ? extends Collection<? extends K>> keys;

	private ESReplicaIndex(Class<E> type, Function<? super E, ? extends Collection<? extends K>> keys) {
		this.type = Objects.requireNonNull(type);
		this.keys = Objects.requireNonNull(keys);
	}

	/**
	 * Creates an index with one key per element. Several elements can have the same key.
	 *
	 * @param <K> the type of the keys
	 * @param <E> the type of the elements
	 * @param type the class of the elements, including its subclasses
	 * @param key returns the key of an element, or <code>null</code> to leave it out
	 * @return the index
	 */
	public static <K, E extends EObject> ESReplicaIndex<K, E> of(Class<E> type,
		Function<? super E, ? extends K> key) {
		Objects.requireNonNull(key);
		return new ESReplicaIndex<K, E>(type, element -> {
			final K value = key.apply(element);
			return value == null ? Collections.emptySet() : Collections.singleton(value);
		});
	}

	/**
	 * Creates an index with any number of keys per element.
	 *
	 * @param <K> the type of the keys
	 * @param <E> the type of the elements
	 * @param type the class of the elements, including its subclasses
	 * @param keys returns the keys of an element, none of them <code>null</code>
	 * @return the index
	 */
	public static <K, E extends EObject> ESReplicaIndex<K, E> ofMany(Class<E> type,
		Function<? super E, ? extends Collection<? extends K>> keys) {
		return new ESReplicaIndex<K, E>(type, keys);
	}

	/**
	 * @return the class of the elements
	 */
	public Class<E> getType() {
		return type;
	}

	/**
	 * @param element an element
	 * @return its keys
	 */
	public Collection<? extends K> getKeys(E element) {
		return keys.apply(element);
	}
}
