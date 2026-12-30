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
package org.eclipse.emf.emfstore.client.observer;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.common.ESObserver;

/**
 * Observer notified after an {@link ESLocalProject#update update} that is not part of a sync, if it received changes and
 * the project has uncommitted ones. It can repair the merged model, as an {@link ESSyncObserver} does during a sync.
 * <p>
 * Other clients may update and commit at the same time. So repair only what the uncommitted changes brought: nobody else
 * has these elements or values yet, so nobody else can repair them differently. The repair becomes part of the uncommitted
 * changes and is kept out of the undo history.
 * </p>
 * <p>
 * Register an observer on the workspace's observer bus. An {@link ESSyncObserver} registered through the
 * {@code syncObserver} extension point can implement this interface too and is then notified as well.
 * </p>
 *
 * @since 2.13
 */
public interface ESAfterUpdateObserver extends ESObserver {

	/**
	 * Called after the update is complete, outside its command.
	 *
	 * @param project the updated project
	 * @param monitor the update's progress monitor
	 */
	void afterUpdate(ESLocalProject project, IProgressMonitor monitor);
}
