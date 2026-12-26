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
package org.eclipse.emf.emfstore.client;

import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * Hears that a project changed on the server, see {@link ESLocalProject#watch(ESServerChangeListener)}.
 * <p>
 * The methods are called on a thread of EMFStore, one at a time for each watch. They should return quickly, and may be
 * called once more shortly after the watch was closed. The local project has not changed when they are called.
 * </p>
 *
 * @since 2.5
 */
public interface ESServerChangeListener {

	/**
	 * The server has a version of the project's branch that the local project is not based on, because another client
	 * committed it. Commits, updates and syncs of this local project are not reported. A newer version can replace an
	 * older one that was not reported yet.
	 *
	 * @param project the local project
	 * @param version the newest version that the server announced
	 * @param author the name of the user who made the version, or <code>null</code> if it isn't known
	 */
	void newVersion(ESLocalProject project, ESPrimaryVersionSpec version, String author);

	/**
	 * The project was deleted on the server. The local project keeps its content and its changes. The watch has ended.
	 *
	 * @param project the local project
	 */
	default void projectDeleted(ESLocalProject project) {
		// a listener that only updates has nothing to do
	}
}
