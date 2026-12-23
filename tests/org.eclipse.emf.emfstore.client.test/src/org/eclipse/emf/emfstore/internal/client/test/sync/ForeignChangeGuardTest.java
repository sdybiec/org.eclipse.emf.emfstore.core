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
import static org.junit.Assume.assumeFalse;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.emfstore.client.exceptions.ESForeignChangeException;
import org.eclipse.emf.emfstore.client.observer.ESExceptionObserver;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.ESSyncResult;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.ExclusiveReader;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.ForeignChangeMode;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests that an update stops, and puts the local copy back as it was, when a listener changes the model
 * while EMFStore applies incoming changes. Such a change is neither recorded nor sent, so without the guard
 * it surfaces later as a checksum error.
 */
public class ForeignChangeGuardTest extends ESTestWithTwoClients {

	private static final String RENAMED_A = "A renamed by alice"; //$NON-NLS-1$
	private static final String DERIVED_B = "B derived from A"; //$NON-NLS-1$

	private ModelElementId idA;
	private ModelElementId idB;
	private ModelElementId idC;

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Override
	@Before
	public void before() {
		super.before();
		try {
			final TestElement a = alice().addElement("A"); //$NON-NLS-1$
			final TestElement b = alice().addElement("B"); //$NON-NLS-1$
			idA = alice().idOf(a);
			idB = alice().idOf(b);
			alice().commit();
			bob().update();
			// bob has a change of his own that an update must keep
			idC = bob().idOf(bob().addElement("C")); //$NON-NLS-1$
		} catch (final ESException ex) {
			fail(ex.getMessage());
		}
	}

	@Override
	@After
	public void after() {
		Configuration.getClientBehavior().setForeignChangeMode(null);
		super.after();
	}

	/**
	 * Renames B whenever A gets alice's new name, the way an application keeps derived values in step.
	 */
	public static class RenamingListener extends AdapterImpl {
		private final TestElement derived;
		private final boolean deferDuringUpdate;
		private final TestClient client;

		RenamingListener(TestClient client, TestElement derived, boolean deferDuringUpdate) {
			this.client = client;
			this.derived = derived;
			this.deferDuringUpdate = deferDuringUpdate;
		}

		@Override
		public void notifyChanged(Notification notification) {
			if (notification.getFeature() != TestmodelPackage.Literals.TEST_ELEMENT__NAME
				|| !RENAMED_A.equals(notification.getNewValue())) {
				return;
			}
			final Runnable rename = new Runnable() {
				public void run() {
					derived.setName(DERIVED_B);
				}
			};
			if (deferDuringUpdate && client.getProject().isApplyingChanges()) {
				client.getProject().runAfterIncomingChanges(rename);
			} else {
				rename.run();
			}
		}
	}

	private RenamingListener listenOnBob(boolean defer) {
		final TestElement bobA = bob().find(idA);
		final RenamingListener listener = new RenamingListener(bob(), (TestElement) bob().find(idB), defer);
		bobA.eAdapters().add(listener);
		return listener;
	}

	private void aliceRenamesA() throws ESException {
		alice().rename((TestElement) alice().find(idA), RENAMED_A);
		alice().commit();
	}

	private void assertBobUnchanged() {
		assertEquals("A", ((TestElement) bob().find(idA)).getName()); //$NON-NLS-1$
		assertEquals("B", ((TestElement) bob().find(idB)).getName()); //$NON-NLS-1$
		final TestElement c = bob().find(idC);
		assertNotNull("bob's local element was lost", c); //$NON-NLS-1$
		assertEquals("C", c.getName()); //$NON-NLS-1$
		assertTrue("bob's local changes were lost", bob().hasLocalChanges()); //$NON-NLS-1$
		assertEquals(1, bob().getProjectSpace().getLocalChangePackage().size());
		assertFalse(bob().getProject().isApplyingChanges());
	}

	private ESForeignChangeException updateExpectingForeignChange() {
		try {
			bob().update();
		} catch (final ESForeignChangeException ex) {
			return ex;
		} catch (final ESException ex) {
			throw new AssertionError("expected a foreign change, got " + ex, ex); //$NON-NLS-1$
		}
		throw new AssertionError("the update did not stop"); //$NON-NLS-1$
	}

