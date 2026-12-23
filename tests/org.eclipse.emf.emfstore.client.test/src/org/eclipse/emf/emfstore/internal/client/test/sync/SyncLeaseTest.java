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
package org.eclipse.emf.emfstore.internal.client.test.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESSyncOptions;
import org.eclipse.emf.emfstore.client.ESSyncResult;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.Concurrently;
import org.eclipse.emf.emfstore.client.test.common.util.Concurrently.Outcome;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.util.ESVoidCallable;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLease;
import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESLockTimeoutException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Two clients syncing through the project lease.
 */
public class SyncLeaseTest extends ESTestWithTwoClients {

	private static final int TIMEOUT_SECONDS = 60;
	private static final int SIMULTANEOUS_ROUNDS = 30;
	private static final long SHORT_WAIT_MS = 200L;
	private static final long BLOCKED_CHECK_MS = 1000L;

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Test
	public void syncUpdatesAndCommitsInOneStep() throws ESException {
		final TestElement fromAlice = alice().addElement("fromAlice"); //$NON-NLS-1$
		final ESSyncResult aliceResult = alice().sync(ConflictPolicy.FAIL);
		assertTrue(aliceResult.isCommitted());
		assertEquals(1, aliceResult.getAttempts());

		bob().addElement("fromBob"); //$NON-NLS-1$
		final ESSyncResult bobResult = bob().sync(ConflictPolicy.FAIL);
		assertTrue(bobResult.isCommitted());
		assertEquals(1, bobResult.getIncomingOperations());
		assertEquals(1, bobResult.getOutgoingOperations());
		assertFalse(bob().hasLocalChanges());

		final ESSyncResult aliceAgain = alice().sync(ConflictPolicy.FAIL);
		assertFalse(aliceAgain.isCommitted());
		assertEquals(1, aliceAgain.getIncomingOperations());
		assertConverged();
		assertNotNull(bob().find(fromAlice, alice()));
	}

	@Test
	public void syncWithoutLocalChangesReleasesTheLease() throws ESException {
		final ESSyncResult result = alice().sync(ConflictPolicy.FAIL);
		assertFalse(result.isCommitted());

		// Alice's lease is gone, so bob does not wait for it to expire.
		bob().addElement("fromBob"); //$NON-NLS-1$
		final ESSyncOptions noWait = new ESSyncOptions().setMaxLeaseWaitMs(0).setMaxAttempts(1);
		assertTrue(bob().sync(noWait, ConflictPolicy.FAIL).isCommitted());
	}

	/**
	 * The race of {@link TwoClientsTest#commitBetweenUpdateAndCommitForcesAnotherUpdate()}, closed: while
	 * alice syncs, bob's plain commit waits for her lease instead of overtaking her.
	 */
	@Test
	public void plainCommitWaitsBehindASync() throws Exception {
		// something for alice to update to, so that her update calls the callback
		bob().addElement("earlier"); //$NON-NLS-1$
		bob().commit();
		alice().addElement("fromAlice"); //$NON-NLS-1$
		bob().addElement("fromBob"); //$NON-NLS-1$

		final ExecutorService executor = Executors.newSingleThreadExecutor();
		final Future<?>[] bobsCommit = new Future<?>[1];
		final boolean[] blockedDuringSync = new boolean[1];
		try {
			final ESSyncOptions options = new ESSyncOptions().setLogMessage("alice") //$NON-NLS-1$
				.setUpdateCallback(new AfterUpdateHook() {
					@Override
					protected void run() {
						// alice holds the lease and has updated: bob commits now
						bobsCommit[0] = executor.submit(new Callable<Object>() {
							public Object call() throws ESException {
								return bob().commit();
							}
						});
						try {
							bobsCommit[0].get(BLOCKED_CHECK_MS, TimeUnit.MILLISECONDS);
						} catch (final TimeoutException expected) {
							blockedDuringSync[0] = true;
							// BEGIN SUPRESS CATCH EXCEPTION
						} catch (final Exception ex) {
							// END SUPRESS CATCH EXCEPTION
							throw new AssertionError("bob's commit failed during alice's sync: " + ex, ex); //$NON-NLS-1$
						}
					}
				});
			final ESSyncResult result = alice().getProject().sync(options, new NullProgressMonitor());

			assertTrue("bob's commit did not wait for alice's lease", blockedDuringSync[0]); //$NON-NLS-1$
			assertTrue(result.isCommitted());
			assertEquals(1, result.getAttempts());
			try {
				bobsCommit[0].get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
				fail("bob committed on a base alice's sync had made outdated"); //$NON-NLS-1$
			} catch (final java.util.concurrent.ExecutionException ex) {
				assertTrue(String.valueOf(ex.getCause()), ex.getCause() instanceof ESUpdateRequiredException);
			}
		} finally {
			executor.shutdownNow();
		}
		bob().sync(ConflictPolicy.FAIL);
		alice().update();
		assertConverged();
	}

