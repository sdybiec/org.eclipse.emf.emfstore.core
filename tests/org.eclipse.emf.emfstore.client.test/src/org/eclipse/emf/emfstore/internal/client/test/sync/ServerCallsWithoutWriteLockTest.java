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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.Concurrently;
import org.eclipse.emf.emfstore.client.test.common.util.Concurrently.Outcome;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.query.ESHistoryQuery;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Client API calls that only talk to the server, or fetch something to store afterwards, must not
 * hold the write lock while they wait for the server. Each test makes an edit from another thread
 * while the server call is in progress and fails if that edit has to wait for the call to finish.
 */
public class ServerCallsWithoutWriteLockTest extends ESTestWithTwoClients {

	private static final String ONE = "one"; //$NON-NLS-1$
	private static final String TWO = "two"; //$NON-NLS-1$
	private static final int EDIT_TIMEOUT_SECONDS = 10;

	private ConnectionManager originalConnection;
	private final AtomicBoolean editRan = new AtomicBoolean();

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
	public void commitWithoutLogMessageKeepsLaterEdits() throws ESException {
		alice().addElement(ONE);
		editFromAnotherThreadDuring("createVersion"); //$NON-NLS-1$

		alice().getProject().commit(new NullProgressMonitor());

		assertEditRan();
		assertTrue("The element added during the commit is no longer a local change", //$NON-NLS-1$
			alice().hasLocalChanges());
		bob().update();
		assertEquals(1, bob().getProject().getModelElements().size());
	}

	@Test
	public void resolveVersionSpec() throws ESException {
		editFromAnotherThreadDuring("resolveVersionSpec"); //$NON-NLS-1$
		assertNotNull(alice().getProject().resolveVersionSpec(ESVersionSpec.FACTORY.createHEAD(),
			new NullProgressMonitor()));
		assertEditRan();
	}

	@Test
	public void headVersionOfRemoteProject() throws ESException {
		final ESRemoteProject remoteProject = alice().getProject().getRemoteProject();
		editFromAnotherThreadDuring("resolveVersionSpec"); //$NON-NLS-1$
		assertNotNull(remoteProject.getHeadVersion(new NullProgressMonitor()));
		assertEditRan();
	}

	@Test
	public void getBranches() throws ESException {
		editFromAnotherThreadDuring("getBranches"); //$NON-NLS-1$
		assertEquals(1, alice().getProject().getBranches(new NullProgressMonitor()).size());
		assertEditRan();
	}

	@Test
	public void getHistoryInfos() throws ESException {
		final ESPrimaryVersionSpec base = alice().getProject().getBaseVersion();
		final ESHistoryQuery<?> query = ESHistoryQuery.FACTORY.rangeQuery(base, 1, 1, false, false, false,
			false);
		editFromAnotherThreadDuring("getHistoryInfo"); //$NON-NLS-1$
		assertTrue(alice().getProject().getHistoryInfos(query, new NullProgressMonitor()).size() > 0);
		assertEditRan();
	}

	@Test
	public void getRemoteProjects() throws ESException {
		editFromAnotherThreadDuring("getProjectList"); //$NON-NLS-1$
		assertTrue(alice().getSession().getServer().getRemoteProjects(alice().getSession()).size() > 0);
		assertEditRan();
	}

	@Test
	public void checkout() throws ESException {
		final ESRemoteProject remoteProject = alice().getProject().getRemoteProject();
		editFromAnotherThreadDuring("getProject"); //$NON-NLS-1$
		final ESLocalProject checkedOut = remoteProject.checkout("third", alice().getSession(), //$NON-NLS-1$
			new NullProgressMonitor());
		assertEditRan();
		try {
			assertEquals(0, checkedOut.getModelElements().size());
		} finally {
			deleteQuietly(checkedOut);
		}
	}

	@Test
	public void login() throws ESException {
		editFromAnotherThreadDuring("logIn"); //$NON-NLS-1$
		alice().getSession().refresh();
		assertEditRan();
		assertTrue(alice().getSession().isLoggedIn());
	}

	/**
	 * Inside the next call of the given connection method, before it reaches the server, adds an
	 * element to Alice's project from another thread and fails if that edit does not finish in time.
	 */
	private void editFromAnotherThreadDuring(final String connectionMethod) {
		final ESWorkspaceProviderImpl workspace = ESWorkspaceProviderImpl.getInstance();
		originalConnection = workspace.getConnectionManager();
		final ConnectionManager delegate = originalConnection;
		final AtomicBoolean done = new AtomicBoolean();
		workspace.setConnectionManager((ConnectionManager) Proxy.newProxyInstance(
			ConnectionManager.class.getClassLoader(),
			new Class<?>[] { ConnectionManager.class },
			new InvocationHandler() {
				public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
					if (connectionMethod.equals(method.getName()) && done.compareAndSet(false, true)) {
						editFromAnotherThread();
					}
					try {
						return method.invoke(delegate, args);
					} catch (final InvocationTargetException e) {
						throw e.getCause();
					}
				}
			}));
	}

	@SuppressWarnings("unchecked")
	private void editFromAnotherThread() {
		final List<Outcome<TestElement>> outcomes = Concurrently.run(EDIT_TIMEOUT_SECONDS,
			new Callable<TestElement>() {
				public TestElement call() {
					return alice().addElement(TWO);
				}
			});
		assertTrue(String.valueOf(outcomes.get(0).getFailure()), outcomes.get(0).succeeded());
		editRan.set(true);
	}

	private void assertEditRan() {
		assertTrue("The server call was not made", editRan.get()); //$NON-NLS-1$
	}

	private static void deleteQuietly(ESLocalProject project) {
		try {
			project.delete(new NullProgressMonitor());
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final Exception e) {
			// END SUPRESS CATCH EXCEPTION
			// the next test starts from a clean workspace anyway
		}
	}
}
