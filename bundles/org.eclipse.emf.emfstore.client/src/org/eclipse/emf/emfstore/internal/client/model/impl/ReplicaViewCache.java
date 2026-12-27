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
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.LongAdder;

import org.eclipse.emf.emfstore.client.ESReplicaView;
import org.eclipse.emf.emfstore.client.ESReplicaViewCache;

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

	/** A result and the state of the model it was computed from. */
	private record Entry(Object value, long state, long bytes) {

		/* whether it is what a reader of this state would get */
		boolean isRight(ESReplicaView<?, ?> view, ReplicaChanges.Snapshot changes, long wanted) {
			return state == wanted || changes.lastChange(view.getTypes()) <= Math.min(state, wanted);
		}
	}

	private final ReplicaImpl replica;
	private final ReplicaChanges changes;
	private final long maxBytes;

	/** In the order of their last use. */
	private final Map<Key, Entry> entries = new LinkedHashMap<Key, Entry>(16, 0.75f, true);
	/** What is being computed now. Guarded by {@link #entries} too. */
	private final Map<Key, CompletableFuture<Entry>> running = new HashMap<Key, CompletableFuture<Entry>>();
	private long bytes;

	private final LongAdder hits = new LongAdder();
	private final LongAdder misses = new LongAdder();
	private volatile boolean checkResults;
	/** The view that the current thread computes. */
	private final ThreadLocal<ESReplicaView<?, ?>> rendering = new ThreadLocal<ESReplicaView<?, ?>>();

	ReplicaViewCache(ReplicaImpl replica, ReplicaChanges changes, long maxBytes) {
		if (maxBytes < 0) {
			throw new IllegalArgumentException("maxBytes < 0"); //$NON-NLS-1$
		}
		this.replica = replica;
		this.changes = changes;
		this.maxBytes = maxBytes;
	}

	/**
	 * {@inheritDoc}
	 */
	@SuppressWarnings("unchecked")
	public <P, V> V get(ESReplicaView<P, V> view, P parameter) {
		final Key key = new Key(view, parameter);
		final ReplicaState outer = replica.getReading();
		return (V) (outer == null ? getCurrent(key, view, parameter) : getWithin(outer, key, view, parameter)).value();
	}

	/* the caller holds no lock of the replica */
	private <P, V> Entry getCurrent(Key key, ESReplicaView<P, V> view, P parameter) {
		final ReplicaChanges.Snapshot now = changes.get();
		while (true) {
			final CompletableFuture<Entry> mine;
			final CompletableFuture<Entry> other;
			final Entry present;
			synchronized (entries) {
				present = find(key, view, now, now.state());
				if (present == null) {
					other = running.get(key);
					mine = other == null ? new CompletableFuture<Entry>() : null;
					if (mine != null) {
						running.put(key, mine);
					}
				} else {
					other = null;
					mine = null;
				}
			}
			if (present != null) {
				hits.increment();
				if (checkResults) {
					replica.read(model -> check(present, (ReplicaState) model, view, parameter));
				}
				return present;
			}
			if (mine != null) {
				return compute(mine, key, view, parameter);
			}
			final Entry result = await(other);
			// otherwise it was begun before a change that this caller may know of already
			if (result.isRight(view, now, now.state())) {
				hits.increment();
				return result;
			}
		}
	}

	private static Entry await(CompletableFuture<Entry> other) {
		try {
			return other.join();
		} catch (final CompletionException ex) {
			if (ex.getCause() instanceof final RuntimeException cause) {
				throw cause;
			}
			throw ex;
		}
	}

	private <P, V> Entry compute(CompletableFuture<Entry> mine, Key key, ESReplicaView<P, V> view, P parameter) {
		Entry result = null;
		Throwable failure = null;
		try {
			result = replica.read(model -> render((ReplicaState) model, view, parameter));
			return result;
		} catch (final RuntimeException | Error ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: those who wait have to know
			failure = ex;
			throw ex;
		} finally {
			synchronized (entries) {
				running.remove(key);
				if (result != null) {
					store(key, result);
				}
			}
			if (result == null) {
				mine.completeExceptionally(failure);
			} else {
				mine.complete(result);
			}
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
		final Entry present;
		synchronized (entries) {
			present = find(key, view, changes.get(), model.getState());
		}
		if (present != null) {
			hits.increment();
			if (checkResults) {
				check(present, model, view, parameter);
			}
			return present;
		}
		final Entry result = render(model, view, parameter);
		synchronized (entries) {
			store(key, result);
		}
		return result;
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
		if (present.isRight(view, changes.get(), model.getState()) && !Objects.deepEquals(value, present.value())) {
			throw new IllegalStateException(MessageFormat.format(
				"The cached result of the view {0} for {1} is wrong. The view depends on more than it says, or somebody changed the result.", //$NON-NLS-1$
				view, parameter));
		}
		return null;
	}

	private static <V> long size(ESReplicaView<?, V> view, V value) {
		if (value != null && view.getSize() != null) {
			return Math.max(0, view.getSize().applyAsLong(value));
		}
		final long size = size(value, -1);
		if (size < 0) {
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

	/* The entries; the caller has locked them */

	private Entry find(Key key, ESReplicaView<?, ?> view, ReplicaChanges.Snapshot now, long wanted) {
		final Entry entry = entries.get(key);
		return entry != null && entry.isRight(view, now, wanted) ? entry : null;
	}

	private void store(Key key, Entry entry) {
		final Entry present = entries.get(key);
		if (present != null && present.state() > entry.state()) {
			// a slow reader
			return;
		}
		if (present != null) {
			entries.remove(key);
			bytes -= present.bytes();
		}
		if (entry.bytes() > maxBytes) {
			return;
		}
		entries.put(key, entry);
		bytes += entry.bytes();
		final Iterator<Entry> oldest = entries.values().iterator();
		while (bytes > maxBytes) {
			bytes -= oldest.next().bytes();
			oldest.remove();
		}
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
		synchronized (entries) {
			entries.clear();
			bytes = 0;
		}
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
		synchronized (entries) {
			return entries.size();
		}
	}

	/**
	 * {@inheritDoc}
	 */
	public long getBytes() {
		synchronized (entries) {
			return bytes;
		}
	}
}
