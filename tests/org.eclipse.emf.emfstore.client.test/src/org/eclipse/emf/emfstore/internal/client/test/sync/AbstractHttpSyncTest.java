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

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.exceptions.ESServerStartFailedException;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithLoggedInUser;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.AdminBrokerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.server.auth.ESAuthenticationControlType;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;

/**
 * Two users, alice and bob, share a project over a real connection. The usual test connection has no events.
 */
public abstract class AbstractHttpSyncTest extends ESTestWithLoggedInUser {

	/** How often the server sends a sign of life to a watching client. */
	static final int HEARTBEAT_MS = 100;
	static final int TIMEOUT_MS = 20000;
	static final String PASSWORD = "a secret for tests"; //$NON-NLS-1$

	private final List<ACOrgUnitId> users = new ArrayList<ACOrgUnitId>();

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

	static void start() {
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

	TestClient createClient(String name) throws ESException {
		final AdminBrokerImpl broker = admin();
		final ACOrgUnitId user = broker.createUser(name);
		users.add(user);
		broker.changeUser(user, name, PASSWORD);
		broker.addParticipant(((ProjectSpaceBase) getProjectSpace()).getProjectId(), user, Roles.writer());
		final ESUsersession session = getServer().login(name, PASSWORD);
		return new TestClient(name, session,
			getLocalProject().getRemoteProject().checkout(name, session, new NullProgressMonitor()));
	}

	TestClient alice() {
		return alice;
	}

	TestClient bob() {
		return bob;
	}

	@Override
	@After
	public void after() {
		try {
			for (final ACOrgUnitId user : users) {
				admin().deleteUser(user);
			}
		} catch (final ESException ex) {
			throw new IllegalStateException(ex);
		}
		super.after();
	}

	static void await(String what, Callable<Boolean> condition) throws Exception {
		final long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
		while (!condition.call()) {
			assertTrue("Not in time: " + what, System.nanoTime() < end); //$NON-NLS-1$
			Thread.sleep(10);
		}
	}

	AdminBrokerImpl admin() throws ESException {
		final ESUsersessionImpl session = ESUsersessionImpl.class.cast(getSuperUsersession());
		return new AdminBrokerImpl(session.toInternalAPI().getServerInfo(), session.toInternalAPI().getSessionId());
	}

	static ACOrgUnitId userOf(TestClient client) {
		return ESUsersessionImpl.class.cast(client.getSession()).toInternalAPI().getACUser().getId();
	}

	static SessionId sessionOf(TestClient client) {
		return ESUsersessionImpl.class.cast(client.getSession()).toInternalAPI().getSessionId();
	}

	static void endSessions(TestClient client) {
		EMFStoreController.getInstance().getAccessControl().getLoginService().endSessions(userOf(client));
	}
}
