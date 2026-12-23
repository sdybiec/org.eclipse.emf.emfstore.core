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
import org.eclipse.emf.emfstore.internal.client.importexport.impl.ExportImportDataUnits;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;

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

	/**
	 * Returns the directory of a workspace. The default workspace uses the configured workspace directory; a named
	 * workspace (profile {@value ESWorkspaceProviderImpl#NAMED_PROFILE_PREFIX}&lt;name&gt;) uses the subdirectory
	 * &lt;name&gt; of it, which {@link org.eclipse.emf.emfstore.internal.client.model.WorkspaceLocator#toDirectoryName}
	 * made safe.
	 *
	 * @param profile the profile segment of the workspace's URIs
	 * @return the directory, ending with a separator
	 */
	public static String getWorkspaceDirectory(String profile) {
		final String root = Configuration.getFileInfo().getWorkspaceDirectory();
		if (profile == null || !profile.startsWith(ESWorkspaceProviderImpl.NAMED_PROFILE_PREFIX)) {
			return root;
		}
		final String name = profile.substring(ESWorkspaceProviderImpl.NAMED_PROFILE_PREFIX.length());
		if (name.length() == 0 || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('.') >= 0) {
			throw new IllegalArgumentException("Not a valid workspace directory name: " + name); //$NON-NLS-1$
		}
		return root + name + File.separatorChar;
	}

	/**
	 * Returns the directory of a project space.
	 *
	 * @param profile the profile segment of the workspace's URIs
	 * @param projectId the project space id
	 * @return the directory, ending with a separator
	 */
	public static String getProjectSpaceDirectory(String profile, String projectId) {
		return getWorkspaceDirectory(profile)
			+ PROJECT_SAPCE_DIRECTORY_PREFIX + projectId
			+ File.separatorChar;
	}

	private HashSet<String> getExtensionsMap() {
		final HashSet<String> extensions = new HashSet<String>();
		extensions.add(projectSpaceFileExtension);
		extensions.add(localChangePackageExtension);
		extensions.add(projectFragmentExtension);
		return extensions;
	}

}
