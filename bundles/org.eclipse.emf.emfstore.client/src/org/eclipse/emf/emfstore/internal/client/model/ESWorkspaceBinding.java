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
package org.eclipse.emf.emfstore.internal.client.model;

/**
 * A workspace bound to a thread for a scope, returned by
 * {@link ESWorkspaceProviderImpl#bind(ESWorkspaceProviderImpl)}. Closing it restores the thread's previous binding;
 * closing it again does nothing.
 */
public interface ESWorkspaceBinding extends AutoCloseable {

	/**
	 * Restores the thread's previous binding.
	 */
	void close();
}
