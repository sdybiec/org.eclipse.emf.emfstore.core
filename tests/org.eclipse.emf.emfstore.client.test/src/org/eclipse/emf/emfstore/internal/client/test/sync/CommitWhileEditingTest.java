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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.Concurrently;
import org.eclipse.emf.emfstore.client.test.common.util.Concurrently.Outcome;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Edits made while a commit's server call runs: the commit sends only what was there when it
 * started, and the later edits stay local changes for the next commit.
 */
public class CommitWhileEditingTest extends ESTestWithTwoClients {

	private static final String ONE = "one"; //$NON-NLS-1$
	private static final String TWO = "two"; //$NON-NLS-1$
	private static final int EDIT_TIMEOUT_SECONDS = 10;

	private ConnectionManager originalConnection;

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	/**
	 * Puts the original connection back. Runs before the superclass's own clean-up.
	 */
	@After
	public void restoreConnection() {
		if (originalConnection != null) {
			ESWorkspaceProviderImpl.getInstance().setConnectionManager(originalConnection);
			originalConnection = null;
		}
	}

	@Test
	public void elementAddedDuringCommitStaysLocal() throws ESException {
		alice().addElement(ONE);
		duringNextCommit(new Runnable() {
			public void run() {
				alice().addElement(TWO);
			}
		});

		final ESPrimaryVersionSpec committed = alice().commit();

		assertEquals(committed.getIdentifier(), alice().getProject().getBaseVersion().getIdentifier());
		assertTrue("The element added during the commit is no longer a local change", //$NON-NLS-1$
			alice().hasLocalChanges());
		assertEquals(2, alice().getProject().getModelElements().size());

		bob().update();
		assertEquals("Bob got the element added during the commit", //$NON-NLS-1$
			1, bob().getProject().getModelElements().size());
		assertEquals(ONE, ((TestElement) bob().getProject().getModelElements().get(0)).getName());

		alice().commit();
		bob().update();
		assertConverged();
	}

	@Test
	public void renameDuringCommitStaysLocal() throws ESException {
		final TestElement element = alice().addElement(ONE);
		final ModelElementId id = alice().idOf(element);
		duringNextCommit(new Runnable() {
			public void run() {
				alice().rename(element, TWO);
			}
		});

		alice().commit();

		assertTrue(alice().hasLocalChanges());
		assertEquals(TWO, element.getName());

		bob().update();
		final TestElement bobsElement = bob().find(id);
		assertNotNull(bobsElement);
		assertEquals("Bob got the rename made during the commit", ONE, bobsElement.getName()); //$NON-NLS-1$

		alice().commit();
		bob().update();
		assertConverged();
		assertEquals(TWO, bobsElement.getName());
	}

	@Test
	public void deleteDuringCommitStaysLocal() throws ESException {
		final TestElement element = alice().addElement(ONE);
		final ModelElementId id = alice().idOf(element);
		duringNextCommit(new Runnable() {
			public void run() {
				alice().delete(element);
			}
		});

		alice().commit();

		assertTrue(alice().hasLocalChanges());
		assertNull(alice().find(id));

		bob().update();
		assertNotNull("Bob did not get the element deleted during the commit", bob().find(id)); //$NON-NLS-1$

		alice().commit();
		bob().update();
		assertConverged();
		assertNull(bob().find(id));
	}

	/**
	 * Under a transactional editing domain the commit used to hold the write lock during the server
	 * call, so an edit from another thread waited until the commit had finished. Here the commit
	 * waits for that edit, so the old behaviour shows up as a timeout.
	 */
	@Test
	public void editFromAnotherThreadDuringCommitDoesNotWait() throws ESException {
		alice().addElement(ONE);
		duringNextCommit(new Runnable() {
			@SuppressWarnings("unchecked")
			public void run() {
				final List<Outcome<TestElement>> outcomes = Concurrently.run(EDIT_TIMEOUT_SECONDS,
					new Callable<TestElement>() {
						public TestElement call() {
							return alice().addElement(TWO);
						}
					});
				assertTrue(String.valueOf(outcomes.get(0).getFailure()), outcomes.get(0).succeeded());
			}
		});

		alice().commit();

		assertTrue(alice().hasLocalChanges());
		assertEquals(2, alice().getProject().getModelElements().size());
		bob().update();
		assertEquals(1, bob().getProject().getModelElements().size());
	}

	@Test
	public void commitWithoutEditsLeavesNoLocalChanges() throws ESException {
		alice().addElement(ONE);
		duringNextCommit(new Runnable() {
			public void run() {
				// no edit
			}
		});

		alice().commit();

		assertFalse(alice().hasLocalChanges());
		bob().update();
		assertConverged();
	}

	/**
	 * Runs the edit on the committing thread inside the next createVersion call, before the
	 * request reaches the server.
	 */
	private void duringNextCommit(final Runnable edit) {
		final ESWorkspaceProviderImpl workspace = ESWorkspaceProviderImpl.getInstance();
		originalConnection = workspace.getConnectionManager();
		final ConnectionManager delegate = originalConnection;
		final AtomicBoolean done = new AtomicBoolean();
		workspace.setConnectionManager((ConnectionManager) Proxy.newProxyInstance(
			ConnectionManager.class.getClassLoader(),
			new Class<?>[] { ConnectionManager.class },
			new InvocationHandler() {
				public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
					if ("createVersion".equals(method.getName()) && done.compareAndSet(false, true)) { //$NON-NLS-1$
						edit.run();
					}
					try {
						return method.invoke(delegate, args);
					} catch (final InvocationTargetException e) {
						throw e.getCause();
					}
				}
			}));
	}
}
