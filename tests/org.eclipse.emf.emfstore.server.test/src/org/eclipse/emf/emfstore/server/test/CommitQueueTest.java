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
package org.eclipse.emf.emfstore.server.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.emf.emfstore.internal.server.web.CommitQueue;
import org.eclipse.emf.emfstore.internal.server.web.CommitQueue.Turn;
import org.junit.Test;

/**
 * Tests in which order web clients commit, and when they don't wait any longer.
 */
public class CommitQueueTest {

	private static final String PROJECT = "project";
	private static final long LONG_MS = 60000;

	private static void awaitWaiting(CommitQueue queue, int count) throws InterruptedException {
		for (int i = 0; i < 1000 && queue.getWaiting() != count; i++) {
			Thread.sleep(10);
		}
		assertEquals(count, queue.getWaiting());
	}

	/** Who came first is first, and only one at a time. */
	@Test(timeout = LONG_MS)
	public void everybodyGetsATurnInOrder() throws Exception {
		final CommitQueue queue = new CommitQueue(10, LONG_MS);
		final List<Integer> order = Collections.synchronizedList(new ArrayList<Integer>());
		final AtomicBoolean isTaken = new AtomicBoolean();
		final List<Thread> threads = new ArrayList<Thread>();
		final Turn first = queue.enter(PROJECT);
		for (int i = 0; i < 5; i++) {
			final int number = i;
			final Thread thread = new Thread(() -> {
				try (Turn turn = queue.enter(PROJECT)) {
					if (isTaken.compareAndSet(false, true)) {
						order.add(number);
						Thread.sleep(5);
						isTaken.set(false);
					}
				} catch (final InterruptedException ex) {
					// then it is missing in the order
				}
			});
			thread.start();
			threads.add(thread);
			awaitWaiting(queue, i + 1);
			// it is counted just before it gets in line
			while (thread.getState() != Thread.State.TIMED_WAITING) {
				Thread.sleep(1);
			}
		}
		assertEquals(List.of(), order);
		first.close();
		for (final Thread each : threads) {
			each.join();
		}
		assertEquals(List.of(0, 1, 2, 3, 4), order);
		assertEquals(0, queue.getWaiting());
		assertEquals(0, queue.size());
	}

	/** A project doesn't wait for another one. */
	@Test(timeout = LONG_MS)
	public void projectsDoNotWaitForEachOther() throws Exception {
		final CommitQueue queue = new CommitQueue(0, LONG_MS);
		try (Turn one = queue.enter(PROJECT); Turn other = queue.enter("other")) {
			assertNotNull(one);
			assertNotNull(other);
			assertEquals(2, queue.size());
		}
		assertEquals(0, queue.size());
	}

	/** Those who wait need a thread each, so there is a limit. */
	@Test(timeout = LONG_MS)
	public void nobodyWaitsIfTooManyDo() throws Exception {
		final CommitQueue queue = new CommitQueue(0, LONG_MS);
		try (Turn turn = queue.enter(PROJECT)) {
			assertNull(queue.enter(PROJECT));
		}
		try (Turn turn = queue.enter(PROJECT)) {
			assertNotNull(turn);
		}
	}

	/** Who gives up, or is stopped, leaves nothing behind. */
	@Test(timeout = LONG_MS)
	public void waitingEnds() throws Exception {
		final CommitQueue queue = new CommitQueue(10, 50);
		try (Turn turn = queue.enter(PROJECT)) {
			assertNull(queue.enter(PROJECT));
			assertEquals(0, queue.getWaiting());
			Thread.currentThread().interrupt();
			boolean isStopped = false;
			try {
				queue.enter(PROJECT);
			} catch (final InterruptedException ex) {
				isStopped = true;
			}
			assertTrue(isStopped);
			assertFalse(Thread.currentThread().isInterrupted());
			assertEquals(0, queue.getWaiting());
			assertEquals(1, queue.size());
		}
		assertEquals(0, queue.size());
		try (Turn turn = queue.enter(PROJECT)) {
			assertNotNull(turn);
		}
	}
}
