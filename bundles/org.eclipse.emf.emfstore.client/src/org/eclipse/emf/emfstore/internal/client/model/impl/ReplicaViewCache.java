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
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.LongAdder;

import org.eclipse.emf.emfstore.client.ESReplicaView;
import org.eclipse.emf.emfstore.client.ESReplicaViewCache;
import org.eclipse.emf.emfstore.client.ESReplicaViewCacheOptions;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.ExecutionError;
import com.google.common.util.concurrent.UncheckedExecutionException;

/**
 * Keeps the results of views. An entry knows the state of the model it was computed from, and is right as long as no
 * element of the view's classes changed after that. This is checked when it is used, so it does no harm that a slow
 * reader stores a result after the model has moved on.
 */
final class ReplicaViewCache implements ESReplicaViewCache {

	/** The key, the entry and their places in the maps, roughly. */
	private static final long ENTRY_BYTES = 200;

	/** What a result is found with. */
	private record Key(ESReplicaView<?, ?> view, Object parameter) {
	}

	/** A result and the state of the model it was computed from. Not a record: two of them are never equal. */
	private static final class Entry {

		private final Object value;
		private final long state;
		private final long bytes;

		Entry(Object value, long state, long bytes) {
			this.value = value;
			this.state = state;
			this.bytes = bytes;
		}

		int weight() {
			return (int) Math.min(Integer.MAX_VALUE, bytes);
		}

		/* whether it is what a reader of this state would get */
		boolean isRight(ESReplicaView<?, ?> view, ReplicaChanges.Snapshot changes, long wanted) {
			return state == wanted || changes.lastChange(view.getTypes()) <= Math.min(state, wanted);
		}
	}

	private final ReplicaImpl replica;
	private final ReplicaChanges changes;
	/** Whether the size of each result has to be known. */
	private final boolean limitsBytes;
	/** Keeps the results and drops them, and lets one thread compute what several ask for. */
	private final Cache<Key, Entry> entries;

	private final LongAdder hits = new LongAdder();
	private final LongAdder misses = new LongAdder();
	private volatile boolean checkResults;
	/** The view that the current thread computes. */
	private final ThreadLocal<ESReplicaView<?, ?>> rendering = new ThreadLocal<ESReplicaView<?, ?>>();

	ReplicaViewCache(ReplicaImpl replica, ReplicaChanges changes, ESReplicaViewCacheOptions options) {
		this.replica = replica;
		this.changes = changes;
		limitsBytes = options.getMaxBytes() != null;
		entries = create(options);
	}

	private static Cache<Key, Entry> create(ESReplicaViewCacheOptions options) {
		if (options.getMaxBytes() == null && options.getMaxEntries() == null && options.getExpireAfterAccess() == null
			&& options.getExpireAfterWrite() == null && !options.isSoftValues()) {
			throw new IllegalArgumentException("The cache would grow without limit"); //$NON-NLS-1$
		}
		if (options.getMaxBytes() != null && options.getMaxEntries() != null) {
			throw new IllegalArgumentException("Set either maxBytes or maxEntries"); //$NON-NLS-1$
		}
		// with more than one segment, each has its own part of the limit, and drops results before the limit is reached
		final CacheBuilder<Object, Object> builder = CacheBuilder.newBuilder().concurrencyLevel(1).recordStats();
		if (options.getMaxEntries() != null) {
			builder.maximumSize(options.getMaxEntries());
		}
		if (options.getExpireAfterAccess() != null) {
			builder.expireAfterAccess(options.getExpireAfterAccess());
		}
		if (options.getExpireAfterWrite() != null) {
			builder.expireAfterWrite(options.getExpireAfterWrite());
		}
		if (options.isSoftValues()) {
			builder.softValues();
		}
		if (options.getMaxBytes() == null) {
			return builder.build();
		}
		return builder.maximumWeight(options.getMaxBytes()).weigher((Key key, Entry entry) -> entry.weight()).build();
	}

	/**
	 * {@inheritDoc}
	 */
	@SuppressWarnings("unchecked")
	public <P, V> V get(ESReplicaView<P, V> view, P parameter) {
		final Key key = new Key(view, parameter);
		final ReplicaState outer = replica.getReading();
		return (V) (outer == null ? getCurrent(key, view, parameter) : getWithin(outer, key, view, parameter)).value;
	}

	/* the caller holds no lock of the replica */
	private <P, V> Entry getCurrent(Key key, ESReplicaView<P, V> view, P parameter) {
		final ReplicaChanges.Snapshot now = changes.get();
		final Entry present = entries.getIfPresent(key);
		if (present != null && present.isRight(view, now, now.state())) {
			hits.increment();
			if (checkResults) {
				replica.read(model -> check(present, (ReplicaState) model, view, parameter));
			}
			return present;
		}
		Entry old = present;
		while (true) {
			if (old != null) {
				// only this one: another thread may have replaced it already
				entries.asMap().remove(key, old);
			}
			final Entry[] mine = new Entry[1];
			final Entry result = load(key, () -> {
				mine[0] = replica.read(model -> render((ReplicaState) model, view, parameter));
				return mine[0];
			});
			if (result == mine[0]) {
				return result;
			}
			// otherwise another thread began it before a change that this caller may know of already
			if (result.isRight(view, now, now.state())) {
				hits.increment();
				return result;
			}
			old = result;
		}
	}

