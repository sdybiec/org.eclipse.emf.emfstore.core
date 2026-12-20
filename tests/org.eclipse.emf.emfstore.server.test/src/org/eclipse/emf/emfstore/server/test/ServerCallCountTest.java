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

import static org.eclipse.emf.emfstore.client.test.common.util.ProjectUtil.share;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESSyncOptions;
import org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithLoggedInUser;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Counts the HTTP calls a client makes, from the JDK's own request log, so that round trips do not creep back. A
 * client with a valid session must not log in again before each call.
 */
public class ServerCallCountTest extends ESTestWithLoggedInUser {

	private static final String LOG_IN = "logIn"; //$NON-NLS-1$
	private static final String RESOLVE = "resolveVersionSpec"; //$NON-NLS-1$
	private static final Pattern REQUEST = Pattern.compile("POST /emfstore/v1/\\w+/(\\w+)"); //$NON-NLS-1$
	private static final List<String> CALLS = Collections.synchronizedList(new ArrayList<String>());
	private static final Logger LOGGER = Logger.getLogger("sun.net.www.protocol.http.HttpURLConnection"); //$NON-NLS-1$
	private static final Handler HANDLER = new Handler() {
		@Override
		public void publish(LogRecord record) {
			final Matcher matcher = REQUEST.matcher(String.valueOf(record.getMessage()));
			if (matcher.find()) {
				CALLS.add(matcher.group(1));
			}
		}

		@Override
		public void flush() {
			// nothing buffered
		}

		@Override
		public void close() {
			// nothing to release
		}
	};
	private static Level previousLevel;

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
		previousLevel = LOGGER.getLevel();
		LOGGER.setLevel(Level.ALL);
		LOGGER.addHandler(HANDLER);
	}

	@Override
	@After
	public void after() {
		LOGGER.removeHandler(HANDLER);
		LOGGER.setLevel(previousLevel);
		super.after();
	}

	private static List<String> calls() {
		synchronized (CALLS) {
			final List<String> result = new ArrayList<String>(CALLS);
			CALLS.clear();
			return result;
		}
	}

	private static List<String> assertNoLogin(String operation, String expectedCall) {
		final List<String> calls = calls();
		assertTrue(operation + " made no " + expectedCall + " call: " + calls, calls.contains(expectedCall)); //$NON-NLS-1$ //$NON-NLS-2$
		assertTrue(operation + " logged in again: " + calls, !calls.contains(LOG_IN)); //$NON-NLS-1$
		return calls;
	}

	@Test
	public void validSessionIsReused() throws Exception {
		share(getUsersession(), getLocalProject());
		final ESLocalProject other = getLocalProject().getRemoteProject().checkout("other", //$NON-NLS-1$
			new NullProgressMonitor());
		calls();

		Add.toProject(getLocalProject(), Create.testElement("a")); //$NON-NLS-1$
		getLocalProject().commit(new NullProgressMonitor());
		assertEquals(Arrays.asList(RESOLVE, "createVersion"), //$NON-NLS-1$
			assertNoLogin("commit", "createVersion")); //$NON-NLS-1$ //$NON-NLS-2$

		other.update(new NullProgressMonitor());
		assertEquals(Arrays.asList(RESOLVE, "getChanges"), //$NON-NLS-1$
			assertNoLogin("update", "getChanges")); //$NON-NLS-1$ //$NON-NLS-2$

		Add.toProject(other, Create.testElement("b")); //$NON-NLS-1$
		other.sync(new ESSyncOptions(), new NullProgressMonitor());
		assertEquals(Arrays.asList("acquireProjectLease", RESOLVE, "createVersionWithLease", //$NON-NLS-1$ //$NON-NLS-2$
			"releaseProjectLease"), //$NON-NLS-1$
			assertNoLogin("sync", "createVersionWithLease")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(2, other.getModelElements().size());
	}

	@Test
	public void sessionUnknownToARestartedServerLogsInOnce() throws Exception {
		share(getUsersession(), getLocalProject());
		restartEMFStore();
		calls();

		Add.toProject(getLocalProject(), Create.testElement("a")); //$NON-NLS-1$
		getLocalProject().commit(new NullProgressMonitor());

		final List<String> calls = calls();
		assertEquals("logged in once after the restart: " + calls, 1, Collections.frequency(calls, LOG_IN)); //$NON-NLS-1$
		assertTrue(calls.toString(), calls.contains("createVersion")); //$NON-NLS-1$
		assertEquals(1, getLocalProject().getBaseVersion().getIdentifier());
	}

	/**
	 * Another client commits after the head check, while this client's user inspects the changes: the server refuses
	 * the commit, the callback updates, and the commit is sent again.
	 */
	@Test
	public void commitRefusedByTheServerUpdatesAndRetries() throws Exception {
		share(getUsersession(), getLocalProject());
		final ESLocalProject other = getLocalProject().getRemoteProject().checkout("other", //$NON-NLS-1$
			new NullProgressMonitor());
		Add.toProject(getLocalProject(), Create.testElement("a")); //$NON-NLS-1$
		Add.toProject(other, Create.testElement("b")); //$NON-NLS-1$

		final AtomicInteger inspections = new AtomicInteger();
		final AtomicInteger outOfDate = new AtomicInteger();
		final ESCommitCallback callback = new ESCommitCallback() {
			public boolean inspectChanges(ESLocalProject project, ESChangePackage changePackage,
				ESModelElementIdToEObjectMapping idToEObjectMapping) {
				if (inspections.getAndIncrement() == 0) {
					try {
						other.commit(new NullProgressMonitor());
					} catch (final ESException e) {
						throw new IllegalStateException(e);
					}
				}
				return true;
			}

			public boolean baseVersionOutOfDate(ESLocalProject project, IProgressMonitor monitor) {
				outOfDate.incrementAndGet();
				try {
					project.update(monitor);
				} catch (final ESException e) {
					throw new IllegalStateException(e);
				}
				return true;
			}

			public void noLocalChanges(ESLocalProject project) {
				// there are changes
			}
		};
		getLocalProject().commit("a", callback, new NullProgressMonitor()); //$NON-NLS-1$

		assertEquals(1, outOfDate.get());
		assertEquals("changes presented again after the update", 2, inspections.get()); //$NON-NLS-1$
		assertEquals(2, getLocalProject().getBaseVersion().getIdentifier());
		assertEquals(2, getLocalProject().getModelElements().size());
		assertTrue(!getLocalProject().hasUncommitedChanges());
	}

	/** Without a callback that updates, a refused commit fails as an outdated base always has. */
	@Test
	public void commitRefusedByTheServerFailsWithoutUpdate() throws Exception {
		share(getUsersession(), getLocalProject());
		final ESLocalProject other = getLocalProject().getRemoteProject().checkout("other", //$NON-NLS-1$
			new NullProgressMonitor());
		Add.toProject(getLocalProject(), Create.testElement("a")); //$NON-NLS-1$
		Add.toProject(other, Create.testElement("b")); //$NON-NLS-1$

		final ESCommitCallback callback = new ESCommitCallback() {
			public boolean inspectChanges(ESLocalProject project, ESChangePackage changePackage,
				ESModelElementIdToEObjectMapping idToEObjectMapping) {
				try {
					other.commit(new NullProgressMonitor());
				} catch (final ESException e) {
					throw new IllegalStateException(e);
				}
				return true;
			}

			public boolean baseVersionOutOfDate(ESLocalProject project, IProgressMonitor monitor) {
				return false;
			}

			public void noLocalChanges(ESLocalProject project) {
				// there are changes
			}
		};
		try {
			getLocalProject().commit("a", callback, new NullProgressMonitor()); //$NON-NLS-1$
			fail("the server accepted a commit on an outdated base"); //$NON-NLS-1$
		} catch (final ESUpdateRequiredException expected) {
			// as before
		}
		assertEquals(0, getLocalProject().getBaseVersion().getIdentifier());
		assertTrue(getLocalProject().hasUncommitedChanges());
	}
}
