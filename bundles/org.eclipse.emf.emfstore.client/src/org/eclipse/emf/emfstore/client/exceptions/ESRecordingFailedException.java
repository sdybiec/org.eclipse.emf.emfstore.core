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

/**
 * EMFStore could not record a change made by a command, so the change cannot be sent to the server.
 * <p>
 * With a transactional editing domain the command's changes have been rolled back, and the local project is
 * unchanged by it: {@link #isRolledBack()} is {@code true}. Without one, the changes stay in the model, and commit,
 * update and sync of the project refuse to run, throwing {@link ESUnrecordedChangesException}, because the local
 * copy no longer matches its recorded changes.
 *
 * @since 1.10
 */
public class ESRecordingFailedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final boolean rolledBack;

	/**
	 * Constructor.
	 *
	 * @param message the message
	 * @param rolledBack whether the command's changes were rolled back
	 * @param cause the failure in the recorder
	 */
	public ESRecordingFailedException(String message, boolean rolledBack, Throwable cause) {
		super(message, cause);
		this.rolledBack = rolledBack;
	}

	/**
	 * @return whether the command's changes were rolled back, leaving the local project as it was before it
	 */
	public boolean isRolledBack() {
		return rolledBack;
	}
}
