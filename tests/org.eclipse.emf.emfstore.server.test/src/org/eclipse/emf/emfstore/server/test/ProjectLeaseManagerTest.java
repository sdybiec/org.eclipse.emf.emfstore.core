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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.eclipse.emf.emfstore.internal.server.lease.ProjectLease;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;
import org.eclipse.emf.emfstore.server.exceptions.ESLockExpiredException;
import org.eclipse.emf.emfstore.server.exceptions.ESLockTimeoutException;
import org.eclipse.emf.emfstore.server.exceptions.ESNotLockOwnerException;
import org.junit.After;
import org.junit.Test;

/**
 * Tests the server's project leases on their own, without a server.
 */
public class ProjectLeaseManagerTest {

	private static final String PROJECT = "project"; //$NON-NLS-1$
	private static final String OTHER_PROJECT = "other project"; //$NON-NLS-1$
	private static final String ALICE = "alice"; //$NON-NLS-1$
	private static final String BOB = "bob"; //$NON-NLS-1$
	private static final String CAROL = "carol"; //$NON-NLS-1$
	private static final long LONG = 10000;

	private final ExecutorService threads = Executors.newCachedThreadPool();

	@After
	public void after() {
		threads.shutdownNow();
	}

	private Future<ProjectLease> acquireLater(final ProjectLeaseManager leases, final String session,
		final long maxWaitMs) {
		return threads.submit(new Callable<ProjectLease>() {
			public ProjectLease call() throws Exception {
				return leases.acquire(PROJECT, session, maxWaitMs);
			}
		});
	}

	private static void waitUntilWaiting(ProjectLeaseManager leases, int count) throws InterruptedException {
		final long deadline = System.currentTimeMillis() + LONG;
		while (leases.getWaitingCount() < count) {
			if (System.currentTimeMillis() > deadline) {
				fail("nobody started waiting"); //$NON-NLS-1$
			}
			Thread.sleep(5);
		}
	}

