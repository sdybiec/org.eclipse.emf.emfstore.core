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
 * Thrown when a call needs a part of a project's history that an administrator removed from the server. A local project
 * that is based on such an old version can't be updated any more and has to be checked out again. It keeps the changes
 * that were not sent.
 *
 * @since 2.1
 */
public class ESHistoryTrimmedException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * @param message the reason
	 */
	public ESHistoryTrimmedException(String message) {
		super(message);
	}
}
