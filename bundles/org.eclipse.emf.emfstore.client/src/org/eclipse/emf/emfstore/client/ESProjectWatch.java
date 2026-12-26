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
 * Watches a project on the server until it is closed, see {@link ESLocalProject#watch(ESServerChangeListener)}.
 *
 * @since 2.5
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESProjectWatch extends AutoCloseable {

	/**
	 * Determines whether the server reports changes at once. Otherwise the watch asks the server now and then, and keeps
	 * trying to connect.
	 *
	 * @return <code>true</code> if the watch is connected
	 */
	boolean isConnected();

	/**
	 * Ends the watch. Does nothing if it has ended already.
	 */
	void close();
}
