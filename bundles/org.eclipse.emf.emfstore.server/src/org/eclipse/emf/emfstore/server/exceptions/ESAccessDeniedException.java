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
 * The server refused a call: the user may not do this, or the session ended, see {@link #isSessionExpired()}. If the user
 * name or password is wrong, clients throw the subclass {@code ESLoginFailedException}, since 2.10.
 *
 * @since 2.6
 */
public class ESAccessDeniedException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * Constructor.
	 *
	 * @param message the message
	 */
	public ESAccessDeniedException(String message) {
		super(message);
	}

	/**
	 * Constructor.
	 *
	 * @param message the message
	 * @param cause the cause
	 */
	public ESAccessDeniedException(String message, Throwable cause) {
		super(message, cause);
	}

	/**
	 * Determines whether the server refused the call because the session has ended. The user has to sign in again then.
	 *
	 * @return <code>true</code> if the session has ended
	 */
	public boolean isSessionExpired() {
		return false;
	}
}
