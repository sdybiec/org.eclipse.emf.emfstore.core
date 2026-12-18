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
package org.eclipse.emf.emfstore.client.test.common.util;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs several actions at the same time, each on its own thread, and waits for all of them.
 * <p>
 * The actions are released together, to make overlapping server calls likely. If they do not all finish in time,
 * the run fails with a dump of every thread's stack, so a deadlock shows where each thread waits instead of hanging
 * the test JVM until the build's fork timeout kills it.
 */
public final class Concurrently {

	/**
	 * What one action did: its result, or the exception it threw.
	 *
	 * @param <T> the result type
	 */
	public static final class Outcome<T> {
		private final T result;
		private final Throwable failure;

		Outcome(T result, Throwable failure) {
			this.result = result;
			this.failure = failure;
		}

		/** @return whether the action returned normally */
		public boolean succeeded() {
			return failure == null;
		}

		/** @return the action's result, or {@code null} if it failed */
		public T getResult() {
			return result;
		}

		/** @return the exception the action threw, or {@code null} if it succeeded */
		public Throwable getFailure() {
			return failure;
		}

		@Override
		public String toString() {
			return succeeded() ? "returned " + result : "threw " + failure; //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	private Concurrently() {
		// static helpers only
	}

	/**
	 * Runs the actions at the same time and waits for all of them.
	 *
	 * @param timeoutSeconds how long to wait for all actions to finish
	 * @param actions the actions
	 * @param <T> the actions' result type
	 * @return one outcome per action, in the order given
	 * @throws AssertionError if the actions do not all finish in time; the message holds every thread's stack
	 */
	@SafeVarargs
	public static <T> List<Outcome<T>> run(long timeoutSeconds, final Callable<T>... actions) {
		final ExecutorService executor = Executors.newFixedThreadPool(actions.length);
		final CountDownLatch ready = new CountDownLatch(actions.length);
		final CountDownLatch start = new CountDownLatch(1);
		final List<Future<T>> futures = new ArrayList<Future<T>>();
		try {
			for (final Callable<T> action : actions) {
				futures.add(executor.submit(new Callable<T>() {
					public T call() throws Exception {
						ready.countDown();
						start.await();
						return action.call();
					}
				}));
			}
			awaitOrFail(ready, timeoutSeconds, "The actions did not start"); //$NON-NLS-1$
			start.countDown();

			final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
			final List<Outcome<T>> outcomes = new ArrayList<Outcome<T>>();
			for (final Future<T> future : futures) {
				outcomes.add(await(future, deadline));
			}
			return outcomes;
		} finally {
			executor.shutdownNow();
		}
	}

	private static <T> Outcome<T> await(Future<T> future, long deadline) {
		try {
			final long remaining = Math.max(0, deadline - System.nanoTime());
			return new Outcome<T>(future.get(remaining, TimeUnit.NANOSECONDS), null);
		} catch (final ExecutionException ex) {
			return new Outcome<T>(null, ex.getCause());
		} catch (final TimeoutException ex) {
			throw new AssertionError("The actions did not finish in time; possible deadlock.\n" + threadDump()); //$NON-NLS-1$
		} catch (final InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new AssertionError("Interrupted while waiting for the actions", ex); //$NON-NLS-1$
		}
	}

	private static void awaitOrFail(CountDownLatch latch, long timeoutSeconds, String message) {
		try {
			if (!latch.await(timeoutSeconds, TimeUnit.SECONDS)) {
				throw new AssertionError(message + '\n' + threadDump());
			}
		} catch (final InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new AssertionError(message, ex);
		}
	}

	/**
	 * @return the stacks of all live threads, with the locks they hold and wait for
	 */
	public static String threadDump() {
		final StringBuilder dump = new StringBuilder();
		for (final ThreadInfo info : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
			dump.append('"').append(info.getThreadName()).append("\" ").append(info.getThreadState()); //$NON-NLS-1$
			if (info.getLockName() != null) {
				dump.append(" on ").append(info.getLockName()); //$NON-NLS-1$
			}
			if (info.getLockOwnerName() != null) {
				dump.append(" owned by \"").append(info.getLockOwnerName()).append('"'); //$NON-NLS-1$
			}
			dump.append('\n');
			for (final StackTraceElement element : info.getStackTrace()) {
				dump.append("\tat ").append(element).append('\n'); //$NON-NLS-1$
			}
			dump.append('\n');
		}
		return dump.toString();
	}
}
