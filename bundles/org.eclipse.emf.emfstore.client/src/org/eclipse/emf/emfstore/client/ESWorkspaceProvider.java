/*******************************************************************************
 * Copyright (c) 2012-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk, Edgar Mueller - initial API and implementation
 * Edgar Mueller - API annotations
 ******************************************************************************/
package org.eclipse.emf.emfstore.client;

import org.eclipse.emf.emfstore.client.sessionprovider.ESAbstractSessionProvider;
import org.eclipse.emf.emfstore.common.ESObserver;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.WorkspaceLocator;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESWorkspaceHandleImpl;

/**
 * Central access point to receive the current workspace.
 *
 * @author emueller
 * @author wesendon
 *
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESWorkspaceProvider {

	/**
	 * Singleton instance of the workspace provider.
	 */
	ESWorkspaceProvider INSTANCE = new ESWorkspaceProvider() {
		public ESWorkspace getWorkspace() {
			return ESWorkspaceProviderImpl.getInstance().getWorkspace();
		}

		public void setSessionProvider(ESAbstractSessionProvider sessionProvider) {
			ESWorkspaceProviderImpl.getInstance().setSessionProvider(sessionProvider);
		}

		public void addObserver(ESObserver observer) {
			ESWorkspaceProviderImpl.getInstance().addObserver(observer);
		}

		public void removeObserver(ESObserver observer) {
			ESWorkspaceProviderImpl.getInstance().removeObserver(observer);
		}
	};

	/**
	 * Returns the workspace provider bound to the calling thread, or the default one.
	 * {@link #INSTANCE} forwards to it on every call.
	 *
	 * @return the workspace provider
	 */
	static ESWorkspaceProvider get() {
		return ESWorkspaceProviderImpl.getInstance();
	}

	/**
	 * Returns the current workspace.
	 *
	 * @return current workspace.
	 */
	ESWorkspace getWorkspace();

	/**
	 * Allows the user to set the {@link ESAbstractSessionProvider} to use.
	 *
	 * @param sessionProvider
	 *            the {@link ESAbstractSessionProvider} to use
	 */
	void setSessionProvider(ESAbstractSessionProvider sessionProvider);

	/**
	 * Calls an observer for events in this workspace, until {@link #removeObserver(ESObserver)}. It is called for each
	 * observer interface that it implements, for example
	 * {@link org.eclipse.emf.emfstore.client.observer.ESUpdateObserver}. To observe every workspace from the start, use
	 * the extension point <code>org.eclipse.emf.emfstore.common.observerBusExtensionPointRegistration</code> instead.
	 *
	 * @param observer the observer
	 * @since 2.6
	 */
	void addObserver(ESObserver observer);

	/**
	 * Stops calling an observer. Does nothing if it wasn't added.
	 *
	 * @param observer the observer
	 * @since 2.6
	 */
	void removeObserver(ESObserver observer);

	/**
	 * Opens a workspace by name, for a process that works for several users at the same time. Each name has its own local
	 * projects, sessions and files. The first call loads the workspace or creates it; the others share it.
	 *
	 * @param name the name, for example the user's
	 * @return keeps the workspace open until it is closed
	 * @since 2.6
	 */
	static ESWorkspaceHandle open(String name) {
		return ESWorkspaceHandleImpl.open(name);
	}

	/**
	 * Saves the named workspaces that no session uses, signs their users out and removes them from memory. Their files
	 * stay. Call it now and then, for example every minute.
	 *
	 * @param idleMillis for how long a workspace must have been unused
	 * @return the number of workspaces that were removed from memory
	 * @since 2.6
	 */
	static int disposeUnused(long idleMillis) {
		return WorkspaceLocator.disposeUnused(idleMillis);
	}

}
