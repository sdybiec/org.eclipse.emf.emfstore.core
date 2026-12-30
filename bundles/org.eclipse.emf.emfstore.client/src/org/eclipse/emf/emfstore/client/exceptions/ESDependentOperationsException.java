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
 * Some of the local operations were to be committed or undone without the others, but they can't be separated: one of
 * them needs another, or the model would not stay the same without them in between. Nothing was changed or sent.
 *
 * @since 2.12
 */
public class ESDependentOperationsException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * Constructor.
	 *
	 * @param message the message
	 */
	public ESDependentOperationsException(String message) {
		super(message);
	}

	/**
	 * Constructor.
	 *
	 * @param message the message
	 * @param cause why the operations can't be separated
	 */
	public ESDependentOperationsException(String message, Throwable cause) {
		super(message, cause);
	}
}
