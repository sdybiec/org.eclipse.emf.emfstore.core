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
package org.eclipse.emf.emfstore.example.website;

import java.util.Collections;
import java.util.List;

import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.exceptions.ESCertificateException;
import org.eclipse.emf.emfstore.client.provider.ESClientConfigurationProvider;
import org.eclipse.emf.emfstore.client.provider.ESKeyStoreManager;

/**
 * Tells the client which certificates to trust.
 */
@SuppressWarnings("nls")
public class MainServer implements ESClientConfigurationProvider {

	private static final String CERTIFICATE = "website: main server";

	/**
	 * @return the server that the settings name
	 */
	static ESServer create() {
		return ESServer.FACTORY.createServer("main server", Application.setting("SERVER", "localhost"),
			Integer.parseInt(Application.setting("SERVER_PORT", "8080")), CERTIFICATE);
	}

	@Override
	public List<ESServer> getDefaultServerInfos() {
		return Collections.singletonList(create());
	}

	@Override
	public void initDefaultCertificates(ESKeyStoreManager certificates) {
		try {
			// the password is encrypted for the server, so its certificate is needed even if a proxy ends the connection
			final String server = Application.setting("SERVER_CERTIFICATE", null);
			if (server != null) {
				certificates.addCertificate(CERTIFICATE, server);
				certificates.setDefaultCertificate(CERTIFICATE);
			}
			final String proxy = Application.setting("PROXY_CERTIFICATE", null);
			if (proxy != null) {
				certificates.addCertificate("website: proxy", proxy);
			}
		} catch (final ESCertificateException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
