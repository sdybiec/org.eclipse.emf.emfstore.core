/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * pfeifferc
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server.core.subinterfaces;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.text.MessageFormat;

import org.apache.commons.io.FileUtils;
import org.eclipse.emf.emfstore.internal.common.model.util.FileUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.core.AbstractEmfstoreInterface;
import org.eclipse.emf.emfstore.internal.server.core.AbstractSubEmfstoreInterface;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.exceptions.FatalESException;
import org.eclipse.emf.emfstore.internal.server.exceptions.FileTransferException;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidInputException;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileChunk;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FilePartitionerUtil;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileTransferInformation;
import org.eclipse.emf.emfstore.internal.server.model.FileIdentifier;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;
import org.eclipse.emf.emfstore.server.auth.ESMethod;
import org.eclipse.emf.emfstore.server.auth.ESMethod.MethodId;

/**
 * The file transfer subinterface.
 *
 * @author pfeifferc
 */
public class FileTransferSubInterfaceImpl extends AbstractSubEmfstoreInterface {

	private static final String FILELOAD = "filetransfer"; //$NON-NLS-1$

	/**
	 * tmp folder for file uploads to server.
	 */
	public static final String TEMP_FOLDER = "tmp"; //$NON-NLS-1$

	/**
	 * Attachment folder for uploads and downloads.
	 */
	public static final String ATTACHMENT_FOLDER = "attachment"; //$NON-NLS-1$

	/**
	 * The delimiter that separates file attachment id, file version and file name in an uploaded file.
	 */
	public static final String FILE_NAME_DELIMITER = "_"; //$NON-NLS-1$

	/**
	 * @param parentInterface the parent interface
	 * @throws FatalESException if any fatal error occurs
	 */
	public FileTransferSubInterfaceImpl(AbstractEmfstoreInterface parentInterface) throws FatalESException {
		super(parentInterface);
	}

	/**
	 * Reads a chunk from the file linked to the fileInformation.
	 *
	 * @param projectId project attachment folder
	 * @param fileInformation file information object
	 * @return FileChunk
	 * @throws FileTransferException if any error occurs reading the file
	 * @throws InvalidInputException thrown if one of the parameters is null
	 */
	@ESMethod(MethodId.DOWNLOADFILECHUNK)
	public FileChunk downloadFileChunk(ProjectId projectId, FileTransferInformation fileInformation)
		throws FileTransferException, InvalidInputException {
		sanityCheckObjects(projectId, fileInformation);

		// check if folders exist, otherwise create
		createDirectories(projectId);
		// try to localize file that is to be downloaded
		File file;
		try {
			file = findFile(fileInformation, projectId);
		} catch (final FileNotFoundException e) {
			// throw new FileNotOnServerException(projectId, fileInformation.getFileIdentifier());
			return null;
		}

		return FilePartitionerUtil.readChunk(file, fileInformation);
	}

	/**
	 * Delete the given file
	 *
	 * @param projectId the ID of the project associated with the file to be deleted
	 * @param fileIdentifier the ID of the file to be deleted
	 */
	@ESMethod(MethodId.DELETEFILE)
	public void deleteFile(ProjectId projectId, FileIdentifier fileIdentifier) throws FileTransferException {
		synchronized (MonitorProvider.getInstance().getMonitor(FILELOAD)) {
			final File cachedFile = getCachedFile(fileIdentifier, projectId);
			cachedFile.delete();
		}
	}

	/**
	 * Writes a chunk to the file linked to the fileInformation in the fileChunk. If the data in the file chunk is null,
	 * this is treated as a request for a file version.
	 *
	 * @param fileChunk contains data and information about the file attachment, file version and chunk number
	 * @param projectId project id
	 * @return fileInformation containing the (new) file version
	 * @throws FileTransferException if any error occurs writing to the file
	 * @throws InvalidInputException thrown if one of the parameters is null
	 */
	@ESMethod(MethodId.UPLOADFILECHUNK)
	public FileTransferInformation uploadFileChunk(ProjectId projectId, FileChunk fileChunk)
		throws FileTransferException, InvalidInputException {
		sanityCheckObjects(projectId, fileChunk);
		synchronized (MonitorProvider.getInstance().getMonitor(FILELOAD)) {
			// check if folders exist, otherwise create
			createDirectories(projectId);
			final FileTransferInformation fileInfo = fileChunk.getFileInformation();

			// retrieve location for the temp file
			File tmpFile;
			try {
				if (fileChunk.getChunkNumber() == 0) {
					tmpFile = getTempFile(fileInfo, projectId);
				} else {
					tmpFile = findFileInTemp(fileInfo, projectId);
				}
			} catch (final FileNotFoundException e) {
				throw new FileTransferException(
					Messages.FileTransferSubInterfaceImpl_File_Inaccessible, e);
			}
			tmpFile.getParentFile().mkdirs();
			// file reslicer for reslicing temp file
			FilePartitionerUtil.writeChunk(tmpFile, fileChunk);
			// move file from temp folder to attachment folder if last file chunk is received
			if (fileChunk.isLast()) {
				try {
					// retrieve final location for file
					final File attachmentFile = getCachedFile(fileInfo.getFileIdentifier(), projectId);

					FileUtil.copyFile(tmpFile, attachmentFile);
					tmpFile.delete();
				} catch (final IOException e) {
					throw new FileTransferException(Messages.FileTransferSubInterfaceImpl_Move_Failed, e);
				}
			}
			return fileInfo;
		}
	}

