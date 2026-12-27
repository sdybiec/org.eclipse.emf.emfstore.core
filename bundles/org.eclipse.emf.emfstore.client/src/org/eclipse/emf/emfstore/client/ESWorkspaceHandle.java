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
 * Keeps a named workspace open, for example that of one user of a web application. Get one for each of the user's
 * sessions with {@link ESWorkspaceProvider#open(String)}, and close it when the session ends.
 * <p>
 * EMFStore finds the workspace to use by the thread. Bind the workspace around each piece of work that uses it or its
 * projects:
 * </p>
 *
 * <pre>
 * try (ESWorkspaceScope scope = handle.bind()) {
 * 	ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects();
 * }
 * </pre>
 *
 * @since 2.6
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESWorkspaceHandle extends AutoCloseable {

	/**
	 * Returns the name of the workspace.
	 *
	 * @return the name that the workspace was opened with
	 */
	String getName();

	/**
	 * Binds the workspace to the calling thread until the returned scope is closed.
	 *
	 * @return the scope
	 * @throws IllegalStateException if this handle is closed
	 */
	ESWorkspaceScope bind();

	/**
	 * Tells that this session no longer uses the workspace. It stays in memory until
	 * {@link ESWorkspaceProvider#disposeUnused(long)} finds that no session uses it. Closing the handle again does
	 * nothing.
	 */
	void close();
}
