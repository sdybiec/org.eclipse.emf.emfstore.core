/*******************************************************************************
 * Copyright (c) 2012-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk
 * Edgar Mueller
 * Maximilian Koegel
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.configuration;

/**
 * Timeouts of calls to the server.
 *
 * @author emueller
 * @author ovonwesen
 * @author mkoegel
 */
public class ConnectionTimeouts {

	/**
	 * Default connection timeout in milliseconds.
	 */
	private static final int CONNECTION_TIMEOUT = 600000;

	/**
	 * Default reply timeout in milliseconds.
	 */
	private static final int REPLY_TIMEOUT = 600000;

	private static int connectionTimeout = CONNECTION_TIMEOUT;
	private static int replyTimeout = REPLY_TIMEOUT;

	/**
	 * Returns the connection timeout.
	 *
	 * @return the connection timeout value
	 */
	public int getConnectionTimeout() {
		return connectionTimeout;
	}

	/**
	 * Returns the reply timeout.
	 *
	 * @return the timeout value
	 */
	public int getReplyTimeout() {
		return replyTimeout;
	}
}