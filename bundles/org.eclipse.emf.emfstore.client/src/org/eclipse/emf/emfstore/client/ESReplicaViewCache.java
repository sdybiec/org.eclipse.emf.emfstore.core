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

/**
 * Keeps the results of {@link ESReplicaView views} until the model changes, see {@link ESReplica#createViewCache(long)}.
 * All methods can be called by any number of threads.
 * <p>
 * If many readers ask for the same view at once, it is computed once. {@link ESReplicaViewCacheOptions} tell which results
 * are dropped, and when.
 * </p>
 *
 * @since 2.8
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESReplicaViewCache {

	/**
	 * Returns a view as it is in the version that the replica has now. If a reader of the replica or another view calls
	 * this, the result fits the version that it reads.
	 * <p>
	 * Call it outside {@link ESReplica#read} if you can. Within a read, it doesn't wait for another thread that computes
	 * the same view, so many readers can compute it at the same time.
	 * </p>
	 * <p>
	 * A cached result is returned without waiting, even during an update.
	 * </p>
	 *
	 * @param <P> the type of the parameter
	 * @param <V> the type of the result
	 * @param view the view. Use the same object each time: another one has its own results.
	 * @param parameter the parameter, which can be <code>null</code>
	 * @return the result. Other threads use it too, so it must not be changed.
	 * @throws IllegalStateException if the replica has no usable model, see {@link ESReplica#read}; if the view asks the
	 *             model for elements that it doesn't {@link ESReplicaView#dependingOn(Class...) depend on}; or if its size
	 *             isn't known
	 */
	<P, V> V get(ESReplicaView<P, V> view, P parameter);

	/**
	 * For tests: computes each view even if there is a cached result, and compares the two. This finds views that depend
	 * on more than they say, and results that somebody changed.
	 *
	 * @param check whether {@link #get} throws an {@link IllegalStateException} if a cached result is wrong. Results need
	 *            an <code>equals</code> method for this, or are arrays. <code>false</code> by default.
	 */
	void setCheckResults(boolean check);

	/** Forgets all results. */
	void clear();

	/**
	 * @return how many calls of {@link #get} returned a result that was there, or that another thread was computing
	 */
	long getHits();

	/**
	 * @return how many calls of {@link #get} computed the result
	 */
	long getMisses();

	/**
	 * @return how many results are kept, including those that are out of date and were not asked for since
	 */
	int getEntries();

	/**
	 * @return the approximate memory that the results take, in bytes. Results of unknown size, which only a cache without
	 *         a limit in bytes accepts, count little.
	 */
	long getBytes();

	/**
	 * @return how many results were dropped because of the {@link ESReplicaViewCacheOptions options}. Many of them in a
	 *         short time mean that the limit is too low.
	 * @since 2.11
	 */
	long getEvictions();
}
