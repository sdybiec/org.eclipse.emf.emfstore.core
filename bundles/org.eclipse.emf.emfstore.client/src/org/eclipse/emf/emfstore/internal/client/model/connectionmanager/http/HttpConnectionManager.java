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

import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.xmlrpc.XmlRpcClientManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.xmlrpc.XmlRpcConnectionManager;

/**
 * Connection manager that talks to the server over the HTTP transport.
 */
public class HttpConnectionManager extends XmlRpcConnectionManager {

	/**
	 * System property that selects the client's transport: {@code xmlrpc} (the default) or {@code http}.
	 */
	public static final String TRANSPORT_PROPERTY = "emfstore.connection.transport"; //$NON-NLS-1$

	/**
	 * Tells whether the HTTP transport is selected for this process.
	 *
	 * @return whether {@link #TRANSPORT_PROPERTY} is {@code http}
	 */
	public static boolean isSelected() {
		return "http".equalsIgnoreCase(System.getProperty(TRANSPORT_PROPERTY, "xmlrpc").trim()); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	protected XmlRpcClientManager createClientManager(String serverInterface) {
		return new HttpClientManager(serverInterface);
	}
}
