/*******************************************************************************
 * Copyright (c) 2008-2014 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk, Edgar Mueller - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.controller;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException;
import org.eclipse.emf.emfstore.internal.client.common.UnknownEMFStoreWorkloadCommand;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ServerCall;
import org.eclipse.emf.emfstore.internal.client.model.exceptions.ChangeConflictException;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * Controller class for updating a project space.
 *
 * @author ovonwesen
 * @author emueller
 */
public class LockController extends ServerCall<String> {

	Long acquireLockTimeout;

	/**
	 * Constructor.
	 *
	 * @param projectSpace
	 *            the project space to be updated
	 * @param progress
	 *            a progress monitor that is used to indicate the progress of the lock
	 */
	public LockController(ProjectSpaceBase projectSpace, Long acquireLockTimeout,
		IProgressMonitor progress) {
		super(projectSpace);
		this.acquireLockTimeout = acquireLockTimeout;

		if (!projectSpace.isShared()) {
			throw new ESProjectNotSharedException();
		}

		setProgressMonitor(progress);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ServerCall#run()
	 */
	@Override
	protected String run() throws ESException {
		return doLock();
	}

	private String doLock() throws ChangeConflictException, ESException {
		getProgressMonitor().beginTask(Messages.LockController_LockingProject, 100);

		final String transactionId = new UnknownEMFStoreWorkloadCommand<String>(
			getProgressMonitor()) {
			@Override
			public String run(IProgressMonitor monitor) throws ESException {
				return getConnectionManager().lockProject(getSessionId(),
					getProjectSpace().getProjectId(),
					acquireLockTimeout);
			}
		}.execute();

		getProgressMonitor().worked(100);
		getProgressMonitor().done();
		return transactionId;
	}

}
