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
 * Thrown when a commit or an update is refused because the server's content of the base version differs from what the local
 * project was based on. Either only one of them was upgraded to a new version of the model, or an older state of the project
 * was restored on the server. Nothing was changed, and the local project keeps its changes.
 *
 * @since 2.2
 */
public class ESDifferentBaseVersionException extends ESException {

	private static final long serialVersionUID = 1L;

	/**
	 * @param message the reason
	 */
	public ESDifferentBaseVersionException(String message) {
		super(message);
	}
}
