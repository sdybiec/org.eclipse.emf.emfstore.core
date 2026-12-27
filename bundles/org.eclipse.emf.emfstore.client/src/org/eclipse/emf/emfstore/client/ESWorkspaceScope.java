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

/**
 * A workspace bound to a thread, returned by {@link ESWorkspaceHandle#bind()}. Closing it restores the thread's previous
 * binding; closing it again does nothing.
 *
 * @since 2.6
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESWorkspaceScope extends AutoCloseable {

	/**
	 * Restores the thread's previous binding. Call it on the thread that was bound.
	 */
	void close();
}
