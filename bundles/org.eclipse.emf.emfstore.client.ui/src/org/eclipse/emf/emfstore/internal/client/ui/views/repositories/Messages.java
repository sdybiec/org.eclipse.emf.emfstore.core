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
package org.eclipse.emf.emfstore.internal.client.ui.views.repositories;

import org.eclipse.osgi.util.NLS;

/**
 * The texts of the repositories view.
 */
public final class Messages extends NLS {
	private static final String BUNDLE_NAME = "org.eclipse.emf.emfstore.internal.client.ui.views.repositories.messages"; //$NON-NLS-1$
	public static String RepositoryView_CheckedOut;
	public static String RepositoryView_Loading;
	public static String RepositoryView_LoadingFailed;
	public static String RepositoryView_LoadingFrom;
	public static String RepositoryView_LoggedInAs;
	public static String RepositoryView_NoProjects;
	public static String RepositoryView_NoServers;
	public static String RepositoryView_NotLoggedIn;
	public static String RepositoryView_Refresh;
	static {
		// initialize resource bundle
		NLS.initializeMessages(BUNDLE_NAME, Messages.class);
	}

	private Messages() {
	}
}
