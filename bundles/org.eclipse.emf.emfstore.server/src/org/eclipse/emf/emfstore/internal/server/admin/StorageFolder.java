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
package org.eclipse.emf.emfstore.internal.server.admin;

import java.io.IOException;
import java.nio.file.Path;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.storage.ServerXMIResourceSetProvider;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;
import org.eclipse.emf.emfstore.server.ESServerURIUtil;

/**
 * Reads projects in a folder that is laid out like the server's, but isn't the server's: a copy, the content of a backup
 * or a project in the trash. Nothing of it is shared with the running server.
 */
final class StorageFolder {

	/** The file that lists projects, users and groups. */
	static final String SERVER_SPACE = "storage.uss"; //$NON-NLS-1$
	/** The file that lists the versions of a project. */
	static final String PROJECT_HISTORY = "projectHistory.uph"; //$NON-NLS-1$

	private final Path home;
	private final ResourceSet resourceSet;

	StorageFolder(Path home) {
		this.home = home;
		final String path = home.toString() + java.io.File.separatorChar;
		resourceSet = new ServerXMIResourceSetProvider().getResourceSet();
		resourceSet.setURIConverter(new XMIServerURIConverter() {
			@Override
			protected String getServerHome() {
				return path;
			}
		});
	}

	static String getFolderName(String projectId) {
		return XMIServerURIConverter.FILE_PREFIX_PROJECTFOLDER + projectId;
	}

	Path getProjectFolder(String projectId) {
		return home.resolve(getFolderName(projectId));
	}

	static URI getHistoryURI(String projectId) {
		final ProjectId id = ModelFactory.eINSTANCE.createProjectId();
		id.setId(projectId);
		return ESServerURIUtil.createProjectHistoryURI(id);
	}

	ServerSpace getServerSpace() throws IOException {
		return (ServerSpace) load(resourceSet, ESServerURIUtil.createServerSpaceURI());
	}

	ProjectHistory getProject(String projectId) throws IOException {
		return (ProjectHistory) load(resourceSet, getHistoryURI(projectId));
	}

	// BEGIN SUPRESS CATCH EXCEPTION
	static Object load(ResourceSet resourceSet, URI uri) throws IOException {
		final Resource resource = resourceSet.createResource(uri);
		try {
			resource.load(ModelUtil.getResourceLoadOptions());
			return resource.getContents().get(0);
		} catch (final IOException | RuntimeException ex) {
			resourceSet.getResources().remove(resource);
			throw new IOException(resourceSet.getURIConverter().normalize(uri).lastSegment() + " can't be read: " //$NON-NLS-1$
				+ ex.getMessage(), ex);
		}
	}
	// END SUPRESS CATCH EXCEPTION
}
