/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Edgar Mueller - initial API and implementation
 * Edgar Mueller - API annotations
 ******************************************************************************/
package org.eclipse.emf.emfstore.client.observer;

import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.common.ESObserver;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.server.model.ProjectInfo;

/**
 * Observer that is notified when a share completed successfully.
 *
 * @author emueller
 *
 * @noextend This interface is not intended to be extended by clients.
 */
public interface ESRemoteProjectDeleteObserver extends ESObserver {

	/**
	 * Called when the delete of the passed {@link ESRemoteProject} completed successfully.
	 *
	 * @param projectInfo
	 *            the remote project that has been deleted
	 *
	 * @noreference This method is not intended to be referenced by clients.
	 */
	void remoteProjectDeleteDone(ServerInfo serverInfo, ProjectInfo projectInfo);
}
