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
 * A commit, update or sync was refused because the local project holds changes that EMFStore could not record.
 * <p>
 * The local copy no longer matches its recorded changes, so syncing it would end in a checksum error on this
 * client or on others. The cause is the original recording failure. To recover, delete the local project and
 * check it out again; changes made since the last commit are lost.
 *
 * @since 1.10
 */
public class ESUnrecordedChangesException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * Constructor.
	 *
	 * @param message the message
	 * @param cause the original recording failure
	 */
	public ESUnrecordedChangesException(String message, Throwable cause) {
		super(message, cause);
	}
}
