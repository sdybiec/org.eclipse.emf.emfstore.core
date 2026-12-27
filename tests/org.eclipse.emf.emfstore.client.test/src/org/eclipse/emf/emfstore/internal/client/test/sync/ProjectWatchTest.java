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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESProjectWatch;
import org.eclipse.emf.emfstore.client.ESServerChangeListener;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.exceptions.ESServerStartFailedException;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithLoggedInUser;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ProjectEventStream;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.AdminBrokerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.LoginService.ActiveSession;
import org.eclipse.emf.emfstore.internal.server.connection.http.ProjectEvents;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.server.auth.ESAuthenticationControlType;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Clients hear from the server that a project changed.
 */
public class ProjectWatchTest extends ESTestWithLoggedInUser {

	private static final String POLL_PROPERTY = "emfstore.watch.pollInterval"; //$NON-NLS-1$
	private static final int HEARTBEAT_MS = 100;
	private static final int TIMEOUT_MS = 20000;
	/** Long enough for an event that must not come. An event takes a few milliseconds. */
	private static final int QUIET_MS = 700;
	private static final int STOP_MS = 3000;
	/** More than the server has threads. */
	private static final int MANY_STREAMS = 210;

	private static final String PASSWORD = "a secret for tests"; //$NON-NLS-1$

	private final List<ESProjectWatch> watches = new ArrayList<ESProjectWatch>();
	private final List<ACOrgUnitId> users = new ArrayList<ACOrgUnitId>();

	/** Remembers what it hears. */
	private static final class Heard implements ESServerChangeListener {
		private final BlockingQueue<String> events = new LinkedBlockingQueue<String>();

		public void newVersion(ESLocalProject project, ESPrimaryVersionSpec version, String author) {
			events.add(version.getIdentifier() + " by " + author); //$NON-NLS-1$
		}

		@Override
		public void projectDeleted(ESLocalProject project) {
			events.add("deleted"); //$NON-NLS-1$
		}

		String next() throws InterruptedException {
			return events.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS);
		}

