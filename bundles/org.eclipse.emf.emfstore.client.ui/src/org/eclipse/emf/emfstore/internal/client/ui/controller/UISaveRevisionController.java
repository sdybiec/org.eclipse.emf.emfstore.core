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
package org.eclipse.emf.emfstore.internal.client.ui.controller;

import java.io.File;
import java.io.IOException;
import java.text.MessageFormat;
import java.util.Map;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.ui.common.RunInUI;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

/**
 * Saves the model as it was in a version to an XMI file. The project in the workspace isn't changed.
 */
public class UISaveRevisionController extends AbstractEMFStoreUIController<File> {

	private static final String EXTENSION = ".xmi"; //$NON-NLS-1$

	private final ESLocalProject localProject;
	private final ESPrimaryVersionSpec version;
	private File file;

	/**
	 * Asks for the file.
	 *
	 * @param shell the parent of the dialogs
	 * @param localProject the project
	 * @param version the version to save
	 */
	public UISaveRevisionController(Shell shell, ESLocalProject localProject, ESPrimaryVersionSpec version) {
		this(shell, localProject, version, null);
	}

	/**
	 * @param shell the parent of the dialogs
	 * @param localProject the project
	 * @param version the version to save
	 * @param file where to save it, or {@code null} to ask
	 */
	public UISaveRevisionController(Shell shell, ESLocalProject localProject, ESPrimaryVersionSpec version,
		File file) {
		super(shell, true, true);
		this.localProject = localProject;
		this.version = version;
		this.file = file;
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	public File doRun(IProgressMonitor monitor) throws ESException {
		if (file == null) {
			file = askForFile();
		}
		if (file == null) {
			return null;
		}
		final ESLocalProjectImpl state = (ESLocalProjectImpl) localProject.getRemoteProject()
			.fetch(localProject.getProjectName(), localProject.getUsersession(), version, monitor);
		if (monitor.isCanceled()) {
			return null;
		}
		try {
			save(state.toInternalAPI().getProject(), file);
		} catch (final IOException ex) {
			throw new ESException(
				MessageFormat.format(Messages.UISaveRevisionController_Failed, file, ex.getMessage()), ex);
		}
		return file;
	}

	private static void save(Project project, File file) throws IOException {
		// copies, so that the elements can keep their ids in the file without leaving the project
		final EcoreUtil.Copier copier = new EcoreUtil.Copier();
		final XMIResource resource = new XMIResourceImpl(URI.createFileURI(file.getAbsolutePath()));
		resource.setEncoding("UTF-8"); //$NON-NLS-1$
		resource.getDefaultSaveOptions().put(XMLResource.OPTION_PROCESS_DANGLING_HREF,
			XMLResource.OPTION_PROCESS_DANGLING_HREF_DISCARD);
		resource.getContents().addAll(copier.copyAll(project.getModelElements()));
		copier.copyReferences();
		for (final Map.Entry<EObject, EObject> entry : copier.entrySet()) {
			final ModelElementId id = project.getModelElementId(entry.getKey());
			if (id != null) {
				resource.setID(entry.getValue(), id.getId());
			}
		}
		ModelUtil.saveResourceAtomically(resource, ModelUtil.getResourceLogger());
	}

	private File askForFile() {
		final String path = RunInUI.runWithResult(new Callable<String>() {
			public String call() throws Exception {
				final FileDialog dialog = new FileDialog(getShell(), SWT.SAVE);
				dialog.setText(Messages.UISaveRevisionController_Title);
				dialog.setFilterExtensions(new String[] { "*" + EXTENSION, "*.*" }); //$NON-NLS-1$ //$NON-NLS-2$
				dialog.setFileName(
					localProject.getProjectName().replaceAll("[^\\p{L}\\p{N} ._-]", "_") //$NON-NLS-1$ //$NON-NLS-2$
						+ "-" + version.getIdentifier() + EXTENSION); //$NON-NLS-1$
				dialog.setOverwrite(true);
				return dialog.open();
			}
		});
		return path == null ? null : new File(path);
	}
}
