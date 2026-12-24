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

import java.util.List;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.emfstore.client.ESDuplicateKey;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.common.ESObserver;

/**
 * Observer told about elements in one list that have the same key, see {@link ESDuplicateKey}.
 * <p>
 * EMFStore checks after an update that received changes, before a commit, and once in a
 * {@link ESLocalProject#sync sync}, after its update and before its commit. Only duplicates that the received or the
 * uncommitted changes have a part in are reported, so one that was there before is not reported again and again.
 * {@link ESLocalProject#findDuplicateKeys()} finds all.
 * </p>
 * <p>
 * This is only a report: whatever the observer does, the update, commit or sync goes on. The observer may change the
 * model through EMFStore commands. Before a commit and in a sync, such a change is sent with the same commit.
 * </p>
 * <p>
 * Register an observer on the workspace's observer bus or through the {@code duplicateKeyObserver} extension point.
 * </p>
 *
 * @since 2.1
 */
public interface ESDuplicateKeyObserver extends ESObserver {

	/**
	 * Called when elements with the same key were found.
	 *
	 * @param project the project
	 * @param duplicates the duplicates, at least one
	 * @param monitor the progress monitor of the update, commit or sync
	 */
	void duplicateKeysFound(ESLocalProject project, List<ESDuplicateKey> duplicates, IProgressMonitor monitor);
}
