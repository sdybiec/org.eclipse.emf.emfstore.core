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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.Concurrently;
import org.eclipse.emf.emfstore.client.test.common.util.Concurrently.Outcome;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.SyncResult;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Two clients sharing a project, as EMFStore behaves today with only update and commit. These tests pin down the
 * behaviour the sync and locking work changes, and check that the harness itself works.
 */
public class TwoClientsTest extends ESTestWithTwoClients {

	private static final int TIMEOUT_SECONDS = 60;
	private static final int SIMULTANEOUS_ROUNDS = 10;

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Test
	public void checkoutsStartConverged() {
		assertConverged();
	}

	@Test
	public void changesFromBothClientsConverge() throws ESException {
		final TestElement fromAlice = alice().addElement("fromAlice"); //$NON-NLS-1$
		alice().commit();

		bob().addElement("fromBob"); //$NON-NLS-1$
		bob().update();
		bob().commit();
		alice().update();

		assertConverged();
		assertNotNull(bob().find(fromAlice, alice()));
		assertEquals(2, alice().getProject().getModelElements().size());
	}

	@Test
	public void commitFromAnOutdatedBaseIsRejected() throws ESException {
		alice().addElement("fromAlice"); //$NON-NLS-1$
		alice().commit();

		bob().addElement("fromBob"); //$NON-NLS-1$
		try {
			bob().commit();
			fail("Bob committed without updating to Alice's version"); //$NON-NLS-1$
		} catch (final ESUpdateRequiredException expected) {
			assertTrue(bob().hasLocalChanges());
		}
	}

	/**
	 * The race the project lease closes: another client commits between this client's update and its commit, so
	 * the commit is rejected even though the client had just updated.
	 */
	@Test
	public void commitBetweenUpdateAndCommitForcesAnotherUpdate() throws ESException {
		bob().addElement("fromBob"); //$NON-NLS-1$
		bob().update();

		alice().addElement("fromAlice"); //$NON-NLS-1$
		alice().commit();

		try {
			bob().commit();
			fail("Bob's commit succeeded although Alice committed after Bob's update"); //$NON-NLS-1$
		} catch (final ESUpdateRequiredException expected) {
			// as today: Bob has to update again
		}

		bob().update();
		bob().commit();
		alice().update();
		assertConverged();
	}

	/**
	 * Without a lock, retrying update and commit has no bound: a client loses every round in which another client
	 * commits between its update and its commit.
	 */
	@Test
	public void retryingSyncCanLoseEveryRound() throws ESException {
		final TestElement shared = alice().addElement("shared"); //$NON-NLS-1$
		alice().commit();
		bob().update();
		final TestElement bobsCopy = bob().find(shared, alice());

		bob().rename(bobsCopy, "renamedByBob"); //$NON-NLS-1$
		final int[] aliceCommits = { 0 };
		final SyncResult result = bob().syncByRetry(3, new Runnable() {
			public void run() {
				alice().addElement("interleaved" + aliceCommits[0]); //$NON-NLS-1$
				commit(alice());
				aliceCommits[0]++;
			}
		});

		assertFalse("Bob's sync should have lost every round", result.isCommitted()); //$NON-NLS-1$
		assertEquals(3, result.getAttempts());
		assertEquals(3, aliceCommits[0]);
		assertTrue(bob().hasLocalChanges());

		final SyncResult retry = bob().syncByRetry(3, null);
		assertTrue(retry.isCommitted());
		assertEquals(1, retry.getAttempts());
		alice().update();
		assertConverged();
	}

	@Test
	public void conflictResolvedWithMineWinsKeepsTheLastWriter() throws ESException {
		final TestElement[] copies = shareOneElement();

		alice().rename(copies[0], "byAlice"); //$NON-NLS-1$
		alice().commit();
		bob().rename(copies[1], "byBob"); //$NON-NLS-1$

		bob().update(ConflictPolicy.MINE_WINS);
		bob().commit();
		alice().update();

		assertConverged();
		assertEquals("byBob", copies[0].getName()); //$NON-NLS-1$
	}