		String nextUnlessQuiet() throws InterruptedException {
			return events.poll(QUIET_MS, TimeUnit.MILLISECONDS);
		}
	}

	private static ConnectionManager oldConnection;
	private static AdminConnectionManager oldAdminConnection;
	private static String oldPolicy;

	private TestClient alice;
	private TestClient bob;

	@BeforeClass
	public static void beforeClass() throws IOException {
		// the tests' usual connection calls the server directly, and has no events
		final ESWorkspaceProviderImpl workspace = ESWorkspaceProviderImpl.getInstance();
		oldConnection = workspace.getConnectionManager();
		oldAdminConnection = workspace.getAdminConnectionManager();
		workspace.setConnectionManager(new HttpConnectionManager());
		workspace.setAdminConnectionManager(new HttpAdminConnectionManager());
		System.setProperty(ServerConfiguration.EVENTS_HEARTBEAT, String.valueOf(HEARTBEAT_MS));
		start();
		// the users of this test have passwords in the server's data
		oldPolicy = ServerConfiguration.getProperties().getProperty(ServerConfiguration.AUTHENTICATION_POLICY);
		ServerConfiguration.store(Collections.singletonMap(ServerConfiguration.AUTHENTICATION_POLICY,
			ESAuthenticationControlType.model.name()));
		ServerUtil.stopServer();
		start();
	}

	private static void start() {
		try {
			ServerUtil.startServer();
		} catch (final ESServerStartFailedException ex) {
			throw new IllegalStateException(ex);
		}
	}

	@AfterClass
	public static void afterClass() throws IOException {
		System.clearProperty(ServerConfiguration.EVENTS_HEARTBEAT);
		ServerConfiguration.store(Collections.singletonMap(ServerConfiguration.AUTHENTICATION_POLICY, oldPolicy));
		ServerUtil.stopServer();
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(oldConnection);
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(oldAdminConnection);
	}

	@Override
	@Before
	public void before() {
		super.before();
		try {
			getLocalProject().shareProject(getUsersession(), new NullProgressMonitor());
			alice = createClient("alice"); //$NON-NLS-1$
			bob = createClient("bob"); //$NON-NLS-1$
		} catch (final ESException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private TestClient createClient(String name) throws ESException {
		final AdminBrokerImpl broker = admin();
		final ACOrgUnitId user = broker.createUser(name);
		users.add(user);
		broker.changeUser(user, name, PASSWORD);
		broker.addParticipant(((ProjectSpaceBase) getProjectSpace()).getProjectId(), user, Roles.writer());
		final ESUsersession session = getServer().login(name, PASSWORD);
		return new TestClient(name, session,
			getLocalProject().getRemoteProject().checkout(name, session, new NullProgressMonitor()));
	}

	private TestClient alice() {
		return alice;
	}

	private TestClient bob() {
		return bob;
	}

	@Override
	@After
	public void after() {
		System.clearProperty(POLL_PROPERTY);
		System.clearProperty(ServerConfiguration.EVENTS_MAX);
		for (final ESProjectWatch watch : watches) {
			watch.close();
		}
		try {
			for (final ACOrgUnitId user : users) {
				admin().deleteUser(user);
			}
		} catch (final ESException ex) {
			throw new IllegalStateException(ex);
		}
		super.after();
	}

	private static void await(String what, Callable<Boolean> condition) throws Exception {
		final long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
		while (!condition.call()) {
			assertTrue("Not in time: " + what, System.nanoTime() < end); //$NON-NLS-1$
			Thread.sleep(10);
		}
	}

	private Heard watch(TestClient client) throws Exception {
		final Heard heard = new Heard();
		final ESProjectWatch watch = client.getProject().watch(heard);
		watches.add(watch);
		await("connected", watch::isConnected); //$NON-NLS-1$
		return heard;
	}

	private AdminBrokerImpl admin() throws ESException {
		final ESUsersessionImpl session = ESUsersessionImpl.class.cast(getSuperUsersession());
		return new AdminBrokerImpl(session.toInternalAPI().getServerInfo(), session.toInternalAPI().getSessionId());
	}

	private static ACOrgUnitId userOf(TestClient client) {
		return ESUsersessionImpl.class.cast(client.getSession()).toInternalAPI().getACUser().getId();
	}

	private static SessionId sessionOf(TestClient client) {
		return ESUsersessionImpl.class.cast(client.getSession()).toInternalAPI().getSessionId();
	}

	@Test
	public void anotherClientsCommitIsReported() throws Exception {
		final Heard alice = watch(alice());
		bob().addElement("first"); //$NON-NLS-1$
		final int first = bob().commit().getIdentifier();
		assertEquals(first + " by bob", alice.next()); //$NON-NLS-1$
		assertTrue("the watch must not change the project", alice().getProject().getModelElements().isEmpty()); //$NON-NLS-1$

		alice().update();
		bob().addElement("second"); //$NON-NLS-1$
		assertEquals(bob().commit().getIdentifier() + " by bob", alice.next()); //$NON-NLS-1$
		assertNull(alice.nextUnlessQuiet());
	}

	@Test
	public void whatTheProjectDoesItselfIsNotReported() throws Exception {
		bob().addElement("fromBob"); //$NON-NLS-1$
		bob().commit();
		alice().update();
		final Heard alice = watch(alice());
		for (int i = 0; i < 10; i++) {
			alice().addElement("commit" + i); //$NON-NLS-1$
			alice().commit();
			alice().addElement("sync" + i); //$NON-NLS-1$
			alice().sync(ConflictPolicy.FAIL);
		}
		assertNull(alice.nextUnlessQuiet());
	}

	/** What comes in during an update is only news if the update didn't bring it. */
	@Test
	public void newsWaitForARunningUpdate() throws Exception {
		final Heard alice = watch(alice());
		((ProjectSpaceBase) alice().getProjectSpace()).serverActionStarted();
		bob().addElement("received"); //$NON-NLS-1$
		bob().commit();
		assertNull(alice.nextUnlessQuiet());
		alice().update();
		((ProjectSpaceBase) alice().getProjectSpace()).serverActionEnded();
		assertNull(alice.nextUnlessQuiet());

		((ProjectSpaceBase) alice().getProjectSpace()).serverActionStarted();
		bob().addElement("missed"); //$NON-NLS-1$
		final int version = bob().commit().getIdentifier();
		assertNull(alice.nextUnlessQuiet());
		((ProjectSpaceBase) alice().getProjectSpace()).serverActionEnded();
		assertEquals(version + " by bob", alice.next()); //$NON-NLS-1$
	}

	@Test
	public void aVersionFromBeforeTheWatchIsReported() throws Exception {
		bob().addElement("earlier"); //$NON-NLS-1$
		final int version = bob().commit().getIdentifier();
		// nobody sent an event, so the author isn't known
		assertEquals(version + " by null", watch(alice()).next()); //$NON-NLS-1$
	}

	@Test
	public void withoutEventsTheWatchAsksTheServer() throws Exception {
		System.setProperty(POLL_PROPERTY, "100"); //$NON-NLS-1$
		System.setProperty(ServerConfiguration.EVENTS_MAX, "0"); //$NON-NLS-1$
		final Heard alice = new Heard();
		final ESProjectWatch watch = alice().getProject().watch(alice);
		watches.add(watch);
		bob().addElement("fromBob"); //$NON-NLS-1$
		assertEquals(bob().commit().getIdentifier() + " by null", alice.next()); //$NON-NLS-1$
		assertFalse(watch.isConnected());
		assertNull("one version is reported once", alice.nextUnlessQuiet()); //$NON-NLS-1$
	}

	@Test
	public void whoLosesAccessHearsNothing() throws Exception {
		final Heard alice = watch(alice());
		final ProjectId project = alice().getProjectSpace().getProjectId();
		admin().removeParticipant(project, userOf(alice()));
		bob().addElement("secret"); //$NON-NLS-1$
		bob().commit();
		assertNull(alice.nextUnlessQuiet());
		await("disconnected", () -> !watches.get(0).isConnected()); //$NON-NLS-1$
		assertEquals(0, ProjectEvents.getInstance().getCount());
	}

	@Test
	public void theStreamEndsWithTheSession() throws Exception {
		final Heard alice = watch(alice());
		setPassword(alice(), null);
		endSessions(alice());
		await("disconnected", () -> !watches.get(0).isConnected()); //$NON-NLS-1$
		bob().addElement("fromBob"); //$NON-NLS-1$
		final int version = bob().commit().getIdentifier();
		assertNull(alice.nextUnlessQuiet());
		assertNull("the watch must not ask for a password", alice.nextUnlessQuiet()); //$NON-NLS-1$

		setPassword(alice(), PASSWORD);
		alice().getSession().refresh();
		assertEquals(version + " by null", alice.next()); //$NON-NLS-1$
	}

	@Test
	public void withAStoredPasswordTheWatchSignsInAgain() throws Exception {
		final Heard alice = watch(alice());
		endSessions(alice());
		await("disconnected", () -> !watches.get(0).isConnected()); //$NON-NLS-1$
		bob().addElement("fromBob"); //$NON-NLS-1$
		final int version = bob().commit().getIdentifier();
		final String news = alice.next();
		assertTrue(news, news != null && news.startsWith(version + " by ")); //$NON-NLS-1$
	}

	private static void endSessions(TestClient client) {
		EMFStoreController.getInstance().getAccessControl().getLoginService().endSessions(userOf(client));
	}

	private static void setPassword(TestClient client, String password) {
		RunESCommand.run(() -> {
			ESUsersessionImpl.class.cast(client.getSession()).toInternalAPI().setPassword(password);
			return null;
		});
	}

	@Test
	public void aWaitingClientIsNotAnActiveUser() throws Exception {
		watch(alice());
		// once connected, the client asks for the newest version, which does count
		Instant before;
		do {
			before = lastActive("alice"); //$NON-NLS-1$
			Thread.sleep(1000);
		} while (!before.equals(lastActive("alice"))); //$NON-NLS-1$
		Thread.sleep(5 * HEARTBEAT_MS);
		assertEquals(before, lastActive("alice")); //$NON-NLS-1$
		assertTrue(watches.get(0).isConnected());
	}

	private static Instant lastActive(String user) {
		for (final ActiveSession session : EMFStoreController.getInstance().getAccessControl().getLoginService()
			.getActiveSessions()) {
			if (user.equals(session.user())) {
				return session.lastActive();
			}
		}
		return null;
	}

	@Test
	public void aDeletedProjectIsReportedAndKeptLocally() throws Exception {
		final Heard alice = watch(alice());
		alice().addElement("mine"); //$NON-NLS-1$
		getLocalProject().getRemoteProject().delete(getSuperUsersession(), new NullProgressMonitor());
		assertEquals("deleted", alice.next()); //$NON-NLS-1$
		assertNull(alice.nextUnlessQuiet());
		assertFalse(watches.get(0).isConnected());
		assertEquals(1, alice().getProject().getModelElements().size());
		assertTrue(alice().hasLocalChanges());
	}

	/* the server takes the roles away before it says that the project is gone */
	@Test
	public void aDeletionIsReportedAlsoIfItTakesLong() throws Exception {
		final Heard alice = watch(alice());
		final ProjectId project = alice().getProjectSpace().getProjectId();
		ProjectEvents.getInstance().projectDeleting(project);
		admin().removeParticipant(project, userOf(alice()));
		Thread.sleep(5 * HEARTBEAT_MS);
		assertTrue(watches.get(0).isConnected());
		ProjectEvents.getInstance().projectDeleted(project);
		assertEquals("deleted", alice.next()); //$NON-NLS-1$
	}

	@Test
	public void aProjectThatWasNotDeletedIsCheckedAgain() throws Exception {
		watch(alice());
		final ProjectId project = alice().getProjectSpace().getProjectId();
		ProjectEvents.getInstance().projectDeleting(project);
		ProjectEvents.getInstance().projectKept(project);
		admin().removeParticipant(project, userOf(alice()));
		await("disconnected", () -> !watches.get(0).isConnected()); //$NON-NLS-1$
	}

	@Test
	public void closingEndsTheStream() throws Exception {
		final Heard alice = watch(alice());
		assertEquals(1, ProjectEvents.getInstance().getCount());
		watches.get(0).close();
		assertFalse(watches.get(0).isConnected());
		await("the server noticed", () -> ProjectEvents.getInstance().getCount() == 0); //$NON-NLS-1$
		bob().addElement("fromBob"); //$NON-NLS-1$
		bob().commit();
		assertNull(alice.nextUnlessQuiet());
	}

	@Test
	public void aFailingListenerHearsTheNextVersion() throws Exception {
		final Heard alice = new Heard();
		watches.add(alice().getProject().watch((project, version, author) -> {
			alice.newVersion(project, version, author);
			throw new IllegalStateException("a listener's bug"); //$NON-NLS-1$
		}));
		await("connected", watches.get(0)::isConnected); //$NON-NLS-1$
		for (int i = 0; i < 2; i++) {
			bob().addElement("fromBob" + i); //$NON-NLS-1$
			assertEquals(bob().commit().getIdentifier() + " by bob", alice.next()); //$NON-NLS-1$
		}
	}

	@Test
	public void theServerStopsAtOnceAndTheWatchComesBack() throws Exception {
		final Heard alice = watch(alice());
		// a call that runs when the server stops delays that
		Thread.sleep(5 * HEARTBEAT_MS);
		final long start = System.nanoTime();
		ServerUtil.stopServer();
		assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < STOP_MS);
		await("disconnected", () -> !watches.get(0).isConnected()); //$NON-NLS-1$

		start();
		// the sessions ended with the old server; the watch replaces alice's
		getSuperUsersession().refresh();
		bob().getSession().refresh();
		bob().addElement("fromBob"); //$NON-NLS-1$
		final int version = bob().commit().getIdentifier();
		final String news = alice.next();
		assertTrue(news, news != null && news.startsWith(version + " by ")); //$NON-NLS-1$
		await("connected again", watches.get(0)::isConnected); //$NON-NLS-1$
	}

	/** An open stream holds no thread, and the server limits how many there are. */
	@Test
	public void manyStreamsLeaveRoomForCalls() throws Exception {
		System.setProperty(ServerConfiguration.EVENTS_MAX, String.valueOf(MANY_STREAMS));
		final ConnectionManager connections = ESWorkspaceProviderImpl.getInstance().getConnectionManager();
		final ProjectId project = alice().getProjectSpace().getProjectId();
		final List<ProjectEventStream> streams = new ArrayList<ProjectEventStream>();
		try {
			for (int i = 0; i < MANY_STREAMS; i++) {
				streams.add(connections.openEvents(sessionOf(alice()), project));
			}
			try {
				streams.add(connections.openEvents(sessionOf(alice()), project));
				throw new AssertionError("more streams than allowed"); //$NON-NLS-1$
			} catch (final IOException expected) {
				assertEquals("HTTP 503", expected.getMessage()); //$NON-NLS-1$
			}
			bob().addElement("fromBob"); //$NON-NLS-1$
			final int version = bob().commit().getIdentifier();
			for (final ProjectEventStream stream : streams) {
				ProjectEventStream.Event event = stream.next();
				while (event.kind() == ProjectEventStream.Kind.HEARTBEAT) {
					event = stream.next();
				}
				assertEquals(version, event.version());
			}
		} finally {
			for (final ProjectEventStream stream : streams) {
				stream.close();
			}
		}
		await("the server noticed", () -> ProjectEvents.getInstance().getCount() == 0); //$NON-NLS-1$
	}
}