	private void assertReported(ESForeignChangeException ex) {
		assertEquals(RenamingListener.class.getName(), ex.getChangedBy());
		assertEquals("applying incoming changes", ex.getStep()); //$NON-NLS-1$
		assertEquals("name", ex.getChangedFeature()); //$NON-NLS-1$
		assertTrue(ex.getChangedElement(), ex.getChangedElement().contains(idB.getId()));
		assertTrue(ex.getMessage(), ex.getMessage().contains(RenamingListener.class.getName()));
	}

	private void removeListenerAndConverge(RenamingListener listener) throws ESException {
		((TestElement) bob().find(idA)).eAdapters().remove(listener);
		bob().update();
		bob().commit();
		alice().update();
		assertConverged();
		assertEquals(RENAMED_A, ((TestElement) bob().find(idA)).getName());
		assertEquals("B", ((TestElement) bob().find(idB)).getName()); //$NON-NLS-1$
		assertNotNull(alice().find(idC));
	}

	@Test
	public void strictModeStopsTheUpdateAndKeepsTheLocalCopy() throws ESException {
		Configuration.getClientBehavior().setForeignChangeMode(ForeignChangeMode.STRICT);
		final RenamingListener listener = listenOnBob(false);
		aliceRenamesA();

		assertReported(updateExpectingForeignChange());
		assertBobUnchanged();

		removeListenerAndConverge(listener);
	}

	@Test
	public void reportModeStopsTheUpdateAndKeepsTheLocalCopy() throws ESException {
		Configuration.getClientBehavior().setForeignChangeMode(ForeignChangeMode.REPORT);
		final RenamingListener listener = listenOnBob(false);
		aliceRenamesA();

		assertReported(updateExpectingForeignChange());
		assertBobUnchanged();

		removeListenerAndConverge(listener);
	}

	@Test
	public void reportIsTheDefault() {
		Configuration.getClientBehavior().setForeignChangeMode(null);
		assertEquals(ForeignChangeMode.REPORT, Configuration.getClientBehavior().getForeignChangeMode());
	}

	@Test
	public void deferredChangeBecomesALocalChange() throws ESException {
		listenOnBob(true);
		aliceRenamesA();

		bob().update();

		assertEquals(RENAMED_A, ((TestElement) bob().find(idA)).getName());
		assertEquals(DERIVED_B, ((TestElement) bob().find(idB)).getName());
		assertNotNull(bob().find(idC));
		// C plus the derived rename
		assertEquals(2, bob().getProjectSpace().getLocalChangePackage().size());

		bob().commit();
		alice().update();
		assertConverged();
		assertEquals(DERIVED_B, ((TestElement) alice().find(idB)).getName());
	}

	@Test
	public void syncCommitsTheDeferredChangeInTheSameSync() throws ESException {
		listenOnBob(true);
		aliceRenamesA();

		final ESSyncResult result = bob().sync(ConflictPolicy.FAIL);

		assertTrue(result.isCommitted());
		// C plus the derived rename
		assertEquals(2, result.getOutgoingOperations());
		assertFalse(bob().hasLocalChanges());
		alice().update();
		assertConverged();
		assertEquals(DERIVED_B, ((TestElement) alice().find(idB)).getName());
	}

	@Test
	public void runAfterIncomingChangesRunsAtOnceOutsideAnUpdate() {
		final TestElement b = bob().find(idB);
		bob().getProject().runAfterIncomingChanges(new Runnable() {
			public void run() {
				b.setName(DERIVED_B);
			}
		});
		assertEquals(DERIVED_B, b.getName());
		assertEquals(2, bob().getProjectSpace().getLocalChangePackage().size());
	}

	@Test
	public void anErrorWhileApplyingStopsTheUpdateEvenIfAnObserverHandlesIt() throws ESException {
		final ESExceptionObserver swallowAll = new ESExceptionObserver() {
			public boolean handleError(RuntimeException exception) {
				return true;
			}
		};
		final AdapterImpl failing = new AdapterImpl() {
			@Override
			public void notifyChanged(Notification notification) {
				if (RENAMED_A.equals(notification.getNewValue())) {
					throw new IllegalStateException("listener failed"); //$NON-NLS-1$
				}
			}
		};
		ESWorkspaceProviderImpl.getObserverBus().register(swallowAll);
		((TestElement) bob().find(idA)).eAdapters().add(failing);
		try {
			aliceRenamesA();
			try {
				bob().update();
				fail("the update did not stop"); //$NON-NLS-1$
			} catch (final ESException expected) {
				assertEquals("listener failed", rootCause(expected).getMessage()); //$NON-NLS-1$
			}
			assertBobUnchanged();
		} finally {
			ESWorkspaceProviderImpl.getObserverBus().unregister(swallowAll);
			((TestElement) bob().find(idA)).eAdapters().remove(failing);
		}
		bob().update();
		assertEquals(RENAMED_A, ((TestElement) bob().find(idA)).getName());
	}

