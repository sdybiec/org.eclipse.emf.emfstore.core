/*******************************************************************************
 * Copyright (c) 2012-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Johannes Faltermeier - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.provider;

import java.io.File;
import java.util.HashSet;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.emfstore.client.provider.ESAbstractClientURIConverter;
import org.eclipse.emf.emfstore.client.util.ESClientURIUtil;
import org.eclipse.emf.emfstore.internal.client.importexport.impl.ExportImportDataUnits;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.common.model.IdentifiableElement;

/**
 * The default URI converter of EMFStore Client. Normalizes EMFStore URIs to file URIs.
 *
 * @author jfaltermeier
 *
 */
public class XMIClientURIConverter extends ESAbstractClientURIConverter {

	/**
	 * The prefix of project space directories.
	 */
	public static final String PROJECT_SAPCE_DIRECTORY_PREFIX = "ps-"; //$NON-NLS-1$

	private final String projectSpaceFileName = "projectspace"; //$NON-NLS-1$
	private final String projectSpaceFileExtension = ExportImportDataUnits.ProjectSpace.getExtension();
	private final String localChangePackageFileName = "operations"; //$NON-NLS-1$
	private final String localChangePackageExtension = ".eoc"; //$NON-NLS-1$
	private final String projectFragmentFileName = "project"; //$NON-NLS-1$
	private final String projectFragmentExtension = ExportImportDataUnits.Project.getExtension();

	/**
	 * Creates an instance including all needed URIHandlers.
	 */
	public XMIClientURIConverter() {
		super();
		getURIHandlers().add(0, new ProjectSpaceFileURIHandler(getExtensionsMap()));
	}

	@Override
	protected URI normalizeWorkspaceURI(String profile) {
		return URI.createFileURI(getWorkspaceDirectory(profile) + "workspace.ucw"); //$NON-NLS-1$
	}

	@Override
	protected URI normalizeProjectURI(String profile, String projectId) {
		return URI.createFileURI(getProjectSpaceDirectory(profile, projectId)
			+ projectFragmentFileName + projectFragmentExtension);
	}

	@Override
	protected URI normalizeOperationsURI(String profile, String projectId) {
		return URI.createFileURI(getProjectSpaceDirectory(profile, projectId)
			+ localChangePackageFileName + localChangePackageExtension);
	}

	@Override
	protected URI normalizeProjectSpaceURI(String profile, String projectId) {
		return URI.createFileURI(getProjectSpaceDirectory(profile, projectId)
			+ projectSpaceFileName + projectSpaceFileExtension);
	}

	private String getProjectSpaceDirectory(String profile, String projectId) {
		return getWorkspaceDirectory(profile)
			+ PROJECT_SAPCE_DIRECTORY_PREFIX + projectId
			+ File.separatorChar;
	}

	public static String getWorkspaceDirectory(String profile) {
		String directory;
		if (Configuration.getClientBehavior().isSupportMultipleWorkspaces()) {
			if (profile != null && profile.length() > 0) {
				directory = Configuration.getFileInfo().getWorkspaceDirectory() + "ws-" + profile + File.separatorChar;
			} else {
				directory = Configuration.getFileInfo().getWorkspaceDirectory();
			}
		} else {
			directory = Configuration.getFileInfo().getWorkspaceDirectory();
		}
		return directory;
	}

	public static String getFileCacheFolder(IdentifiableElement projectSpace) {
		final String profile = ESClientURIUtil.getProfile();
		final String workspaceDirectory = getWorkspaceDirectory(profile);
		final String cacheDirectory = workspaceDirectory + XMIClientURIConverter.PROJECT_SAPCE_DIRECTORY_PREFIX
			+ projectSpace.getIdentifier()
			+ File.separatorChar
			+ "files" + File.separatorChar; //$NON-NLS-1$
		return cacheDirectory;
	}

	private HashSet<String> getExtensionsMap() {
		final HashSet<String> extensions = new HashSet<String>();
		extensions.add(projectSpaceFileExtension);
		extensions.add(localChangePackageExtension);
		extensions.add(projectFragmentExtension);
		return extensions;
	}

}
