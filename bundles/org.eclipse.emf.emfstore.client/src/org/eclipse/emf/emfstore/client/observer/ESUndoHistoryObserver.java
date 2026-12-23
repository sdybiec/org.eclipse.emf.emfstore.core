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

import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.common.ESObserver;

/**
 * Observer that is notified when an update cut the undo history, because changes it brought in made the undo of
 * older commands unsafe. Only sent when the undo history is kept across sync.
 *
 * @noextend This interface is not intended to be extended by clients.
 */
public interface ESUndoHistoryObserver extends ESObserver {

	/**
	 * Called after an update removed commands from the undo history. The newer commands, if any, can still be
	 * undone.
	 *
	 * @param localProject the local project the update brought changes into
	 * @param removedCommands the number of commands removed, the oldest ones
	 */
	void undoHistoryTruncated(ESLocalProject localProject, int removedCommands);
}
