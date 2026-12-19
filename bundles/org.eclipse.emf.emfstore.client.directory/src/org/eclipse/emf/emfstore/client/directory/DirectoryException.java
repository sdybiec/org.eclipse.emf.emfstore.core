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
package org.eclipse.emf.emfstore.client.directory;

/**
 * Thrown when a change to a project's folder tree is refused, for example because a name is taken.
 * Nothing is changed when it is thrown.
 */
public class DirectoryException extends Exception {

	private static final long serialVersionUID = 1L;

	/**
	 * @param message what was refused and why
	 */
	public DirectoryException(String message) {
		super(message);
	}
}
