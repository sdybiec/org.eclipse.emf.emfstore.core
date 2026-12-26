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

import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * An {@link org.eclipse.emf.emfstore.client.callbacks.ESCommitCheck ESCommitCheck} did not let a sync commit. The project
 * is up to date, and its changes are still uncommitted.
 *
 * @since 2.4
 */
public class ESCommitRefusedException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * @param message why the changes may not be committed
	 */
	public ESCommitRefusedException(String message) {
		super(message);
	}

	/**
	 * @param message why the changes may not be committed
	 * @param cause the cause
	 */
	public ESCommitRefusedException(String message, Throwable cause) {
		super(message, cause);
	}
}