	@Test
	public void withTheGuardOffAChecksumErrorStillKeepsTheLocalCopy() {
		Configuration.getClientBehavior().setForeignChangeMode(ForeignChangeMode.OFF);
		listenOnBob(false);
		try {
			aliceRenamesA();
			bob().update();
			fail("the update did not stop"); //$NON-NLS-1$
		} catch (final ESForeignChangeException ex) {
			fail("the guard is off: " + ex.getMessage()); //$NON-NLS-1$
		} catch (final ESException expected) {
			// the checksum error
		}
		assertBobUnchanged();
	}

	private static Throwable rootCause(Throwable throwable) {
		Throwable cause = throwable;
		while (cause.getCause() != null && cause.getCause() != cause) {
			cause = cause.getCause();
		}
		return cause;
	}

	/**
	 * On reading A's new name, changes B from another thread while the update is still applying, and waits
	 * for that thread.
	 */
	public static class OtherThreadListener extends AdapterImpl {
		static final String THREAD_NAME = "intruder"; //$NON-NLS-1$
		private final TestElement derived;
		private Throwable failure;

		OtherThreadListener(TestElement derived) {
			this.derived = derived;
		}

		@Override
		public void notifyChanged(Notification notification) {
			if (notification.getFeature() != TestmodelPackage.Literals.TEST_ELEMENT__NAME
				|| !RENAMED_A.equals(notification.getNewValue())) {
				return;
			}
			final Thread intruder = new Thread(new Runnable() {
				public void run() {
					try {
						derived.setName(DERIVED_B);
						// BEGIN SUPRESS CATCH EXCEPTION
					} catch (final RuntimeException e) {
						// END SUPRESS CATCH EXCEPTION
						failure = e;
					}
				}
			}, THREAD_NAME);
			intruder.start();
			try {
				intruder.join(10000);
			} catch (final InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	private void changeFromAnotherThreadStopsTheUpdate() throws ESException {
		// under a transactional editing domain the other thread waits for the update's write transaction
		assumeFalse(ESWorkspaceProviderImpl.getInstance().getEditingDomain()
			.getCommandStack() instanceof ExclusiveReader);
		final TestElement bobA = bob().find(idA);
		final OtherThreadListener listener = new OtherThreadListener((TestElement) bob().find(idB));
		bobA.eAdapters().add(listener);
		aliceRenamesA();

		final ESForeignChangeException ex = updateExpectingForeignChange();
		assertEquals("thread " + OtherThreadListener.THREAD_NAME, ex.getChangedBy()); //$NON-NLS-1$
		assertEquals("applying incoming changes", ex.getStep()); //$NON-NLS-1$
		assertEquals("name", ex.getChangedFeature()); //$NON-NLS-1$
		assertTrue(ex.getMessage(), ex.getMessage().contains("one thread at a time")); //$NON-NLS-1$
		// the other thread learns at once that its change was not allowed
		assertTrue(String.valueOf(listener.failure), listener.failure instanceof IllegalStateException);
		assertTrue(listener.failure.getMessage(), listener.failure.getMessage().contains(
			OtherThreadListener.THREAD_NAME));
		assertBobUnchanged();

		bobA.eAdapters().remove(listener);
		bob().update();
		bob().commit();
		alice().update();
		assertConverged();
		assertEquals("B", ((TestElement) bob().find(idB)).getName()); //$NON-NLS-1$
	}

	@Test
	public void changeFromAnotherThreadStopsTheUpdateAndKeepsTheLocalCopy() throws ESException {
		changeFromAnotherThreadStopsTheUpdate();
	}

	@Test
	public void changeFromAnotherThreadStopsTheUpdateEvenWithTheGuardOff() throws ESException {
		Configuration.getClientBehavior().setForeignChangeMode(ForeignChangeMode.OFF);
		changeFromAnotherThreadStopsTheUpdate();
	}
}