	/**
	 * Creates the file attachment and temporary file attachment folders.
	 */
	/**
	 * Deletes what is left in the folders of a project that was deleted: files of change packages and the attachments.
	 *
	 * @param projectId the id of the project, which the server no longer lists
	 * @param deleteFiles whether to delete the attachments; if not, logs where they stay
	 */
	void projectDeleted(ProjectId projectId, boolean deleteFiles) {
		// waits for a chunk that is being written; a later one is refused, because the project is gone
		synchronized (MonitorProvider.getInstance().getMonitor(FILELOAD)) {
			try {
				final File home = new File(ServerConfiguration.getServerHome());
				// where file-based change packages are if the rest of the project is not stored in files
				FileUtils.deleteDirectory(FileUtil.resolveInside(
					new File(home, VersionSubInterfaceImpl.CHANGE_PACKAGES_FOLDER), projectId.getId()));
				final File folder = FileUtil.resolveInside(home,
					XMIServerURIConverter.FILE_PREFIX_PROJECTFOLDER + projectId.getId());
				final boolean keepAttachments = !deleteFiles && new File(folder, ATTACHMENT_FOLDER).isDirectory();
				if (!keepAttachments) {
					FileUtils.deleteDirectory(folder);
					return;
				}
				for (final File file : folder.listFiles()) {
					if (!file.getName().equals(ATTACHMENT_FOLDER)) {
						FileUtils.forceDelete(file);
					}
				}
				ModelUtil.logInfo("The attachments of the deleted project stay in " + folder); //$NON-NLS-1$
			} catch (final IOException ex) {
				// the project is deleted all the same
				ModelUtil.logWarning("Could not delete the files of project " + projectId.getId(), ex); //$NON-NLS-1$
			}
		}
	}

	private void createDirectories(ProjectId projectId) throws FileTransferException {
		final File createFolders = getProjectAttachmentTempFolder(projectId);
		if (!createFolders.exists()) {
			createFolders.mkdirs();
		}
	}

	private File findFileInTemp(FileTransferInformation fileInfo, ProjectId projectId)
		throws FileNotFoundException, FileTransferException {
		final File file = getTempFile(fileInfo, projectId);
		if (file.exists()) {
			return file;
		}
		throw new FileNotFoundException(MessageFormat.format(
			Messages.FileTransferSubInterfaceImpl_Locate_Tmp_Failed,
			fileInfo.getFileIdentifier()));
	}

	private File findFile(FileTransferInformation fileInfo, ProjectId projectId)
		throws FileNotFoundException, FileTransferException {
		final File file = getCachedFile(fileInfo.getFileIdentifier(), projectId);
		if (file.exists()) {
			return file;
		}
		throw new FileNotFoundException(MessageFormat.format(
			Messages.FileTransferSubInterfaceImpl_Locate_Cache_Failed,
			fileInfo.getFileIdentifier()));
	}

	private File getTempFile(FileTransferInformation fileInfo, ProjectId projectId) throws FileTransferException {
		return resolve(getProjectAttachmentTempFolder(projectId), fileInfo.getFileIdentifier());
	}

	private File getCachedFile(FileIdentifier fileIdentifier, ProjectId projectId) throws FileTransferException {
		return resolve(getProjectAttachmentFolder(projectId), fileIdentifier);
	}

	/*
	 * The identifier comes from the client. Without the check, a user of any project could read, replace and delete
	 * every file the server can.
	 */
	private static File resolve(File folder, FileIdentifier fileIdentifier) throws FileTransferException {
		try {
			return FileUtil.resolveInside(folder, fileIdentifier == null ? null : fileIdentifier.getIdentifier());
		} catch (final IOException ex) {
			throw new FileTransferException(ex.getMessage(), ex);
		}
	}

	/*
	 * Only a project of this server has a folder. The caller's access was checked for the project id it sent, but a
	 * server administrator has access to any id, also to one that names no project.
	 */
	private File getProjectAttachmentFolder(ProjectId projectId) throws FileTransferException {
		synchronized (getMonitor()) {
			for (final ProjectHistory project : getServerSpace().getProjects()) {
				if (project.getProjectId().equals(projectId)) {
					return new File(ServerConfiguration.getServerHome() + XMIServerURIConverter.FILE_PREFIX_PROJECTFOLDER
						+ project.getProjectId().getId(), ATTACHMENT_FOLDER);
				}
			}
		}
		throw new FileTransferException("There is no project with the id " //$NON-NLS-1$
			+ (projectId == null ? null : projectId.getId()));
	}

	private File getProjectAttachmentTempFolder(ProjectId projectId) throws FileTransferException {
		return new File(getProjectAttachmentFolder(projectId), TEMP_FOLDER);
	}
}
