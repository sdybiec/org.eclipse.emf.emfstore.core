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

import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.xmlrpc.XmlRpcAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.xmlrpc.XmlRpcClientManager;

/**
 * Admin connection manager that talks to the server over the HTTP transport.
 */
public class HttpAdminConnectionManager extends XmlRpcAdminConnectionManager {

	/**
	 * {@inheritDoc}
	 */
	@Override
	protected XmlRpcClientManager createClientManager(String serverInterface) {
		return new HttpClientManager(serverInterface);
	}
}
