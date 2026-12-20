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
package org.eclipse.emf.emfstore.internal.server.connection.http;

import org.eclipse.emf.emfstore.internal.server.AdminEmfStore;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.connection.ConnectionHandler;
import org.eclipse.emf.emfstore.internal.server.connection.xmlrpc.XmlRpcAdminEmfStoreImpl;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESServerInitException;

/**
 * Offers the admin interface over the HTTP transport.
 */
public class HttpAdminConnectionHandler implements ConnectionHandler<AdminEmfStore> {

	/**
	 * Name of the interface in request paths.
	 */
	public static final String NAME_IN_PATH = "AdminEmfStore"; //$NON-NLS-1$

	private static final String NAME = "HTTP Connection Handler (AdminEmfStore)"; //$NON-NLS-1$

	/**
	 * {@inheritDoc}
	 */
	public String getName() {
		return NAME;
	}

	/**
	 * {@inheritDoc}
	 */
	public void init(AdminEmfStore emfStore, AccessControl accessControl) throws ESServerInitException {
		HttpWebServer.getInstance().addEndpoint(
			new HttpEndpoint(NAME_IN_PATH, AdminEmfStore.class, new XmlRpcAdminEmfStoreImpl(emfStore), sessionValidator(accessControl)));
	}

	private static HttpEndpoint.SessionValidator sessionValidator(final AccessControl accessControl) {
		return new HttpEndpoint.SessionValidator() {
			public void validate(SessionId sessionId) throws ESException {
				accessControl.getSessions().isValid(sessionId.toAPI());
			}
		};
	}

	/**
	 * {@inheritDoc}
	 */
	public void stop() {
		HttpWebServer.getInstance().removeEndpoint(NAME_IN_PATH);
	}
}
