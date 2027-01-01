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
package org.eclipse.emf.emfstore.internal.server.lease;

import java.text.MessageFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESLockExpiredException;
import org.eclipse.emf.emfstore.server.exceptions.ESLockTimeoutException;
import org.eclipse.emf.emfstore.server.exceptions.ESNotLockOwnerException;

/**
 * Hands out one lease per project, first come first served, so that a client can update and then commit
 * without another client committing in between.
 * <p>
 * A lease is plain data, never a lock held by a thread, because each request may run on a different
 * server thread. It belongs to a session, ends when it is released, when it is not renewed within its
 * duration, or when its session logs out, and lives only in memory. That is safe because the lease only
 * guarantees progress: correctness stays with the server's check that a commit is based on head.
 */
public final class ProjectLeaseManager {

	private static final int ISSUED_TOKENS_KEPT = 10000;

	private final long durationMs;
	private final ReentrantLock lock = new ReentrantLock();
	private final Condition changed = lock.newCondition();
	private final Map<String, ProjectState> projects = new HashMap<String, ProjectState>();

	/** Every token handed out recently, with its session, to tell an expired lease from someone else's. */
	private final Map<String, String> issued = new LinkedHashMap<String, String>() {
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
			return size() > ISSUED_TOKENS_KEPT;
		}
	};

	/**
	 * @param durationMs how long a lease lasts unless renewed
	 */
	public ProjectLeaseManager(long durationMs) {
		if (durationMs <= 0) {
			throw new IllegalArgumentException("lease duration must be positive"); //$NON-NLS-1$
		}
		this.durationMs = durationMs;
	}

	/**
	 * @return how long a lease lasts unless renewed, in milliseconds
	 */
	public long getDurationMs() {
		return durationMs;
	}

	/**
	 * Waits in line for the project's lease.
	 * <p>
	 * A session that asks again while it holds the lease gets a new grant and its old one ends: the session
	 * has evidently given up on what it was doing under the old one.
	 *
	 * @param projectId the project
	 * @param sessionId the session asking
	 * @param maxWaitMs how long to wait at most
	 * @return the lease
	 * @throws ESLockTimeoutException if the lease is not granted in time
	 * @throws InterruptedException if the waiting thread is interrupted
	 */
	public ProjectLease acquire(String projectId, String sessionId, long maxWaitMs)
		throws ESLockTimeoutException, InterruptedException {
		return acquire(projectId, sessionId, maxWaitMs, null);
	}

	/**
	 * Waits in the same line for a lease that only the calling thread uses, for work that the server does for a client.
	 * It doesn't end a lease that the session already holds, because a user's programs can share a session: it waits
	 * for that one too. {@link #holds(String, String)} doesn't tell about it. The thread has to
	 * {@link #release(String, String, String) release} it.
	 *
	 * @param projectId the project
	 * @param sessionId the session that the work is for
	 * @param maxWaitMs how long to wait at most
	 * @return the lease
	 * @throws ESLockTimeoutException if the lease is not granted in time
	 * @throws InterruptedException if the waiting thread is interrupted
	 */
	public ProjectLease acquireForThread(String projectId, String sessionId, long maxWaitMs)
		throws ESLockTimeoutException, InterruptedException {
		return acquire(projectId, sessionId, maxWaitMs, Thread.currentThread());
	}

	private ProjectLease acquire(String projectId, String sessionId, long maxWaitMs, Thread worker)
		throws ESLockTimeoutException, InterruptedException {
		lock.lock();
		try {
			final ProjectState state = state(projectId);
			if (worker == null && state.held != null && state.held.worker == null
				&& state.held.session.equals(sessionId)) {
				end(state);
			}
			final Object ticket = new Object();
			state.waiters.addLast(ticket);
			final long deadline = now() + Math.max(0, maxWaitMs);
			boolean granted = false;
			try {
				while (true) {
					endIfExpired(state);
					if (state.held == null && state.waiters.peekFirst() == ticket) {
						state.waiters.removeFirst();
						granted = true;
						return grant(state, sessionId, worker);
					}
					final long now = now();
					final long left = deadline - now;
					if (left <= 0) {
						throw new ESLockTimeoutException(MessageFormat.format(
							"The project is busy: its lease was not granted within {0} ms.", maxWaitMs)); //$NON-NLS-1$
					}
					long wait = left;
					if (state.held != null) {
						// wake up when the current lease would run out, to take it over if it does
						wait = Math.min(wait, Math.max(1, state.held.expiresAt - now));
					}
					changed.await(wait, TimeUnit.MILLISECONDS);
				}
			} finally {
				if (!granted && state.waiters.remove(ticket)) {
					// the next in line may now be first
					changed.signalAll();
				}
			}
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Extends the lease by its duration.
	 *
	 * @param projectId the project
	 * @param sessionId the session that holds the lease
	 * @param token the lease's token
	 * @return the lease's duration
	 * @throws ESLockExpiredException if the lease has ended
	 * @throws ESNotLockOwnerException if another session holds this lease
	 */
	public long renew(String projectId, String sessionId, String token)
		throws ESLockExpiredException, ESNotLockOwnerException {
		lock.lock();
		try {
			final Held held = checkHeld(projectId, sessionId, token);
			held.expiresAt = now() + durationMs;
			return durationMs;
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Checks that the session holds the lease named by the token.
	 *
	 * @param projectId the project
	 * @param sessionId the session that holds the lease
	 * @param token the lease's token
	 * @throws ESLockExpiredException if the lease has ended
	 * @throws ESNotLockOwnerException if another session holds this lease
	 */
	public void check(String projectId, String sessionId, String token)
		throws ESLockExpiredException, ESNotLockOwnerException {
		lock.lock();
		try {
			checkHeld(projectId, sessionId, token);
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Ends the lease. Ending a lease that has already ended does nothing.
	 *
	 * @param projectId the project
	 * @param sessionId the session that holds the lease
	 * @param token the lease's token
	 * @throws ESNotLockOwnerException if another session holds this lease
	 */
	public void release(String projectId, String sessionId, String token) throws ESNotLockOwnerException {
		lock.lock();
		try {
			final ProjectState state = projects.get(projectId);
			if (state != null && state.held != null && state.held.token.equals(token)) {
				if (!state.held.session.equals(sessionId)) {
					throw notOwner();
				}
				end(state);
				return;
			}
			final String owner = issued.get(token);
			if (owner != null && !owner.equals(sessionId)) {
				throw notOwner();
			}
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Ends every lease the session holds, as when it logs out.
	 *
	 * @param sessionId the session
	 */
	public void releaseAll(String sessionId) {
		lock.lock();
		try {
			for (final ProjectState state : projects.values()) {
				if (state.held != null && state.held.session.equals(sessionId)) {
					end(state);
				}
			}
		} finally {
			lock.unlock();
		}
	}

	/**
	 * @param projectId the project
	 * @param sessionId the session
	 * @return whether the session holds the project's lease now
	 */
	public boolean holds(String projectId, String sessionId) {
		lock.lock();
		try {
			final ProjectState state = projects.get(projectId);
			if (state == null) {
				return false;
			}
			endIfExpired(state);
			return state.held != null && state.held.worker == null && state.held.session.equals(sessionId);
		} finally {
			lock.unlock();
		}
	}

	private boolean isHeldByThisThread(String projectId) {
		lock.lock();
		try {
			final ProjectState state = projects.get(projectId);
			if (state == null) {
				return false;
			}
			endIfExpired(state);
			return state.held != null && state.held.worker == Thread.currentThread();
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Runs work under the project's lease: the session's or the thread's own if it holds one, otherwise a lease taken
	 * for the length of the work. This keeps a plain commit from slipping in between another client's
	 * update and commit.
	 *
	 * @param projectId the project
	 * @param sessionId the session
	 * @param maxWaitMs how long to wait for the lease at most
	 * @param work the work
	 * @param <T> the work's result type
	 * @return the work's result
	 * @throws ESException if the lease is not granted in time, or from the work
	 */
	public <T> T runUnderLease(String projectId, String sessionId, long maxWaitMs, Callable<T> work)
		throws ESException {
		if (holds(projectId, sessionId) || isHeldByThisThread(projectId)) {
			return call(work);
		}
		final ProjectLease lease;
		try {
			lease = acquire(projectId, sessionId, maxWaitMs);
		} catch (final InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ESLockTimeoutException("Interrupted while waiting for the project's lease."); //$NON-NLS-1$
		}
		try {
			return call(work);
		} finally {
			release(projectId, sessionId, lease.getToken());
		}
	}

	private static <T> T call(Callable<T> work) throws ESException {
		try {
			return work.call();
		} catch (final ESException ex) {
			throw ex;
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException ex) {
			// END SUPRESS CATCH EXCEPTION
			throw ex;
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final Exception ex) {
			// END SUPRESS CATCH EXCEPTION
			throw new ESException(ex);
		}
	}

	private Held checkHeld(String projectId, String sessionId, String token)
		throws ESLockExpiredException, ESNotLockOwnerException {
		final ProjectState state = projects.get(projectId);
		if (state != null) {
			endIfExpired(state);
			if (state.held != null && state.held.token.equals(token)) {
				if (!state.held.session.equals(sessionId)) {
					throw notOwner();
				}
				return state.held;
			}
		}
		final String owner = issued.get(token);
		if (owner != null && !owner.equals(sessionId)) {
			throw notOwner();
		}
		throw new ESLockExpiredException(
			"The project's lease has ended: it ran out, its session ended or the server restarted."); //$NON-NLS-1$
	}

	private ProjectLease grant(ProjectState state, String sessionId, Thread worker) {
		state.fence++;
		final String token = UUID.randomUUID().toString();
		state.held = new Held(token, sessionId, now() + durationMs, worker);
		issued.put(token, sessionId);
		return new ProjectLease(token, state.fence, durationMs);
	}

	private void endIfExpired(ProjectState state) {
		if (state.held != null && now() >= state.held.expiresAt) {
			end(state);
		}
	}

	private void end(ProjectState state) {
		state.held = null;
		changed.signalAll();
	}

	private ProjectState state(String projectId) {
		ProjectState state = projects.get(projectId);
		if (state == null) {
			state = new ProjectState();
			projects.put(projectId, state);
		}
		return state;
	}

	private static ESNotLockOwnerException notOwner() {
		return new ESNotLockOwnerException("Another session holds the project's lease."); //$NON-NLS-1$
	}

	private static long now() {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
	}

	/**
	 * @return the number of callers waiting for any project's lease
	 */
	public int getWaitingCount() {
		lock.lock();
		try {
			int count = 0;
			for (final Iterator<ProjectState> it = projects.values().iterator(); it.hasNext();) {
				count += it.next().waiters.size();
			}
			return count;
		} finally {
			lock.unlock();
		}
	}

	/**
	 * A lease that a client holds.
	 *
	 * @param projectId the project
	 * @param sessionId the client's session
	 * @param endsInMs when the lease ends unless the client renews it
	 * @param waiting how many clients wait for the project
	 */
	public record ActiveLease(String projectId, String sessionId, long endsInMs, int waiting) {
	}

	/**
	 * Returns the leases that are held.
	 *
	 * @return the leases
	 */
	public List<ActiveLease> getActive() {
		lock.lock();
		try {
			final List<ActiveLease> result = new ArrayList<ActiveLease>();
			for (final Map.Entry<String, ProjectState> entry : projects.entrySet()) {
				final ProjectState state = entry.getValue();
				endIfExpired(state);
				if (state.held != null) {
					result.add(new ActiveLease(entry.getKey(), state.held.session, state.held.expiresAt - now(),
						state.waiters.size()));
				}
			}
			return result;
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Ends a project's lease, whoever holds it. The holder's next call fails as if the lease had run out.
	 *
	 * @param projectId the project
	 * @return whether somebody held it
	 */
	public boolean releaseProject(String projectId) {
		lock.lock();
		try {
			final ProjectState state = projects.get(projectId);
			if (state == null || state.held == null) {
				return false;
			}
			end(state);
			return true;
		} finally {
			lock.unlock();
		}
	}

	private static final class Held {
		private final String token;
		private final String session;
		private final Thread worker;
		private long expiresAt;

		Held(String token, String session, long expiresAt, Thread worker) {
			this.token = token;
			this.session = session;
			this.expiresAt = expiresAt;
			this.worker = worker;
		}
	}

	private static final class ProjectState {
		private Held held;
		private long fence;
		private final Deque<Object> waiters = new ArrayDeque<Object>();
	}
}
