/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Maximilian Koegel - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.exceptions;

import org.eclipse.emf.emfstore.client.exceptions.ESConflictException;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ChangeConflictSet;

/**
 * Exception that represents that there are conflicting changes.
 *
 * @author koegel
 */
@SuppressWarnings("serial")
public class ChangeConflictException extends ESConflictException {

	private final ChangeConflictSet changeConflict;

	/**
	 * Constructor.
	 *
	 * @param changeConflict
	 *            the {@link ChangeConflictSet} leading to the conflict
	 */
	public ChangeConflictException(ChangeConflictSet changeConflict) {
		this(Messages.ChangeConflictException_ConflictDetected, changeConflict);
	}

	/**
	 * Constructor.
	 *
	 * @param message
	 *            a error message
	 * @param conflictSet
	 *            the {@link org.eclipse.emf.emfstore.internal.server.impl.api.ESConflictSetImpl} leading to the
	 *            conflict
	 */
	public ChangeConflictException(String message, ChangeConflictSet conflictSet) {
		super(message, conflictSet.toAPI());
		changeConflict = conflictSet;
	}

	/**
	 * Returns the change conflict.
	 *
	 * @return the change conflict that caused the exception
	 */
	public ChangeConflictSet getChangeConflict() {
		return changeConflict;
	}
}
