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
package org.eclipse.emf.emfstore.client.callbacks;

import java.util.List;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.emfstore.client.ESDuplicateKey;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.exceptions.ESCommitRefusedException;

/**
 * Decides whether a {@link ESLocalProject#sync sync} may commit. Set it with
 * {@link org.eclipse.emf.emfstore.client.ESSyncOptions#setCommitCheck(ESCommitCheck)}. A plain commit asks
 * {@link ESCommitCallback#inspectChanges} instead.
 *
 * @since 2.4
 */
public interface ESCommitCheck {

	/**
	 * Called after the sync has updated the project to head and its observers have made their repairs, right before the
	 * commit. It is not called if there is nothing to commit. No other client can commit until the sync ends, so what
	 * the check sees is what the commit makes the new head. After a failed commit the sync updates again and calls the
	 * check again.
	 * <p>
	 * The sync holds the project meanwhile, so the check must decide without asking a person. It should not change the
	 * project; that is what an {@link org.eclipse.emf.emfstore.client.observer.ESSyncObserver ESSyncObserver} is for.
	 * </p>
	 *
	 * @param project the project being synced
	 * @param duplicateKeys the elements that have the same key now, of those that the received or the uncommitted changes
	 *            have a part in; empty if there are none or looking for them is turned off
	 * @param monitor the sync's progress monitor
	 * @throws ESCommitRefusedException to end the sync without a commit. The received changes stay in the project, and
	 *             the uncommitted ones stay uncommitted. Any other exception does the same.
	 */
	void beforeCommit(ESLocalProject project, List<ESDuplicateKey> duplicateKeys, IProgressMonitor monitor)
		throws ESCommitRefusedException;
}
