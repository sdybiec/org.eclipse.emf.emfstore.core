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
package org.eclipse.emf.emfstore.client.exceptions;

import org.eclipse.emf.emfstore.server.exceptions.ESAccessDeniedException;

/**
 * Signing in failed: the user name or password is wrong, there were too many wrong ones, the account is disabled, or no
 * password was given. The message says which. Another user name or password may help, unlike with other
 * {@link ESAccessDeniedException}s.
 *
 * @since 2.10
 */
public class ESLoginFailedException extends ESAccessDeniedException {

	private static final long serialVersionUID = 1L;

	/**
	 * @param message why signing in failed
	 */
	public ESLoginFailedException(String message) {
		super(message);
	}

	/**
	 * @param message why signing in failed
	 * @param cause the cause
	 */
	public ESLoginFailedException(String message, Throwable cause) {
		super(message, cause);
	}
}