	@Test
	public void grantsAndCountsFences() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		final ProjectLease first = leases.acquire(PROJECT, ALICE, 0);
		assertEquals(1, first.getFence());
		assertEquals(LONG, first.getDurationMs());
		assertTrue(leases.holds(PROJECT, ALICE));
		assertFalse(leases.holds(PROJECT, BOB));
		leases.release(PROJECT, ALICE, first.getToken());
		final ProjectLease second = leases.acquire(PROJECT, BOB, 0);
		assertEquals(2, second.getFence());
		assertNotEquals(first.getToken(), second.getToken());
	}

	@Test
	public void projectsAreIndependent() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		leases.acquire(PROJECT, ALICE, 0);
		leases.acquire(OTHER_PROJECT, BOB, 0);
		assertTrue(leases.holds(OTHER_PROJECT, BOB));
	}

	@Test
	public void waitingTimesOutAndLeavesTheQueue() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		leases.acquire(PROJECT, ALICE, 0);
		final long start = System.currentTimeMillis();
		try {
			leases.acquire(PROJECT, BOB, 100);
			fail("bob got alice's lease"); //$NON-NLS-1$
		} catch (final ESLockTimeoutException expected) {
			// expected
		}
		assertTrue(System.currentTimeMillis() - start >= 90);
		assertEquals(0, leases.getWaitingCount());
	}

	@Test
	public void waitersAreServedInArrivalOrder() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		final ProjectLease alice = leases.acquire(PROJECT, ALICE, 0);
		final List<String> order = new CopyOnWriteArrayList<String>();
		final Future<?> bob = threads.submit(new Callable<Void>() {
			public Void call() throws Exception {
				final ProjectLease lease = leases.acquire(PROJECT, BOB, LONG);
				order.add(BOB);
				leases.release(PROJECT, BOB, lease.getToken());
				return null;
			}
		});
		waitUntilWaiting(leases, 1);
		final Future<?> carol = threads.submit(new Callable<Void>() {
			public Void call() throws Exception {
				final ProjectLease lease = leases.acquire(PROJECT, CAROL, LONG);
				order.add(CAROL);
				leases.release(PROJECT, CAROL, lease.getToken());
				return null;
			}
		});
		waitUntilWaiting(leases, 2);

		leases.release(PROJECT, ALICE, alice.getToken());
		bob.get(LONG, TimeUnit.MILLISECONDS);
		carol.get(LONG, TimeUnit.MILLISECONDS);
		assertEquals(List.of(BOB, CAROL), order);
	}

	@Test
	public void aLeaseThatIsNotRenewedRunsOut() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(200);
		final ProjectLease alice = leases.acquire(PROJECT, ALICE, 0);
		final ProjectLease bob = acquireLater(leases, BOB, LONG).get(LONG, TimeUnit.MILLISECONDS);
		assertEquals(2, bob.getFence());
		try {
			leases.renew(PROJECT, ALICE, alice.getToken());
			fail("alice renewed a lease that ran out"); //$NON-NLS-1$
		} catch (final ESLockExpiredException expected) {
			// expected
		}
		try {
			leases.check(PROJECT, ALICE, alice.getToken());
			fail("alice's lease still checks out"); //$NON-NLS-1$
		} catch (final ESLockExpiredException expected) {
			// expected
		}
	}

	@Test
	public void renewingKeepsTheLease() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(300);
		final ProjectLease alice = leases.acquire(PROJECT, ALICE, 0);
		final Future<ProjectLease> bob = acquireLater(leases, BOB, 700);
		for (int i = 0; i < 9; i++) {
			Thread.sleep(100);
			assertEquals(300, leases.renew(PROJECT, ALICE, alice.getToken()));
		}
		try {
			bob.get(LONG, TimeUnit.MILLISECONDS);
			fail("bob got a lease alice kept renewing"); //$NON-NLS-1$
		} catch (final java.util.concurrent.ExecutionException expected) {
			assertTrue(expected.getCause() instanceof ESLockTimeoutException);
		}
		leases.check(PROJECT, ALICE, alice.getToken());
	}

	@Test
	public void anotherSessionCannotUseTheLease() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		final ProjectLease alice = leases.acquire(PROJECT, ALICE, 0);
		try {
			leases.renew(PROJECT, BOB, alice.getToken());
			fail();
		} catch (final ESNotLockOwnerException expected) {
			// expected
		}
		try {
			leases.check(PROJECT, BOB, alice.getToken());
			fail();
		} catch (final ESNotLockOwnerException expected) {
			// expected
		}
		try {
			leases.release(PROJECT, BOB, alice.getToken());
			fail();
		} catch (final ESNotLockOwnerException expected) {
			// expected
		}
		assertTrue(leases.holds(PROJECT, ALICE));
	}

	@Test
	public void releasingAnEndedOrUnknownLeaseDoesNothing() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		final ProjectLease alice = leases.acquire(PROJECT, ALICE, 0);
		leases.release(PROJECT, ALICE, alice.getToken());
		leases.release(PROJECT, ALICE, alice.getToken());
		leases.release(PROJECT, ALICE, "unknown"); //$NON-NLS-1$
		try {
			leases.renew(PROJECT, ALICE, "unknown"); //$NON-NLS-1$
			fail();
		} catch (final ESLockExpiredException expected) {
			// a token from before a server restart
		}
	}

	@Test
	public void loggingOutEndsTheSessionsLeases() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		leases.acquire(PROJECT, ALICE, 0);
		leases.acquire(OTHER_PROJECT, ALICE, 0);
		final Future<ProjectLease> bob = acquireLater(leases, BOB, LONG);
		waitUntilWaiting(leases, 1);
		leases.releaseAll(ALICE);
		bob.get(LONG, TimeUnit.MILLISECONDS);
		assertFalse(leases.holds(OTHER_PROJECT, ALICE));
	}

	@Test
	public void askingAgainReplacesTheSessionsOwnLease() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		final ProjectLease first = leases.acquire(PROJECT, ALICE, 0);
		final ProjectLease second = leases.acquire(PROJECT, ALICE, 0);
		assertEquals(2, second.getFence());
		try {
			leases.check(PROJECT, ALICE, first.getToken());
			fail();
		} catch (final ESLockExpiredException expected) {
			// expected
		}
		leases.check(PROJECT, ALICE, second.getToken());
	}

	@Test
	public void runUnderLeaseUsesTheSessionsOwnLeaseOrWaits() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		final ProjectLease alice = leases.acquire(PROJECT, ALICE, 0);
		// alice's own plain commit does not wait for her own lease
		assertEquals("ran", leases.runUnderLease(PROJECT, ALICE, 0, new Callable<String>() { //$NON-NLS-1$
			public String call() {
				return "ran"; //$NON-NLS-1$
			}
		}));
		assertTrue(leases.holds(PROJECT, ALICE));
		// bob's plain commit waits in line
		try {
			leases.runUnderLease(PROJECT, BOB, 50, new Callable<String>() {
				public String call() {
					return "ran"; //$NON-NLS-1$
				}
			});
			fail("bob committed under alice's lease"); //$NON-NLS-1$
		} catch (final ESLockTimeoutException expected) {
			// expected
		}
		leases.release(PROJECT, ALICE, alice.getToken());
		leases.runUnderLease(PROJECT, BOB, 0, new Callable<String>() {
			public String call() {
				return "ran"; //$NON-NLS-1$
			}
		});
		// the lease bob took for his commit is released again
		assertFalse(leases.holds(PROJECT, BOB));
	}

	/** The server's own work for a session waits like everybody else, even for the client with the same session. */
	@Test
	public void workOfTheServerWaitsInTheSameLine() throws Exception {
		final ProjectLeaseManager leases = new ProjectLeaseManager(LONG);
		final ProjectLease client = leases.acquire(PROJECT, ALICE, 0);
		try {
			leases.acquireForThread(PROJECT, ALICE, 20);
			fail("the client of the same session holds the project"); //$NON-NLS-1$
		} catch (final ESLockTimeoutException expected) {
			leases.check(PROJECT, ALICE, client.getToken());
		}
		leases.release(PROJECT, ALICE, client.getToken());

		final ProjectLease work = leases.acquireForThread(PROJECT, ALICE, 0);
		assertFalse("maintenance doesn't take it for a client's sync", leases.holds(PROJECT, ALICE)); //$NON-NLS-1$
		assertEquals("ran", leases.runUnderLease(PROJECT, ALICE, 0, () -> "ran")); //$NON-NLS-1$ //$NON-NLS-2$
		// neither the same session nor another one gets in between, and both get their turn
		final Future<ProjectLease> same = acquireLater(leases, ALICE, LONG);
		while (leases.getWaitingCount() < 1) {
			Thread.sleep(1);
		}
		final Future<ProjectLease> other = acquireLater(leases, BOB, LONG);
		while (leases.getWaitingCount() < 2) {
			Thread.sleep(1);
		}
		leases.check(PROJECT, ALICE, work.getToken());
		assertFalse(same.isDone());
		leases.release(PROJECT, ALICE, work.getToken());
		leases.release(PROJECT, ALICE, same.get().getToken());
		leases.release(PROJECT, BOB, other.get().getToken());
		assertEquals(0, leases.getWaitingCount());
	}

	@Test
	public void leaseRoundTripsOverTheWire() {
		final ProjectLease lease = new ProjectLease("t-1", 7, 30000); //$NON-NLS-1$
		final ProjectLease copy = ProjectLease.fromWire(lease.toWire());
		assertEquals("t-1", copy.getToken()); //$NON-NLS-1$
		assertEquals(7, copy.getFence());
		assertEquals(30000, copy.getDurationMs());
	}
}
