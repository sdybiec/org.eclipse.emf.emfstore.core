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

import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * An update or a sync stopped because local changes conflict with changes of others, and the update callback did not
 * resolve all conflicts. The project is as it was before.
 *
 * @since 2.6
 */
public class ESConflictException extends ESException {

	private static final long serialVersionUID = 1L;

	private final transient ESConflictSet conflicts;

	/**
	 * Constructor.
	 *
	 * @param message the message
	 * @param conflicts the conflicts
	 */
	public ESConflictException(String message, ESConflictSet conflicts) {
		super(message);
		this.conflicts = conflicts;
	}

	/**
	 * Returns the conflicts, to show them. To resolve them, start the update or sync again with a callback that does.
	 *
	 * @return the conflicts
	 */
	public ESConflictSet getConflicts() {
		return conflicts;
	}
}
