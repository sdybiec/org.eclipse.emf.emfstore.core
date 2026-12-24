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
package org.eclipse.emf.emfstore.server.accesscontrol.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Map;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESProjectRole;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.ProjectUtil;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidInputException;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.server.auth.ESProjectAdminPrivileges;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUnknownUserException;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The roles of users for a project, through {@link ESRemoteProject}.
 */
public class UserRolesTest extends ProjectAdminTest {

	private static final NullProgressMonitor MONITOR = new NullProgressMonitor();

	/** A call that is expected to fail. */
	private interface Call {
		void run() throws ESException;
	}

	/** Project administrators may change roles. */
	@BeforeClass
	public static void beforeClass() {
		startEMFStoreWithPAProperties(ESProjectAdminPrivileges.ShareProject,
			ESProjectAdminPrivileges.AssignRoleToOrgUnit);
	}

	/** Stops the server. */
	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@After
	@Override
	public void after() {
		try {
			ServerUtil.deleteGroup(getSuperUsersession(), getNewGroupName());
		} catch (final ESException ex) {
			fail(ex.getMessage());
		}
		super.after();
	}

	private ESRemoteProject share(ESUsersession session) throws ESException {
		ProjectUtil.share(session, getLocalProject());
		return getLocalProject().getRemoteProject();
	}

	private ProjectId projectId() {
		return getProjectSpace().getProjectId();
	}

	private static void assertRefused(Call call) throws ESException {
		try {
			call.run();
			fail("allowed");
		} catch (final AccessControlException expected) {
			// as it should be
		}
	}

