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
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESSyncOptions;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithSharedProject;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceBinding;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.WorkspaceLocator;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.AdminBrokerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESWorkspaceImpl;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;

import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESLockTimeoutException;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Several named workspaces in one process, as a web application with one workspace per user uses them.
 */
public class MultipleWorkspacesTest extends ESTestWithSharedProject {

	private static final String PASSWORD = "secret"; //$NON-NLS-1$
	private static final long TIMEOUT_SECONDS = 60;
	private static final int ROUNDS = Integer.getInteger("emfstore.test.rounds", 6);

	private final List<ACOrgUnitId> createdUsers = new ArrayList<ACOrgUnitId>();
	private final List<ESWorkspaceProviderImpl> openedWorkspaces = new ArrayList<ESWorkspaceProviderImpl>();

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
		ESWorkspaceProviderImpl.setRequireBinding(null);
		try {
			for (final ESWorkspaceProviderImpl workspace : openedWorkspaces) {
				workspace.dispose();
				deleteDirectory(workspace);
			}
			final AdminBrokerImpl broker = adminBroker();
			for (final ACOrgUnitId user : createdUsers) {
				broker.deleteUser(user);
			}
		} catch (final ESException ex) {
			fail(ex.getMessage());
		} finally {
			openedWorkspaces.clear();
			createdUsers.clear();
			super.after();
		}
	}

	@Test
	public void directoryNamesAreSafeAndDistinct() {
		assertEquals("alice", WorkspaceLocator.toDirectoryName("alice")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("bob_smith-2", WorkspaceLocator.toDirectoryName("bob_smith-2")); //$NON-NLS-1$ //$NON-NLS-2$
		// upper case is escaped, so names that differ only in case never share a directory
		assertEquals("~41lice", WorkspaceLocator.toDirectoryName("Alice")); //$NON-NLS-1$ //$NON-NLS-2$
		final String escaped = WorkspaceLocator.toDirectoryName("../../etc/passwd"); //$NON-NLS-1$
		assertFalse(escaped, escaped.contains("/")); //$NON-NLS-1$
		assertFalse(escaped, escaped.contains(".")); //$NON-NLS-1$
		assertFalse(WorkspaceLocator.toDirectoryName("a\\b").contains("\\")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("j~c3~bcrg", WorkspaceLocator.toDirectoryName("j\u00fcrg")); //$NON-NLS-1$ //$NON-NLS-2$
		try {
			WorkspaceLocator.toDirectoryName(""); //$NON-NLS-1$
			fail("An empty id was accepted"); //$NON-NLS-1$
		} catch (final IllegalArgumentException expected) {
			// expected
		}
	}

	@Test
	public void concurrentFirstAccessCreatesOneWorkspace() throws Exception {
		final String id = "racer"; //$NON-NLS-1$
		final int threads = 8;
		final CountDownLatch start = new CountDownLatch(1);
		final ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			final List<Future<ESWorkspaceProviderImpl>> results = new ArrayList<Future<ESWorkspaceProviderImpl>>();
			for (int i = 0; i < threads; i++) {
				results.add(pool.submit(new Callable<ESWorkspaceProviderImpl>() {
					public ESWorkspaceProviderImpl call() throws Exception {
						start.await();
						return WorkspaceLocator.getWorkspaceById(id);
					}
				}));
			}
			start.countDown();
			final ESWorkspaceProviderImpl first = results.get(0).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
			openedWorkspaces.add(first);
			for (final Future<ESWorkspaceProviderImpl> result : results) {
				assertSame(first, result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void namedWorkspacesKeepTheirFilesApart() throws Exception {
		final Client alice = open("alice"); //$NON-NLS-1$
		final Client bob = open("bob"); //$NON-NLS-1$

		final File root = new File(Configuration.getFileInfo().getWorkspaceDirectory());
		assertTrue(new File(new File(root, "alice"), "workspace.ucw").isFile()); //$NON-NLS-1$ //$NON-NLS-2$
		assertTrue(new File(new File(root, "bob"), "workspace.ucw").isFile()); //$NON-NLS-1$ //$NON-NLS-2$
		assertTrue(new File(new File(root, "alice"), "ps-" + alice.projectSpaceId()).isDirectory()); //$NON-NLS-1$ //$NON-NLS-2$
		assertTrue(new File(new File(root, "bob"), "ps-" + bob.projectSpaceId()).isDirectory()); //$NON-NLS-1$ //$NON-NLS-2$

		// each workspace lists only its own checkout
		assertEquals(1, alice.workspace.getWorkspace().getLocalProjects().size());
		assertEquals(1, bob.workspace.getWorkspace().getLocalProjects().size());
		assertNotSame(alice.workspace.getEditingDomain(), bob.workspace.getEditingDomain());
	}

	@Test
	public void twoUsersInterleavedOnTwoThreads() throws Exception {
		final Client alice = open("alice"); //$NON-NLS-1$
		final Client bob = open("bob"); //$NON-NLS-1$
		// One thread per user: a workspace serves one request at a time (without TED its model is not
		// thread-safe), while the two workspaces sync at the same time.
		final ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			final List<Future<?>> results = new ArrayList<Future<?>>();
			for (final Client client : new Client[] { alice, bob }) {
				results.add(pool.submit(new Callable<Void>() {
					public Void call() throws Exception {
						final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(client.workspace);
						try {
							for (int i = 0; i < ROUNDS; i++) {
								client.client.addElement(client.client.getName() + i);
								client.client.sync(ConflictPolicy.MINE_WINS);
							}
						} finally {
							binding.close();
						}
						return null;
					}
				}));
			}
			for (final Future<?> result : results) {
				result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
			}
			// the pool threads are unbound again after their tasks
			for (int i = 0; i < 2; i++) {
				assertNull(pool.submit(new Callable<ESWorkspaceProviderImpl>() {
					public ESWorkspaceProviderImpl call() {
						return ESWorkspaceProviderImpl.getBoundInstance();
					}
				}).get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
			}
		} finally {
			pool.shutdownNow();
		}
		inside(alice, new Callable<Void>() {
			public Void call() throws Exception {
				alice.client.sync(ConflictPolicy.MINE_WINS);
				return null;
			}
		});
		inside(bob, new Callable<Void>() {
			public Void call() throws Exception {
				bob.client.sync(ConflictPolicy.MINE_WINS);
				return null;
			}
		});
		assertEquals(2 * ROUNDS, alice.client.getInternalProject().getModelElements().size());
		ESTestWithTwoClients.assertConverged(alice.client, bob.client);
	}

	@Test
	public void workerTaskKeepsItsSubmittersWorkspace() throws Exception {
		final Client alice = open("alice"); //$NON-NLS-1$
		final ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			final AtomicReference<ESWorkspaceProviderImpl> seen = new AtomicReference<ESWorkspaceProviderImpl>();
			final Runnable task;
			final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(alice.workspace);
			try {
				task = ESWorkspaceProviderImpl.initRunnable(new Runnable() {
					public void run() {
						seen.set(ESWorkspaceProviderImpl.getInstance());
					}
				});
			} finally {
				binding.close();
			}
			pool.submit(task).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
			assertSame(alice.workspace, seen.get());
			assertNull(pool.submit(new Callable<ESWorkspaceProviderImpl>() {
				public ESWorkspaceProviderImpl call() {
					return ESWorkspaceProviderImpl.getBoundInstance();
				}
			}).get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void aNewThreadDoesNotInheritTheBinding() throws Exception {
		final Client alice = open("alice"); //$NON-NLS-1$
		final AtomicReference<Object> seen = new AtomicReference<Object>("unset"); //$NON-NLS-1$
		final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(alice.workspace);
		try {
			final Thread thread = new Thread(new Runnable() {
				public void run() {
					seen.set(ESWorkspaceProviderImpl.getBoundInstance());
				}
			});
			thread.start();
			thread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
		} finally {
			binding.close();
		}
		assertNull(seen.get());
	}

	@Test
	public void multiWorkspaceModeRejectsAnUnboundThread() throws Exception {
		final Client alice = open("alice"); //$NON-NLS-1$
		ESWorkspaceProviderImpl.setRequireBinding(Boolean.TRUE);
		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		final Thread thread = new Thread(new Runnable() {
			public void run() {
				try {
					ESWorkspaceProviderImpl.getInstance();
				} catch (final IllegalStateException e) {
					failure.set(e);
				}
			}
		});
		thread.start();
		thread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
		assertNotNull("An unbound thread got a workspace", failure.get()); //$NON-NLS-1$

		// a sync still finds its workspace through the project it works on, without a binding
		final ESWorkspaceBinding unbound = ESWorkspaceProviderImpl.bind(null);
		try {
			assertNotNull(alice.client.getProject().sync(new ESSyncOptions(), new NullProgressMonitor()));
		} finally {
			unbound.close();
		}
	}

	@Test
	public void releasingOneSessionKeepsTheWorkspaceForTheOther() throws Exception {
		final Client alice = open("alice"); //$NON-NLS-1$
		final ESWorkspaceProviderImpl workspace = alice.workspace;
		workspace.retain();
		workspace.retain();

		workspace.release();
		assertEquals(0, WorkspaceLocator.disposeUnused(0));
		assertFalse(workspace.isDisposed());
		assertSame(workspace, WorkspaceLocator.find("alice")); //$NON-NLS-1$

		workspace.release();
		assertEquals(0, WorkspaceLocator.disposeUnused(TimeUnit.HOURS.toMillis(1)));
		assertFalse(workspace.isDisposed());
	}

	@Test
	public void reaperDisposesAnUnusedWorkspaceAndANewSessionReusesTheCheckout() throws Exception {
		final Client alice = open("alice"); //$NON-NLS-1$
		inside(alice, new Callable<Void>() {
			public Void call() throws Exception {
				alice.client.addElement("kept"); //$NON-NLS-1$
				alice.client.sync(ConflictPolicy.MINE_WINS);
				alice.client.addElement("local only"); //$NON-NLS-1$
				alice.workspace.getInternalWorkspace().save();
				return null;
			}
		});
		final String projectSpaceId = alice.projectSpaceId();

		// a reaper thread with no binding disposes it
		final AtomicReference<Integer> disposed = new AtomicReference<Integer>();
		final Thread reaper = new Thread(new Runnable() {
			public void run() {
				disposed.set(WorkspaceLocator.disposeUnused(0));
			}
		});
		reaper.start();
		reaper.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
		// other open, unheld workspaces of this JVM may be disposed too
		assertTrue(disposed.get() >= 1);
		assertTrue(alice.workspace.isDisposed());
		assertNull(WorkspaceLocator.find("alice")); //$NON-NLS-1$
		try {
			alice.workspace.getInternalWorkspace();
			fail("A disposed workspace could still be used"); //$NON-NLS-1$
		} catch (final IllegalStateException expected) {
			// expected
		}

		// the next session of the same user opens the checkout from disk, local changes included
		final ESWorkspaceProviderImpl again = WorkspaceLocator.getWorkspaceById("alice"); //$NON-NLS-1$
		openedWorkspaces.add(again);
		assertNotSame(alice.workspace, again);
		final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(again);
		try {
			final List<ESLocalProject> projects = again.getWorkspace().getLocalProjects();
			assertEquals(1, projects.size());
			final ProjectSpaceBase projectSpace = (ProjectSpaceBase) ((ESLocalProjectImpl) projects.get(0))
				.toInternalAPI();
			assertEquals(projectSpaceId, projectSpace.getIdentifier());
			assertSame(again, projectSpace.getWorkspaceProvider());
			assertEquals(2, projectSpace.getProject().getModelElements().size());
			assertTrue(projects.get(0).hasUncommitedChanges());
		} finally {
			binding.close();
		}
	}

	@Test
	public void oneSyncOfAProjectRunsAtATime() throws Exception {
		final Client alice = open("alice"); //$NON-NLS-1$
		final ProjectSpaceBase projectSpace = (ProjectSpaceBase) alice.client.getProjectSpace();
		projectSpace.getSyncLock().lock();
		try {
			final ExecutorService pool = Executors.newSingleThreadExecutor();
			try {
				final Future<Throwable> second = pool.submit(new Callable<Throwable>() {
					public Throwable call() {
						try {
							alice.client.sync(new ESSyncOptions().setMaxLeaseWaitMs(200), ConflictPolicy.MINE_WINS);
							return null;
						} catch (final ESException e) {
							return e;
						}
					}
				});
				assertTrue(second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) instanceof ESLockTimeoutException);
			} finally {
				pool.shutdownNow();
			}
		} finally {
			projectSpace.getSyncLock().unlock();
		}
		// once the first sync is done, the next one runs
		inside(alice, new Callable<Void>() {
			public Void call() throws Exception {
				alice.client.addElement("after"); //$NON-NLS-1$
				assertTrue(alice.client.sync(ConflictPolicy.MINE_WINS).isCommitted());
				return null;
			}
		});
	}

	@Test
	public void instanceFollowsTheBoundWorkspace() throws Exception {
		final Client alice = open("alice"); //$NON-NLS-1$
		final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(alice.workspace);
		try {
			assertSame(alice.workspace.getWorkspace().toInternalAPI(),
				((ESWorkspaceImpl) ESWorkspaceProvider.INSTANCE
					.getWorkspace()).toInternalAPI());
			assertSame(alice.workspace, ESWorkspaceProvider.get());
		} finally {
			binding.close();
		}
		assertNotSame(alice.workspace, ESWorkspaceProvider.get());
	}

	/**
	 * A user's named workspace with a checkout of the shared project.
	 */
	private static final class Client {
		private final ESWorkspaceProviderImpl workspace;
		private final TestClient client;

		Client(ESWorkspaceProviderImpl workspace, TestClient client) {
			this.workspace = workspace;
			this.client = client;
		}

		String projectSpaceId() {
			return client.getProjectSpace().getIdentifier();
		}
	}

	private Client open(final String user) throws Exception {
		final AdminBrokerImpl broker = adminBroker();
		final ACOrgUnitId userId = broker.createUser(user);
		createdUsers.add(userId);
		broker.changeUser(userId, user, PASSWORD);
		broker.addParticipant(sharedProjectId(), userId, Roles.writer());

		final ESWorkspaceProviderImpl defaultWorkspace = ESWorkspaceProviderImpl.getInstance();
		final ESWorkspaceProviderImpl workspace = WorkspaceLocator.getWorkspaceById(user);
		openedWorkspaces.add(workspace);
		// every workspace talks to this test's in-process server
		workspace.setConnectionManager(defaultWorkspace.getConnectionManager());
		workspace.setAdminConnectionManager(defaultWorkspace.getAdminConnectionManager());

		final String projectId = sharedProjectId().getId();
		final TestClient client = insideWorkspace(workspace, new Callable<TestClient>() {
			public TestClient call() throws Exception {
				final ESServer server = workspace.getWorkspace().addServer(ESServer.FACTORY.createServer(
					"localhost", //$NON-NLS-1$
					Integer.parseInt(ServerConfiguration.XML_RPC_PORT_DEFAULT),
					KeyStoreManager.DEFAULT_CERTIFICATE));
				final ESUsersession session = server.login(user, PASSWORD);
				for (final ESRemoteProject remote : server.getRemoteProjects(session)) {
					if (remote.getGlobalProjectId().getId().equals(projectId)) {
						final ESLocalProject checkout = remote.checkout(user, session, new NullProgressMonitor());
						return new TestClient(user, session, checkout);
					}
				}
				throw new AssertionError("Shared project not visible to " + user); //$NON-NLS-1$
			}
		});
		return new Client(workspace, client);
	}

	private static <T> T inside(Client client, Callable<T> work) throws Exception {
		return insideWorkspace(client.workspace, work);
	}

	private static <T> T insideWorkspace(ESWorkspaceProviderImpl workspace, Callable<T> work) throws Exception {
		final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(workspace);
		try {
			return work.call();
		} finally {
			binding.close();
		}
	}

	private static void deleteDirectory(ESWorkspaceProviderImpl workspace) {
		if (workspace.getDirectoryName() == null) {
			return;
		}
		try {
			FileUtils.deleteDirectory(new File(Configuration.getFileInfo().getWorkspaceDirectory(),
				workspace.getDirectoryName()));
		} catch (final IOException e) {
			// a leftover directory only costs disk space in the test workspace
		}
	}

	private ProjectId sharedProjectId() {
		return ESLocalProjectImpl.class.cast(getLocalProject()).toInternalAPI().getProjectId();
	}

	private AdminBrokerImpl adminBroker() throws ESException {
		final ESUsersessionImpl superSession = ESUsersessionImpl.class.cast(getSuperUsersession());
		return new AdminBrokerImpl(superSession.toInternalAPI().getServerInfo(),
			superSession.toInternalAPI().getSessionId());
	}
}
