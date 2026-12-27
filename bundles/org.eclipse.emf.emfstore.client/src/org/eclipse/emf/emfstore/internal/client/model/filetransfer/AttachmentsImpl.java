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
package org.eclipse.emf.emfstore.internal.client.model.filetransfer;

import java.io.File;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.ProgressMonitorWrapper;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.emf.emfstore.client.ESAttachments;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.server.exceptions.FileTransferException;
import org.eclipse.emf.emfstore.internal.server.model.FileIdentifier;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESFileTransferException;

/**
 * Attachments on top of the file transfer. Files are transferred on the calling thread.
 */
public final class AttachmentsImpl implements ESAttachments {

	private final ProjectSpaceBase projectSpace;
	private final FileTransferManager manager;

	/**
	 * Constructor.
	 *
	 * @param projectSpace the project the files belong to
	 * @param manager the project's file transfer
	 */
	public AttachmentsImpl(ProjectSpaceBase projectSpace, FileTransferManager manager) {
		this.projectSpace = projectSpace;
		this.manager = manager;
	}

	private static FileIdentifier identifier(String id) {
		if (id == null || id.isEmpty()) {
			throw new IllegalArgumentException("An attachment needs an id"); //$NON-NLS-1$
		}
		final FileIdentifier identifier = ModelFactory.eINSTANCE.createFileIdentifier();
		identifier.setIdentifier(id);
		return identifier;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESAttachments#add(java.lang.String, java.io.File)
	 */
	public void add(String id, File file) throws ESFileTransferException {
		manager.addFile(file, identifier(id).getIdentifier());
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESAttachments#isLocal(java.lang.String)
	 */
	public boolean isLocal(String id) {
		return manager.getCache().hasCachedFile(identifier(id));
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESAttachments#getFile(java.lang.String,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public File getFile(String id, IProgressMonitor monitor) throws ESException {
		final FileIdentifier identifier = identifier(id);
		if (!manager.getCache().hasCachedFile(identifier)) {
			final FileDownloadStatus status = FileDownloadStatus.Factory.createNew(projectSpace, identifier);
			run(new FileDownloadJob(status, manager, identifier, false), id, monitor);
		}
		return manager.getCache().getCachedFile(identifier);
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESAttachments#getPendingUploads()
	 */
	public List<String> getPendingUploads() {
		final List<String> ids = new ArrayList<String>();
		for (final FileIdentifier identifier : projectSpace.getWaitingUploads()) {
			ids.add(identifier.getIdentifier());
		}
		return ids;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESAttachments#upload(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void upload(IProgressMonitor monitor) throws ESException {
		final List<String> ids = getPendingUploads();
		final SubMonitor progress = SubMonitor.convert(monitor, ids.size());
		for (final String id : ids) {
			final FileIdentifier identifier = identifier(id);
			if (manager.getCache().hasCachedFile(identifier)) {
				run(new FileUploadJob(manager, identifier, false), id, progress.split(1));
			} else {
				WorkspaceUtil.logWarning(MessageFormat.format(
					"The local copy of the attached file {0} is gone. It will not be sent.", id), null); //$NON-NLS-1$
				manager.removeWaitingUpload(identifier);
			}
		}
	}

	private static void run(FileTransferJob job, String id, IProgressMonitor monitor) throws ESException {
		final IProgressMonitor tracking = monitor == null ? new NullProgressMonitor() : monitor;
		final IStatus result = job.run(new ProgressMonitorWrapper(tracking) {
			@Override
			public void setCanceled(boolean canceled) {
				// a transfer that fails must not cancel what the caller does with this monitor
			}
		});
		final Exception failure = job.getException();
		if (failure instanceof ESException) {
			throw (ESException) failure;
		}
		if (failure != null) {
			throw new FileTransferException(
				MessageFormat.format("The file {0} could not be transferred: {1}", id, failure.getMessage()), //$NON-NLS-1$
				failure);
		}
		if (!result.isOK()) {
			if (tracking.isCanceled()) {
				throw new OperationCanceledException();
			}
			throw new FileTransferException(MessageFormat.format("The file {0} was not transferred", id)); //$NON-NLS-1$
		}
	}
}
