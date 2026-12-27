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
 * The server could not be reached, or the connection to it failed.
 *
 * @since 2.6
 */
public class ESConnectionException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * Constructor.
	 *
	 * @param message the message
	 */
	public ESConnectionException(String message) {
		super(message);
	}

	/**
	 * Constructor.
	 *
	 * @param message the message
	 * @param cause the cause
	 */
	public ESConnectionException(String message, Throwable cause) {
		super(message, cause);
	}
}
