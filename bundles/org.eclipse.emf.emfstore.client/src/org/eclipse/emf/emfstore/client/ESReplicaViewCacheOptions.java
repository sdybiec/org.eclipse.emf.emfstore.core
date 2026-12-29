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

import java.time.Duration;

/**
 * Options for {@link ESReplica#createViewCache(ESReplicaViewCacheOptions)}: which results the cache drops, and when. Set at
 * least one of them. They can be combined, except for the two limits.
 * <p>
 * None of them is needed for right results: the cache never returns one that is out of date.
 * </p>
 *
 * @since 2.11
 */
public final class ESReplicaViewCacheOptions {

	private Long maxBytes;
	private Long maxEntries;
	private Duration expireAfterAccess;
	private Duration expireAfterWrite;
	private boolean softValues;

	/**
	 * @return how much memory the results may take, in bytes, or <code>null</code> for no such limit
	 */
	public Long getMaxBytes() {
		return maxBytes;
	}

	/**
	 * Limits the memory. When the limit is reached, the results that were not used for the longest time go first. The size
	 * of each result has to be known, see {@link ESReplicaView#withSize}. Can't be combined with
	 * {@link #setMaxEntries(long)}.
	 *
	 * @param maxBytes how much memory the results may take, in bytes, approximately. With 0, nothing is kept, but
	 *            readers who ask at the same time still share a result.
	 * @return these options
	 */
	public ESReplicaViewCacheOptions setMaxBytes(long maxBytes) {
		this.maxBytes = notNegative(maxBytes, "maxBytes"); //$NON-NLS-1$
		return this;
	}

	/**
	 * @return how many results are kept, or <code>null</code> for no such limit
	 */
	public Long getMaxEntries() {
		return maxEntries;
	}

	/**
	 * Limits the number of results. When the limit is reached, the results that were not used for the longest time go first.
	 * Suits results that all have about the same size, which then doesn't have to be known. Can't be combined with
	 * {@link #setMaxBytes(long)}.
	 *
	 * @param maxEntries how many results to keep, at least 0
	 * @return these options
	 */
	public ESReplicaViewCacheOptions setMaxEntries(long maxEntries) {
		this.maxEntries = notNegative(maxEntries, "maxEntries"); //$NON-NLS-1$
		return this;
	}

	/**
	 * @return how long a result is kept that nobody asks for, or <code>null</code> for no such limit
	 */
	public Duration getExpireAfterAccess() {
		return expireAfterAccess;
	}

	/**
	 * Drops results that nobody asked for in this time. The cache does this while it is used, not in a thread of its own.
	 *
	 * @param expireAfterAccess how long to keep a result after its last use, more than zero, or <code>null</code>
	 * @return these options
	 */
	public ESReplicaViewCacheOptions setExpireAfterAccess(Duration expireAfterAccess) {
		this.expireAfterAccess = positive(expireAfterAccess, "expireAfterAccess"); //$NON-NLS-1$
		return this;
	}

	/**
	 * @return how long a result is kept after it was computed, or <code>null</code> for no such limit
	 */
	public Duration getExpireAfterWrite() {
		return expireAfterWrite;
	}

	/**
	 * Computes a result again after this time, even if the model didn't change. Suits views that also depend on something
	 * else that changes, such as the time of day.
	 *
	 * @param expireAfterWrite how long to keep a result after it was computed, more than zero, or <code>null</code>
	 * @return these options
	 */
	public ESReplicaViewCacheOptions setExpireAfterWrite(Duration expireAfterWrite) {
		this.expireAfterWrite = positive(expireAfterWrite, "expireAfterWrite"); //$NON-NLS-1$
		return this;
	}

	/**
	 * @return whether the Java virtual machine may drop results when it runs short of memory
	 */
	public boolean isSoftValues() {
		return softValues;
	}

	/**
	 * Lets the Java virtual machine drop results when it runs short of memory. Best used as a safety net in addition to a
	 * limit: on its own, results fill the memory, and the virtual machine decides which of them go.
	 *
	 * @param softValues whether it may do so; <code>false</code> by default
	 * @return these options
	 */
	public ESReplicaViewCacheOptions setSoftValues(boolean softValues) {
		this.softValues = softValues;
		return this;
	}

	private static Long notNegative(long value, String name) {
		if (value < 0) {
			throw new IllegalArgumentException(name + " < 0"); //$NON-NLS-1$
		}
		return value;
	}

	private static Duration positive(Duration value, String name) {
		if (value != null && (value.isNegative() || value.isZero())) {
			throw new IllegalArgumentException(name + " <= 0"); //$NON-NLS-1$
		}
		return value;
	}
}