	@Test
	public void conflictResolvedWithTheirsWinKeepsTheFirstWriter() throws ESException {
		final TestElement[] copies = shareOneElement();

		alice().rename(copies[0], "byAlice"); //$NON-NLS-1$
		alice().commit();
		bob().rename(copies[1], "byBob"); //$NON-NLS-1$

		bob().update(ConflictPolicy.THEIRS_WIN);
		assertFalse(bob().hasLocalChanges());
		alice().update();

		assertConverged();
		assertEquals("byAlice", copies[1].getName()); //$NON-NLS-1$
	}

	@Test
	public void deleteAgainstRenameWithMineWins() throws ESException {
		final TestElement[] copies = shareOneElement();
		final ModelElementId id = bob().idOf(copies[1]);

		alice().delete(copies[0]);
		alice().commit();
		bob().rename(copies[1], "byBob"); //$NON-NLS-1$

		bob().update(ConflictPolicy.MINE_WINS);
		bob().commit();
		alice().update();

		assertConverged();
		// The element survives, under its old id, but as new objects on both clients.
		final TestElement alicesCopy = alice().find(id);
		assertNotNull(alicesCopy);
		assertEquals("byBob", alicesCopy.getName()); //$NON-NLS-1$
	}

	@Test
	public void unresolvedConflictFailsTheUpdate() throws ESException {
		final TestElement[] copies = shareOneElement();

		alice().rename(copies[0], "byAlice"); //$NON-NLS-1$
		alice().commit();
		bob().rename(copies[1], "byBob"); //$NON-NLS-1$

		try {
			bob().update(ConflictPolicy.FAIL);
			fail("The update succeeded with an unresolved conflict"); //$NON-NLS-1$
		} catch (final ESException expected) {
			assertEquals("byBob", copies[1].getName()); //$NON-NLS-1$
		}
	}

	/**
	 * Both clients commit from the same base at the same time. The server takes exactly one; the other is told to
	 * update.
	 */
	@Test
	public void simultaneousCommitsFromTheSameBaseAcceptExactlyOne() throws ESException {
		for (int round = 0; round < SIMULTANEOUS_ROUNDS; round++) {
			alice().addElement("fromAlice" + round); //$NON-NLS-1$
			bob().addElement("fromBob" + round); //$NON-NLS-1$

			final List<Outcome<ESPrimaryVersionSpec>> outcomes = Concurrently.run(TIMEOUT_SECONDS,
				commitAction(alice()), commitAction(bob()));

			int accepted = 0;
			for (final Outcome<ESPrimaryVersionSpec> outcome : outcomes) {
				if (outcome.succeeded()) {
					accepted++;
				} else {
					assertTrue("Round " + round + ", unexpected failure: " + outcome, //$NON-NLS-1$ //$NON-NLS-2$
						outcome.getFailure() instanceof ESUpdateRequiredException);
				}
			}
			assertEquals("Round " + round + ", outcomes: " + outcomes, 1, accepted); //$NON-NLS-1$ //$NON-NLS-2$

			final TestClient loser = outcomes.get(0).succeeded() ? bob() : alice();
			final TestClient winner = loser == bob() ? alice() : bob();
			loser.update();
			loser.commit();
			winner.update();
			assertConverged();
		}
		assertEquals(2 * SIMULTANEOUS_ROUNDS, alice().getProject().getModelElements().size());
	}

	@Test
	public void findReturnsNullForAnElementTheOtherClientHasNotSeen() {
		final TestElement unseen = alice().addElement("unseen"); //$NON-NLS-1$
		assertNull(bob().find(unseen, alice()));
	}

	/**
	 * Commits one element from Alice and updates Bob to it.
	 *
	 * @return Alice's copy, then Bob's copy
	 */
	private TestElement[] shareOneElement() throws ESException {
		final TestElement alicesCopy = alice().addElement("shared"); //$NON-NLS-1$
		alice().commit();
		bob().update();
		final TestElement bobsCopy = bob().find(alicesCopy, alice());
		assertNotNull(bobsCopy);
		return new TestElement[] { alicesCopy, bobsCopy };
	}

	private static Callable<ESPrimaryVersionSpec> commitAction(final TestClient client) {
		return new Callable<ESPrimaryVersionSpec>() {
			public ESPrimaryVersionSpec call() throws ESException {
				return client.commit();
			}
		};
	}

	private static void commit(TestClient client) {
		try {
			client.commit();
		} catch (final ESException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
