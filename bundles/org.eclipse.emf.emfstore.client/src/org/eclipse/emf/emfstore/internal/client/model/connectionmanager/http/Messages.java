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
package org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http;

import org.eclipse.osgi.util.NLS;

/**
 * Messages of the HTTP transport.
 */
public final class Messages extends NLS {
	private static final String BUNDLE_NAME = "org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.messages"; //$NON-NLS-1$
	// BEGIN COMPLEX CODE
	public static String HttpClientManager_CertificateFailed;
	public static String HttpClientManager_MalformedUrl;
	public static String HttpClientManager_DownloadOfFragmentFailed;
	public static String HttpClientManager_NoValidProjectId;
	public static String HttpClientManager_NoValidSessionId;
	public static String HttpClientManager_SaveChangePackageFailed;
	// END COMPLEX CODE
	static {
		// initialize resource bundle
		NLS.initializeMessages(BUNDLE_NAME, Messages.class);
	}

	private Messages() {
	}
}
