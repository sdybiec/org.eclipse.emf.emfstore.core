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
import static org.junit.Assume.assumeFalse;

import java.util.List;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.exceptions.ESRecordingFailedException;
import org.eclipse.emf.emfstore.client.exceptions.ESUnrecordedChangesException;
import org.eclipse.emf.emfstore.client.handler.ESOperationModifier;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.OperationRecorderConfig;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.util.ExclusiveReader;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests that a change EMFStore fails to record is never lost silently. Under a transactional editing domain the
 * command is rolled back; without one the command fails and the project refuses to sync until checked out again.
 * Either way the failure no longer surfaces later as a checksum error.
 */
public class RecordingFailureTest extends ESTestWithTwoClients {

	private static final String LOST = "lost"; //$NON-NLS-1$
	private static final String KEPT = "kept"; //$NON-NLS-1$

	/**
	 * Fails once, the next time a command's operations are handed on, the way a bug in the recorder would.
	 */
	private static final class FailOnce implements ESOperationModifier {
		private boolean armed = true;

		public List<AbstractOperation> modify(List<AbstractOperation> operations, Command command) {
			if (armed) {
				armed = false;
				throw new IllegalStateException("injected recording failure"); //$NON-NLS-1$
			}
			return operations;
		}
	}

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Override
	@After
	public void after() {
		config(alice()).setOperationModifier(null);
		config(alice()).setForceCommands(false);
		super.after();
	}

	private static OperationRecorderConfig config(TestClient client) {
		return ((ProjectSpaceBase) client.getProjectSpace()).getOperationManager().getRecorderConfig();
	}

	private static boolean transactional() {
		return ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack() instanceof ExclusiveReader;
	}

	private static boolean contains(TestClient client, String name) {
		for (final EObject element : client.getInternalProject().getModelElements()) {
			if (element instanceof TestElement && name.equals(((TestElement) element).getName())) {
				return true;
			}
		}
		return false;
	}

	private ESRecordingFailedException addElementExpectingFailure() {
		config(alice()).setOperationModifier(new FailOnce());
		try {
			alice().addElement(LOST);
			fail("the command should fail when its changes cannot be recorded"); //$NON-NLS-1$
			return null;
		} catch (final ESRecordingFailedException ex) {
			assertNotNull(ex.getCause());
			return ex;
		}
	}

	@Test
	public void underTransactionsTheCommandIsRolledBack() throws ESException {
		assumeTransactional(true);
		alice().addElement("base"); //$NON-NLS-1$
		alice().commit();
		bob().update();

		final ESRecordingFailedException ex = addElementExpectingFailure();

		assertTrue(ex.isRolledBack());
		assertFalse(contains(alice(), LOST));
		assertFalse(alice().hasLocalChanges());
		assertNull(((ProjectSpaceBase) alice().getProjectSpace()).getUnrecordedChangesCause());
	}

	@Test
	public void underTransactionsRecordingResumesAndSyncs() throws ESException {
		assumeTransactional(true);
		addElementExpectingFailure();

		// the next command is recorded normally and reaches the other client, checksum and all
		alice().addElement(KEPT);
		alice().sync(ConflictPolicy.FAIL);
		bob().update();

		assertTrue(contains(bob(), KEPT));
		assertFalse(contains(bob(), LOST));
		assertEquals(alice().getInternalProject().getModelElements().size(),
			bob().getInternalProject().getModelElements().size());
	}

	@Test
	public void withoutTransactionsTheProjectRefusesToSync() throws ESException {
		assumeTransactional(false);
		alice().addElement("base"); //$NON-NLS-1$
		alice().commit();

		final ESRecordingFailedException ex = addElementExpectingFailure();

		assertFalse(ex.isRolledBack());
		assertTrue(contains(alice(), LOST));
		assertNotNull(((ProjectSpaceBase) alice().getProjectSpace()).getUnrecordedChangesCause());
		expectRefusal("commit", new Step() { //$NON-NLS-1$
			public void run() throws ESException {
				alice().commit();
			}
		});
		expectRefusal("update", new Step() { //$NON-NLS-1$
			public void run() throws ESException {
				alice().update();
			}
		});
		expectRefusal("sync", new Step() { //$NON-NLS-1$
			public void run() throws ESException {
				alice().sync(ConflictPolicy.FAIL);
			}
		});
	}

	@Test
	public void withoutTransactionsAChangeOutsideACommandBlocksSync() throws ESException {
		assumeTransactional(false);
		config(alice()).setForceCommands(true);

		// a direct change, which this project's configuration requires to run in a command
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(LOST);
		try {
			alice().getInternalProject().getModelElements().add(element);
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException expected) {
			// END SUPRESS CATCH EXCEPTION
			// the caller of a change outside a command gets the failure; in production it is only logged
		}

		assertNotNull(((ProjectSpaceBase) alice().getProjectSpace()).getUnrecordedChangesCause());
		expectRefusal("commit", new Step() { //$NON-NLS-1$
			public void run() throws ESException {
				alice().commit();
			}
		});
	}

	/** A step that must be refused. */
	private interface Step {
		void run() throws ESException;
	}

	private static void expectRefusal(String what, Step step) throws ESException {
		try {
			step.run();
			fail(what + " should be refused while the project holds unrecorded changes"); //$NON-NLS-1$
		} catch (final ESUnrecordedChangesException expected) {
			assertNotNull(expected.getCause());
		}
	}

	private static void assumeTransactional(boolean expected) {
		assumeFalse(transactional() != expected);
	}
}
