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
import static org.junit.Assert.fail;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESProjectRole;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.test.common.util.ProjectUtil;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.server.auth.ESProjectAdminPrivileges;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Project administrators without the privilege {@link ESProjectAdminPrivileges#AssignRoleToOrgUnit} see roles, but can't
 * change them.
 */
public class UserRolesMissingPrivilegeTest extends ProjectAdminTest {

	/** Project administrators may only share projects. */
	@BeforeClass
	public static void beforeClass() {
		startEMFStoreWithPAProperties(ESProjectAdminPrivileges.ShareProject);
	}

	/** Stops the server. */
	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	/** Seeing needs no privilege. */
	@Test
	public void rolesAreOnlyShown() throws ESException {
		final NullProgressMonitor monitor = new NullProgressMonitor();
		ServerUtil.createUser(getSuperUsersession(), getNewUsername());
		makeUserPA();
		ProjectUtil.share(getUsersession(), getLocalProject());
		final ESRemoteProject project = getLocalProject().getRemoteProject();
		project.setUserRole(getSuperUsersession(), getNewUsername(), ESProjectRole.WRITER, monitor);
		try {
			project.setUserRole(getUsersession(), getNewUsername(), ESProjectRole.READER, monitor);
			fail("changed");
		} catch (final AccessControlException expected) {
			// as it should be
		}
		try {
			project.removeUserRole(getUsersession(), getNewUsername(), monitor);
			fail("removed");
		} catch (final AccessControlException expected) {
			// as it should be
		}
		assertEquals(ESProjectRole.WRITER, project.getUserRoles(getUsersession(), monitor).get(getNewUsername()));
	}
}
