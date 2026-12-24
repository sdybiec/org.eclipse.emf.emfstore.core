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

/**
 * The administration interface refuses a request.
 */
public class AdminException extends Exception {

	private static final long serialVersionUID = 1L;
	private final int status;

	/**
	 * @param status the HTTP status
	 * @param message the reason, for the administrator
	 */
	AdminException(int status, String message) {
		super(message);
		this.status = status;
	}

	/**
	 * Returns the HTTP status.
	 *
	 * @return the status
	 */
	int getStatus() {
		return status;
	}
}
