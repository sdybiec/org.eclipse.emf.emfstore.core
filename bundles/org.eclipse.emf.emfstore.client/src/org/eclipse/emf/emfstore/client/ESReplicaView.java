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

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.ToLongFunction;

import org.eclipse.emf.ecore.EObject;

/**
 * Something that an application shows from the model of a {@link ESReplica}, for example a page or the data for it. An
 * {@link ESReplicaViewCache} keeps the results.
 *
 * @param <P> the type of the parameter, which needs <code>equals</code> and <code>hashCode</code> and must not change. It
 *            has to contain all that the result depends on besides the model, such as the reader's role and language.
 * @param <V> the type of the result, which many threads use at once, so nobody may change it
 * @since 2.8
 */
public final class ESReplicaView<P, V> {

	/**
	 * Computes a view.
	 *
	 * @param <P> the type of the parameter
	 * @param <V> the type of the result
	 */
	@FunctionalInterface
	public interface Renderer<P, V> {

		/**
		 * Computes the view. What {@link ESReplica#read} demands of a reader applies here too: be quick, and return no
		 * elements of the model.
		 *
		 * @param model the model
		 * @param parameter the parameter
		 * @return the result, which can be <code>null</code>
		 */
		V render(ESReplicaModel model, P parameter);
	}

	private final String name;
	private final Renderer<P, V> renderer;
	private final Set<Class<? extends EObject>> types;
	private final ToLongFunction<? super V> size;

	private ESReplicaView(String name, Renderer<P, V> renderer, Set<Class<? extends EObject>> types,
		ToLongFunction<? super V> size) {
		this.name = Objects.requireNonNull(name);
		this.renderer = Objects.requireNonNull(renderer);
		this.types = types;
		this.size = size;
	}

	/**
	 * Creates a view that is computed again after each new version.
	 *
	 * @param <P> the type of the parameter
	 * @param <V> the type of the result
	 * @param name a name for messages
	 * @param renderer computes the view
	 * @return the view
	 */
	public static <P, V> ESReplicaView<P, V> of(String name, Renderer<P, V> renderer) {
		return new ESReplicaView<P, V>(name, renderer, Collections.emptySet(), null);
	}

	/**
	 * Limits what this view depends on, so that its results stay valid while only other elements change.
	 * <p>
	 * Name the classes of <b>all</b> elements that the view reads, also of those that it reaches through references and
	 * containers, and whose absence it notices. If one is missing, the cache can return old results. It notices the
	 * mistake only where the view asks the model itself, so test with
	 * {@link ESReplicaViewCache#setCheckResults(boolean)}.
	 * </p>
	 *
	 * @param classes the classes, which include their subclasses
	 * @return a view with the same name that depends only on these
	 */
	@SafeVarargs
	public final ESReplicaView<P, V> dependingOn(Class<? extends EObject>... classes) {
		if (classes.length == 0) {
			throw new IllegalArgumentException("A view depends on at least one class"); //$NON-NLS-1$
		}
		return new ESReplicaView<P, V>(name, renderer,
			Collections.unmodifiableSet(new LinkedHashSet<Class<? extends EObject>>(Arrays.asList(classes))), size);
	}

	/**
	 * Tells how much memory a result takes. This is needed unless the results are strings or byte arrays.
	 *
	 * @param bytes returns the approximate size of a result in bytes
	 * @return a view with the same name that has this size
	 */
	public ESReplicaView<P, V> withSize(ToLongFunction<? super V> bytes) {
		return new ESReplicaView<P, V>(name, renderer, types, Objects.requireNonNull(bytes));
	}

	/**
	 * @return the name
	 */
	public String getName() {
		return name;
	}

	/**
	 * @return what computes the view
	 */
	public Renderer<P, V> getRenderer() {
		return renderer;
	}

	/**
	 * @return the classes that this view depends on, or an empty set if it depends on the whole model
	 */
	public Set<Class<? extends EObject>> getTypes() {
		return types;
	}

	/**
	 * @return the function for the size of a result, or <code>null</code>
	 */
	public ToLongFunction<? super V> getSize() {
		return size;
	}

	@Override
	public String toString() {
		return name;
	}
}
