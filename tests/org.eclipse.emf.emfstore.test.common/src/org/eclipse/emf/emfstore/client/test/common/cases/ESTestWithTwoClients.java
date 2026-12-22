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
package org.eclipse.emf.emfstore.client.test.common.cases;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.internal.client.model.impl.AdminBrokerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.After;
import org.junit.Before;

/**
 * A test with two clients that share one project on the server.
 * <p>
 * The test's own project is shared first. Then two users, {@code alice} and {@code bob}, each with the writer role on
 * that project, log in and check it out. Each has a session and a checkout of their own, the way two people using
 * two installations would, so a test can drive the steps of both clients in any order and check that they end up
 * with the same model.
 * <p>
 * Both checkouts live in this test's one client workspace and use the in-process mock server, so the test runs
 * fast and needs no network. The server side is EMFStore's real server code.
 */
public abstract class ESTestWithTwoClients extends ESTestWithSharedProject {

	private static final String ALICE = "alice"; //$NON-NLS-1$
	private static final String BOB = "bob"; //$NON-NLS-1$
	private static final String PASSWORD = "secret"; //$NON-NLS-1$

	private final List<ACOrgUnitId> createdUsers = new ArrayList<ACOrgUnitId>();
	private TestClient alice;
	private TestClient bob;

	@Override
	@Before
	public void before() {
		super.before();
		try {
			alice = createClient(ALICE);
			bob = createClient(BOB);
		} catch (final ESException ex) {
			fail(ex.getMessage());
		}
	}

	@Override
	@After
	public void after() {
		try {
			// The clients' sessions are not logged out here: the base class removes every session of this
			// test's server from the workspace.
			final AdminBrokerImpl broker = adminBroker();
			for (final ACOrgUnitId user : createdUsers) {
				broker.deleteUser(user);
			}
		} catch (final ESException ex) {
			fail(ex.getMessage());
		} finally {
			createdUsers.clear();
			super.after();
		}
	}

	/** @return the first client */
	public TestClient alice() {
		return alice;
	}

	/** @return the second client */
	public TestClient bob() {
		return bob;
	}

	/**
	 * Asserts that both clients have committed everything, stand on the same version and hold the same model: the
	 * same model elements, with the same ids and the same contents.
	 */
	public void assertConverged() {
		assertConverged(alice, bob);
	}

	/**
	 * Asserts that two clients have committed everything, stand on the same version and hold the same model.
	 *
	 * @param first a client
	 * @param second another client
	 */
	public static void assertConverged(TestClient first, TestClient second) {
		assertFalse(first + " has uncommitted changes", first.hasLocalChanges()); //$NON-NLS-1$
		assertFalse(second + " has uncommitted changes", second.hasLocalChanges()); //$NON-NLS-1$
		assertEquals("Base versions differ", //$NON-NLS-1$
			first.getProject().getBaseVersion().getIdentifier(),
			second.getProject().getBaseVersion().getIdentifier());
		assertSameModel(first, second);
	}

	/**
	 * Asserts that two clients hold the same model elements, with the same ids and the same contents. Local changes,
	 * versions and the order of the top-level elements, which EMFStore does not record, are not compared.
	 *
	 * @param first a client
	 * @param second another client
	 */
	public static void assertSameModel(TestClient first, TestClient second) {
		final Project firstProject = first.getInternalProject();
		final Project secondProject = second.getInternalProject();
		assertEquals("Model element ids differ", //$NON-NLS-1$
			ids(firstProject), ids(secondProject));
		assertTrue("Model contents differ between " + first + " and " + second, //$NON-NLS-1$ //$NON-NLS-2$
			ModelUtil.areEqual(firstProject, secondProject));
	}

	private static Set<String> ids(Project project) {
		final Set<String> ids = new LinkedHashSet<String>();
		for (final EObject element : project.getAllModelElements()) {
			final ModelElementId id = project.getModelElementId(element);
			ids.add(id == null ? null : id.getId());
		}
		return ids;
	}

	private TestClient createClient(String name) throws ESException {
		final AdminBrokerImpl broker = adminBroker();
		final ACOrgUnitId userId = broker.createUser(name);
		createdUsers.add(userId);
		broker.changeUser(userId, name, PASSWORD);
		broker.addParticipant(sharedProjectId(), userId, Roles.writer());

		final ESUsersession session = getServer().login(name, PASSWORD);
		final ESLocalProject checkout = getLocalProject().getRemoteProject()
			.checkout(name, session, new NullProgressMonitor());
		return new TestClient(name, session, checkout);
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
