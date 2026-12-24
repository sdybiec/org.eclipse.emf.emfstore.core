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
package org.eclipse.emf.emfstore.server.exceptions;

/**
 * Thrown when a call names a user the server doesn't have. A server that takes its users from LDAP knows a user only
 * after the first login.
 *
 * @since 2.1
 */
public class ESUnknownUserException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * @param message the reason
	 */
	public ESUnknownUserException(String message) {
		super(message);
	}
}
