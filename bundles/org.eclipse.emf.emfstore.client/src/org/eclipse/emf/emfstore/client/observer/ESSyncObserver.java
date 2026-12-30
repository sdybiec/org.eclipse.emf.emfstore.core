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
 * Observer notified during {@link ESLocalProject#sync sync}, while the sync holds the project's lease, and after a plain
 * update.
 * <p>
 * {@link #beforeSyncCommit} runs after each update to head and before the commit. The project is then exactly at
 * the server's head and no other client can commit until the sync ends, so an observer can repair the merged
 * model deterministically: every change it makes, through EMFStore commands, is sent by the same commit, and
 * other clients receive the repair instead of making their own. Such changes are kept out of the undo history.
 * </p>
 * <p>
 * Register an observer on the workspace's observer bus or through the {@code syncObserver} extension point. A
 * repair must be idempotent: after a failed commit the sync updates again and calls the observer again.
 * </p>
 */
public interface ESSyncObserver extends ESObserver {

	/**
	 * Called after the sync has updated the project to head, before it commits.
	 *
	 * @param project the project being synced
	 * @param monitor the sync's progress monitor
	 */
	void beforeSyncCommit(ESLocalProject project, IProgressMonitor monitor);

	/**
	 * Called after an update that is not part of a sync, if it received changes and the project has uncommitted ones. By
	 * default this does nothing.
	 * <p>
	 * Other clients may update and commit at the same time. So repair only what the uncommitted changes brought, which
	 * {@link ESLocalProject#getUncommittedOperations(int)} tells: nobody else has these elements or values yet, so nobody
	 * else can repair them differently. The repair becomes part of the uncommitted changes and is kept out of the undo
	 * history.
	 * </p>
	 *
	 * @param project the updated project
	 * @param monitor the update's progress monitor
	 * @since 2.13
	 */
	default void afterUpdate(ESLocalProject project, IProgressMonitor monitor) {
		// a repair can wait for the next sync
	}
}
