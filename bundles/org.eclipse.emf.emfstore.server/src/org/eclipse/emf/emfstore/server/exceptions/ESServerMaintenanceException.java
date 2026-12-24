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
 * Thrown when a call would change the server's data while the server is in maintenance. The caller keeps its local
 * changes and may try again later. Reading goes on.
 *
 * @since 2.1
 */
public class ESServerMaintenanceException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * @param message the reason
	 */
	public ESServerMaintenanceException(String message) {
		super(message);
	}
}
