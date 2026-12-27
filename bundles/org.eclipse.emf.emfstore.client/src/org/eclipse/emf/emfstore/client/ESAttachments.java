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
package org.eclipse.emf.emfstore.client;

import java.io.File;
import java.util.List;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESFileTransferException;

/**
 * Files that belong to a project but are not part of its model. The model refers to a file by an id that the application
 * chooses. A file never changes: to replace it, attach the new one with another id. The hash of its content makes a good
 * id.
 * <p>
 * EMFStore keeps a local copy of each file that was attached or received here. Attached files are sent with the next
 * commit or sync, or before by {@link #upload(IProgressMonitor)}.
 * </p>
 *
 * @see ESLocalProject#getAttachments()
 * @since 2.6
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESAttachments {

	/**
	 * Attaches a file. Its content is copied, so the file is no longer needed afterwards.
	 *
	 * @param id the id for the file. It is used as a file name, too.
	 * @param file the file
	 * @throws ESFileTransferException if the file can't be copied
	 */
	void add(String id, File file) throws ESFileTransferException;

	/**
	 * Determines whether there is a local copy of a file, so it can be read without the server.
	 *
	 * @param id the id of the file
	 * @return <code>true</code> if there is a local copy
	 */
	boolean isLocal(String id);

	/**
	 * Returns the local copy of a file. If there is none, it is received from the server first, which needs a session.
	 * Don't change the file.
	 *
	 * @param id the id of the file
	 * @param monitor tracks the transfer and can cancel it; may be <code>null</code>
	 * @return the local copy
	 * @throws ESFileTransferException if the server doesn't have the file or it can't be stored
	 * @throws ESException if the file can't be received
	 */
	File getFile(String id, IProgressMonitor monitor) throws ESException;

	/**
	 * Returns the ids of the attached files that the server has not received yet.
	 *
	 * @return the ids, in the order the files will be sent
	 */
	List<String> getPendingUploads();

	/**
	 * Sends the attached files that the server has not received yet. A commit does that too, but it only logs a failure.
	 * Call this before the commit, so that others don't receive a reference to a file that the server doesn't have.
	 * <p>
	 * After a failure, the first of the {@link #getPendingUploads() pending uploads} is the file that could not be sent.
	 * A file whose local copy is gone can't be sent any more. That is logged, and the others are sent.
	 * </p>
	 *
	 * @param monitor tracks the transfer and can cancel it; may be <code>null</code>
	 * @throws ESException if a file can't be sent
	 */
	void upload(IProgressMonitor monitor) throws ESException;
}
