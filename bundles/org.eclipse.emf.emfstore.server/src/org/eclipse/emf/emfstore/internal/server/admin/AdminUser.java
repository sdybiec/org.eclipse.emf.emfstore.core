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
package org.eclipse.emf.emfstore.internal.server.admin;

import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;

/**
 * Who sent a request to the administration interface.
 *
 * @param name the name for the audit log
 * @param administrator whether the user may do everything, and not only operate the server
 * @param account the account that administrative calls run with
 */
record AdminUser(String name, boolean administrator, ACUser account) {
}