	private static void assertUnknown(String name, Call call) throws ESException {
		try {
			call.run();
			fail("found");
		} catch (final ESUnknownUserException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains(name));
		}
	}

	/** Each role replaces the one before, and is gone after its removal. */
	@Test
	public void aServerAdministratorGivesChangesAndRemovesRoles() throws ESException {
		ServerUtil.createUser(getSuperUsersession(), getNewUsername());
		final ESRemoteProject project = share(getSuperUsersession());
		final Map<String, ESProjectRole> before = project.getUserRoles(getSuperUsersession(), MONITOR);
		assertFalse(before.containsKey(getNewUsername()));

		for (final ESProjectRole role : new ESProjectRole[] { ESProjectRole.READER, ESProjectRole.ADMINISTRATOR,
			ESProjectRole.WRITER, ESProjectRole.WRITER, ESProjectRole.READER }) {
			project.setUserRole(getSuperUsersession(), getNewUsername(), role, MONITOR);
			assertEquals(role, project.getUserRoles(getSuperUsersession(), MONITOR).get(getNewUsername()));
		}
		project.removeUserRole(getSuperUsersession(), getNewUsername(), MONITOR);
		assertEquals(before, project.getUserRoles(getSuperUsersession(), MONITOR));
		// nothing left to remove
		project.removeUserRole(getSuperUsersession(), getNewUsername(), MONITOR);
	}

	/** The user isn't in any of the administrator's projects yet, so only the exact name finds the user. */
	@Test
	public void aProjectAdministratorGivesARoleToAUserWhoIsNotListed() throws ESException {
		ServerUtil.createUser(getSuperUsersession(), getNewUsername());
		makeUserPA();
		final ESRemoteProject project = share(getUsersession());
		assertEquals(null, ServerUtil.getUser(getUsersession(), getNewUsername()));

		project.setUserRole(getUsersession(), getNewUsername(), ESProjectRole.WRITER, MONITOR);
		final Map<String, ESProjectRole> roles = project.getUserRoles(getUsersession(), MONITOR);
		assertEquals(ESProjectRole.WRITER, roles.get(getNewUsername()));
		assertEquals(ESProjectRole.ADMINISTRATOR, roles.get(getUser()));

		project.setUserRole(getUsersession(), getNewUsername(), ESProjectRole.READER, MONITOR);
		assertEquals(ESProjectRole.READER, project.getUserRoles(getUsersession(), MONITOR).get(getNewUsername()));
		project.removeUserRole(getUsersession(), getNewUsername(), MONITOR);
		assertFalse(project.getUserRoles(getUsersession(), MONITOR).containsKey(getNewUsername()));
	}

	/** Nor can a project administrator step down, but giving the role again is no change. */
	@Test
	public void onlyAServerAdministratorChangesAProjectAdministrator() throws ESException {
		ServerUtil.createUser(getSuperUsersession(), getNewUsername());
		makeUserPA();
		final ESRemoteProject project = share(getUsersession());
		project.setUserRole(getUsersession(), getNewUsername(), ESProjectRole.ADMINISTRATOR, MONITOR);
		project.setUserRole(getUsersession(), getNewUsername(), ESProjectRole.ADMINISTRATOR, MONITOR);

		for (final String name : new String[] { getNewUsername(), getUser() }) {
			assertRefused(() -> project.setUserRole(getUsersession(), name, ESProjectRole.READER, MONITOR));
			assertRefused(() -> project.removeUserRole(getUsersession(), name, MONITOR));
			assertEquals(ESProjectRole.ADMINISTRATOR, project.getUserRoles(getUsersession(), MONITOR).get(name));
		}
		project.setUserRole(getSuperUsersession(), getNewUsername(), ESProjectRole.READER, MONITOR);
		assertEquals(ESProjectRole.READER, project.getUserRoles(getUsersession(), MONITOR).get(getNewUsername()));
	}

	/** A writer is no administrator, and an administrator of one project is none of another. */
	@Test
	public void othersMayNeitherSeeNorChangeRoles() throws ESException {
		ServerUtil.createUser(getSuperUsersession(), getNewUsername());
		makeUserPA();
		final ESRemoteProject project = share(getSuperUsersession());
		for (int i = 0; i < 2; i++) {
			assertRefused(() -> project.getUserRoles(getUsersession(), MONITOR));
			assertRefused(() -> project.setUserRole(getUsersession(), getUser(), ESProjectRole.ADMINISTRATOR, MONITOR));
			assertRefused(() -> project.removeUserRole(getUsersession(), ServerUtil.superUser(), MONITOR));
			// doesn't tell whether there is such a user
			assertRefused(() -> project.setUserRole(getUsersession(), "nobody", ESProjectRole.READER, MONITOR));
			project.setUserRole(getSuperUsersession(), getUser(), ESProjectRole.WRITER, MONITOR);
		}
	}

	/** An unknown user has an exception of its own. A group isn't a user. */
	@Test
	public void unknownUsersAreReported() throws ESException {
		final ACOrgUnitId group = ServerUtil.createGroup(getSuperUsersession(), getNewGroupName());
		final ESRemoteProject project = share(getSuperUsersession());
		getSuperAdminBroker().addParticipant(projectId(), group, Roles.writer());
		for (final String name : new String[] { "nobody", getNewGroupName() }) {
			assertUnknown(name,
				() -> project.setUserRole(getSuperUsersession(), name, ESProjectRole.READER, MONITOR));
			assertUnknown(name, () -> project.removeUserRole(getSuperUsersession(), name, MONITOR));
			assertFalse(project.getUserRoles(getSuperUsersession(), MONITOR).containsKey(name));
		}
	}

	/** Roles for other projects stay, although a user has one role object for all projects of a kind. */
	@Test
	public void rolesForOtherProjectsStay() throws ESException {
		ServerUtil.createUser(getSuperUsersession(), getNewUsername());
		final ESRemoteProject first = share(getSuperUsersession());
		final ESRemoteProject second = share(getSuperUsersession());
		first.setUserRole(getSuperUsersession(), getNewUsername(), ESProjectRole.WRITER, MONITOR);
		second.setUserRole(getSuperUsersession(), getNewUsername(), ESProjectRole.WRITER, MONITOR);

		first.setUserRole(getSuperUsersession(), getNewUsername(), ESProjectRole.READER, MONITOR);
		assertEquals(ESProjectRole.READER, first.getUserRoles(getSuperUsersession(), MONITOR).get(getNewUsername()));
		assertEquals(ESProjectRole.WRITER, second.getUserRoles(getSuperUsersession(), MONITOR).get(getNewUsername()));
		first.removeUserRole(getSuperUsersession(), getNewUsername(), MONITOR);
		assertEquals(ESProjectRole.WRITER, second.getUserRoles(getSuperUsersession(), MONITOR).get(getNewUsername()));
	}

	/** A server administrator stays one, whatever roles for projects come and go. */
	@Test
	public void aServerAdministratorStaysOne() throws ESException {
		makeUserSA();
		final ESRemoteProject project = share(getSuperUsersession());
		assertFalse(project.getUserRoles(getSuperUsersession(), MONITOR).containsKey(getUser()));
		project.setUserRole(getSuperUsersession(), getUser(), ESProjectRole.READER, MONITOR);
		project.removeUserRole(getSuperUsersession(), getUser(), MONITOR);
		assertTrue(hasServerAdminRole(ServerUtil.getUser(getSuperUsersession(), getUser()).getId()));
		project.getUserRoles(getUsersession(), MONITOR);
	}

	/** The calls for a project don't make anyone a server administrator. */
	@Test
	public void serverAdministratorIsNoRoleForAProject() throws ESException {
		final ACOrgUnitId user = ServerUtil.createUser(getSuperUsersession(), getNewUsername());
		makeUserPA();
		share(getUsersession());
		try {
			ESWorkspaceProviderImpl.getInstance().getAdminConnectionManager().setUserRole(getSessionId(), projectId(),
				getNewUsername(), Roles.serverAdmin());
			fail("allowed");
		} catch (final InvalidInputException expected) {
			assertFalse(hasServerAdminRole(user));
		}
	}
}