	@Test
	@SuppressWarnings("unchecked")
	public void simultaneousSyncsNeverRace() throws ESException {
		for (int round = 0; round < SIMULTANEOUS_ROUNDS; round++) {
			alice().addElement("alice" + round); //$NON-NLS-1$
			bob().addElement("bob" + round); //$NON-NLS-1$
			final List<Outcome<ESSyncResult>> outcomes = Concurrently.run(TIMEOUT_SECONDS,
				syncOf(alice()), syncOf(bob()));
			for (final Outcome<ESSyncResult> outcome : outcomes) {
				assertTrue("round " + round + ": " + outcome, outcome.succeeded()); //$NON-NLS-1$ //$NON-NLS-2$
				assertTrue(outcome.getResult().isCommitted());
				// first come, first served: neither had to start again
				assertEquals(outcome.toString(), 1, outcome.getResult().getAttempts());
			}
		}
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);
		assertConverged();
		assertEquals(2 * SIMULTANEOUS_ROUNDS, alice().getProject().getModelElements().size());
	}

	/**
	 * Both clients' project spaces share the workspace's command stack, and every project space's recorder
	 * reacts to every command. A command must not start while another thread's command runs: before, a
	 * command completing in bob's project space cleared the ids alice's update had reserved for incoming
	 * elements, so alice's copy of an element got a new id and the update failed its checksum.
	 */
	@Test
	public void commandsOnDifferentThreadsRunOneAtATime() throws Exception {
		final CountDownLatch aliceStarted = new CountDownLatch(1);
		final CountDownLatch releaseAlice = new CountDownLatch(1);
		final AtomicBoolean aliceDone = new AtomicBoolean();
		final AtomicBoolean bobRanBeforeAlice = new AtomicBoolean();
		final ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			final Future<?> alices = executor.submit(new Callable<Void>() {
				public Void call() {
					RunESCommand.run(new ESVoidCallable() {
						@Override
						public void run() {
							aliceStarted.countDown();
							try {
								releaseAlice.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
							} catch (final InterruptedException e) {
								Thread.currentThread().interrupt();
							}
							alice().getProject().getModelElements().add(newElement("fromAlice")); //$NON-NLS-1$
							aliceDone.set(true);
						}
					});
					return null;
				}
			});
			assertTrue(aliceStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
			final Future<?> bobs = executor.submit(new Callable<Void>() {
				public Void call() {
					RunESCommand.run(new ESVoidCallable() {
						@Override
						public void run() {
							bobRanBeforeAlice.set(!aliceDone.get());
							bob().getProject().getModelElements().add(newElement("fromBob")); //$NON-NLS-1$
						}
					});
					return null;
				}
			});
			Thread.sleep(SHORT_WAIT_MS);
			assertFalse("bob's command ran while alice's was running", bobs.isDone()); //$NON-NLS-1$
			releaseAlice.countDown();
			alices.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
			bobs.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
			assertFalse(bobRanBeforeAlice.get());
		} finally {
			releaseAlice.countDown();
			executor.shutdownNow();
		}
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);
		alice().sync(ConflictPolicy.FAIL);
		assertConverged();
	}

	private static TestElement newElement(String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(name);
		return element;
	}

	/**
	 * An update that receives several versions at once. With a file-based server that stores its data
	 * somewhere other than files, every version's operations used to go into one file, so this lost all
	 * versions but the last and failed the checksum.
	 */
	@Test
	public void syncReceivesSeveralVersionsAtOnce() throws ESException {
		alice().addElement("a1"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		alice().addElement("a2"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().addElement("b1"); //$NON-NLS-1$

		final ESSyncResult result = bob().sync(ConflictPolicy.FAIL);

		assertEquals(2, result.getIncomingOperations());
		alice().sync(ConflictPolicy.FAIL);
		assertConverged();
		assertEquals(3, alice().getProject().getModelElements().size());
	}

	@Test
	public void syncGivesUpWhenTheLeaseIsNotFreed() throws ESException {
		final ProjectLease held = acquireLease(alice());
		bob().addElement("fromBob"); //$NON-NLS-1$
		try {
			bob().sync(new ESSyncOptions().setMaxLeaseWaitMs(SHORT_WAIT_MS).setMaxAttempts(2).setRetryBackoffMs(0),
				ConflictPolicy.FAIL);
			fail("bob synced while alice held the lease"); //$NON-NLS-1$
		} catch (final ESLockTimeoutException expected) {
			assertTrue(bob().hasLocalChanges());
		}

		connection().releaseProjectLease(sessionOf(alice()), alice().getProjectSpace().getProjectId(),
			held.getToken());
		assertTrue(bob().sync(ConflictPolicy.FAIL).isCommitted());
	}

	@Test
	public void cancelingEndsTheWaitForTheLease() throws ESException {
		final ProjectLease held = acquireLease(alice());
		bob().addElement("fromBob"); //$NON-NLS-1$
		final long start = System.nanoTime();
		try {
			bob().getProject().sync(new ESSyncOptions().setMaxLeaseWaitMs(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS)),
				new NullProgressMonitor() {
					@Override
					public boolean isCanceled() {
						return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) > BLOCKED_CHECK_MS;
					}
				});
			fail("bob synced while alice held the lease"); //$NON-NLS-1$
		} catch (final OperationCanceledException expected) {
			assertTrue(bob().hasLocalChanges());
			assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < BLOCKED_CHECK_MS * 5);
		}

		connection().releaseProjectLease(sessionOf(alice()), alice().getProjectSpace().getProjectId(),
			held.getToken());
		// the canceled sync's place in line comes first, and must not keep the lease
		alice().addElement("fromAlice"); //$NON-NLS-1$
		assertTrue(alice().sync(ConflictPolicy.FAIL).isCommitted());
		assertTrue(bob().sync(ConflictPolicy.FAIL).isCommitted());
	}

	@Test
	public void logoutReleasesTheLease() throws ESException {
		acquireLease(alice());
		alice().getSession().logout();

		bob().addElement("fromBob"); //$NON-NLS-1$
		final ESSyncOptions noWait = new ESSyncOptions().setMaxLeaseWaitMs(SHORT_WAIT_MS).setMaxAttempts(1);
		assertTrue(bob().sync(noWait, ConflictPolicy.FAIL).isCommitted());
	}

	@Test
	public void conflictsAreResolvedByTheSyncsPolicy() throws ESException {
		final TestElement element = alice().addElement("shared"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().update();

		alice().rename(element, "alice's name"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().rename((TestElement) bob().find(element, alice()), "bob's name"); //$NON-NLS-1$

		final ESSyncResult result = bob().sync(ConflictPolicy.MINE_WINS);
		assertTrue(result.isCommitted());
		alice().sync(ConflictPolicy.FAIL);
		assertConverged();
		assertEquals("bob's name", ((TestElement) alice().find(element, alice())).getName()); //$NON-NLS-1$
	}

	private static Callable<ESSyncResult> syncOf(final TestClient client) {
		return new Callable<ESSyncResult>() {
			public ESSyncResult call() throws ESException {
				return client.sync(ConflictPolicy.MINE_WINS);
			}
		};
	}

	private static ConnectionManager connection() {
		return ESWorkspaceProviderImpl.getInstance().getConnectionManager();
	}

	private static org.eclipse.emf.emfstore.internal.server.model.SessionId sessionOf(TestClient client) {
		return client.getProjectSpace().getUsersession().getSessionId();
	}

	private static ProjectLease acquireLease(TestClient client) throws ESException {
		return ProjectLease.fromWire(connection().acquireProjectLease(sessionOf(client),
			client.getProjectSpace().getProjectId(), Long.valueOf(0)));
	}

	/**
	 * An update callback that runs a hook when it is shown the incoming changes, while the sync holds
	 * the lease. An update that finds nothing to fetch calls no callback.
	 */
	private abstract static class AfterUpdateHook implements ESUpdateCallback {

		protected abstract void run();

		public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changes,
			ESModelElementIdToEObjectMapping idToEObjectMapping) {
			run();
			return true;
		}

		public void noChangesOnServer() {
			run();
		}

		public boolean conflictOccurred(ESConflictSet changeConflict,
			org.eclipse.core.runtime.IProgressMonitor monitor) {
			return false;
		}
	}
}
