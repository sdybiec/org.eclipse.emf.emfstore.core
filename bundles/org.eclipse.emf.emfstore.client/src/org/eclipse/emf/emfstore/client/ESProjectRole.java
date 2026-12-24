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
package org.eclipse.emf.emfstore.client;

/**
 * What a user may do with a project.
 *
 * @see ESRemoteProject#getUserRoles(ESUsersession, org.eclipse.core.runtime.IProgressMonitor)
 * @since 2.1
 */
public enum ESProjectRole {

	/** May check out the project, update it and look at its history. */
	READER,

	/** May also commit. */
	WRITER,

	/** May also delete the project, and change its users' roles if the server allows project administrators that. */
	ADMINISTRATOR
}
