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

import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithSharedProject;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceBinding;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.WorkspaceLocator;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.AdminBrokerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;

/**
 * Tests with users that each have their own named workspace, and so their own editing domain and command stack,
 * all checked out from one shared project on an in-process server.
 */
public abstract class NamedWorkspacesTestCase extends ESTestWithSharedProject {

	protected static final String PASSWORD = "secret"; //$NON-NLS-1$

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

	/**
	 * Remembers a workspace a test opened itself, so that it is disposed after the test.
	 *
	 * @param workspace the workspace
	 */
	protected void opened(ESWorkspaceProviderImpl workspace) {
		openedWorkspaces.add(workspace);
	}

	protected static final class Client {
		final ESWorkspaceProviderImpl workspace;
		final TestClient client;

		Client(ESWorkspaceProviderImpl workspace, TestClient client) {
			this.workspace = workspace;
			this.client = client;
		}

		String projectSpaceId() {
			return client.getProjectSpace().getIdentifier();
		}
	}

	protected Client open(final String user) throws Exception {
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

	protected static <T> T inside(Client client, Callable<T> work) throws Exception {
		return insideWorkspace(client.workspace, work);
	}

	protected static <T> T insideWorkspace(ESWorkspaceProviderImpl workspace, Callable<T> work) throws Exception {
		final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(workspace);
		try {
			return work.call();
		} finally {
			binding.close();
		}
	}

	protected static void deleteDirectory(ESWorkspaceProviderImpl workspace) {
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

	protected ProjectId sharedProjectId() {
		return ESLocalProjectImpl.class.cast(getLocalProject()).toInternalAPI().getProjectId();
	}

	protected AdminBrokerImpl adminBroker() throws ESException {
		final ESUsersessionImpl superSession = ESUsersessionImpl.class.cast(getSuperUsersession());
		return new AdminBrokerImpl(superSession.toInternalAPI().getServerInfo(),
			superSession.toInternalAPI().getSessionId());
	}
}