	/* If another thread computes it already, this waits for that one. */
	private Entry load(Key key, Callable<Entry> loader) {
		try {
			return entries.get(key, loader);
		} catch (final UncheckedExecutionException ex) {
			throw (RuntimeException) ex.getCause();
		} catch (final ExecutionError ex) {
			throw (Error) ex.getCause();
		} catch (final ExecutionException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/*
	 * The caller reads the model, so an update may be waiting for it. It must not wait for another reader, which may have
	 * to wait for that update.
	 */
	private <P, V> Entry getWithin(ReplicaState model, Key key, ESReplicaView<P, V> view, P parameter) {
		final ESReplicaView<?, ?> user = rendering.get();
		if (user != null) {
			ReplicaViewModel.checkUses(user, view);
		}
		final Entry present = entries.getIfPresent(key);
		if (present != null && present.isRight(view, changes.get(), model.getState())) {
			hits.increment();
			if (checkResults) {
				check(present, model, view, parameter);
			}
			return present;
		}
		final Entry result = render(model, view, parameter);
		store(key, result);
		return result;
	}

	/* keeps the newer one of two results */
	private void store(Key key, Entry entry) {
		while (true) {
			final Entry present = entries.asMap().putIfAbsent(key, entry);
			if (present == null || present.state > entry.state || entries.asMap().replace(key, present, entry)) {
				return;
			}
		}
	}

	private <P, V> Entry render(ReplicaState model, ESReplicaView<P, V> view, P parameter) {
		misses.increment();
		final V value = value(model, view, parameter);
		return new Entry(value, model.getState(), ENTRY_BYTES + size(parameter, 0) + size(view, value));
	}

	private <P, V> V value(ReplicaState model, ESReplicaView<P, V> view, P parameter) {
		final ESReplicaView<?, ?> user = rendering.get();
		rendering.set(view);
		try {
			return view.getRenderer().render(new ReplicaViewModel(model, view), parameter);
		} finally {
			if (user == null) {
				rendering.remove();
			} else {
				rendering.set(user);
			}
		}
	}

	private <P, V> Void check(Entry present, ReplicaState model, ESReplicaView<P, V> view, P parameter) {
		final V value = value(model, view, parameter);
		// the model can have changed since the entry was found
		if (present.isRight(view, changes.get(), model.getState()) && !Objects.deepEquals(value, present.value)) {
			throw new IllegalStateException(MessageFormat.format(
				"The cached result of the view {0} for {1} is wrong. The view depends on more than it says, or somebody changed the result.", //$NON-NLS-1$
				view, parameter));
		}
		return null;
	}

	private <V> long size(ESReplicaView<?, V> view, V value) {
		if (value != null && view.getSize() != null) {
			return Math.max(0, view.getSize().applyAsLong(value));
		}
		final long size = size(value, -1);
		if (size < 0) {
			if (!limitsBytes) {
				return 0;
			}
			throw new IllegalStateException(MessageFormat.format(
				"The view {0} returned a {1}. Tell its size with ESReplicaView.withSize.", view, //$NON-NLS-1$
				value.getClass().getName()));
		}
		return size;
	}

	private static long size(Object value, long unknown) {
		if (value == null) {
			return 0;
		}
		if (value instanceof final byte[] array) {
			return array.length;
		}
		if (value instanceof final String string) {
			return 2L * string.length();
		}
		return unknown;
	}

	/**
	 * {@inheritDoc}
	 */
	public void setCheckResults(boolean check) {
		checkResults = check;
	}

	/**
	 * {@inheritDoc}
	 */
	public void clear() {
		entries.invalidateAll();
	}

	/**
	 * {@inheritDoc}
	 */
	public long getHits() {
		return hits.sum();
	}

	/**
	 * {@inheritDoc}
	 */
	public long getMisses() {
		return misses.sum();
	}

	/**
	 * {@inheritDoc}
	 */
	public int getEntries() {
		// drops what has expired
		entries.cleanUp();
		return (int) Math.min(Integer.MAX_VALUE, entries.size());
	}

	/**
	 * {@inheritDoc}
	 */
	public long getBytes() {
		entries.cleanUp();
		return entries.asMap().values().stream().mapToLong(entry -> entry.bytes).sum();
	}

	/**
	 * {@inheritDoc}
	 */
	public long getEvictions() {
		entries.cleanUp();
		return entries.stats().evictionCount();
	}
}
