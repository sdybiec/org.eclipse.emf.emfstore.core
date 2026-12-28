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

import java.io.File;

import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * A replica can't keep its model in the folder it was given, see
 * {@link org.eclipse.emf.emfstore.client.ESReplicaOptions#setFolder(File) ESReplicaOptions.setFolder}.
 *
 * @since 2.10
 */
public class ESReplicaFolderException extends ESException {

	private static final long serialVersionUID = 1L;

	private final File folder;
	private final boolean inUse;

	/**
	 * Another replica uses the folder.
	 *
	 * @param message the message
	 * @param folder the folder
	 */
	public ESReplicaFolderException(String message, File folder) {
		super(message);
		this.folder = folder;
		inUse = true;
	}

	/**
	 * The folder can't be created or written to.
	 *
	 * @param message the message
	 * @param folder the folder
	 * @param cause the cause
	 */
	public ESReplicaFolderException(String message, File folder, Throwable cause) {
		super(message, cause);
		this.folder = folder;
		inUse = false;
	}

	/**
	 * @return the folder
	 */
	public File getFolder() {
		return folder;
	}

	/**
	 * @return <code>true</code> if another replica uses the folder, <code>false</code> if it can't be created or written to
	 */
	public boolean isInUse() {
		return inUse;
	}
}
