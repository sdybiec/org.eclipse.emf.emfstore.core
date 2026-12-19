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
 * Thrown when a project lease is no longer held: it ran out, its session ended or the server restarted. The caller should start its sync again.
 *
 * @since 1.10
 */
public class ESLockExpiredException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * @param message the reason
	 */
	public ESLockExpiredException(String message) {
		super(message);
	}
}
