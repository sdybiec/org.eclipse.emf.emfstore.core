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

import java.io.IOException;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jetty.server.ConnectionFactory;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.ssl.SslContextFactory;

/**
 * A connector that leaves no connection open when it stops.
 * <p>
 * Jetty forgets a connection that it accepts just when it stops: it neither answers nor closes it. The client then
 * waits for its answer until its timeout ends, which is ten minutes for a call.
 * </p>
 */
final class ClosingConnector extends ServerConnector {

	private static final int FIRST_CLEANUP = 64;

	/**
	 * The connections that may be open. Jetty doesn't report the end of each of them, so closed ones are removed now and
	 * then. Weak references would not do: nobody else refers to a forgotten connection, and it stays open when it is
	 * collected.
	 */
	private final Set<Socket> accepted = new HashSet<Socket>();
	private int nextCleanup = FIRST_CLEANUP;
	private boolean stopped;

	ClosingConnector(Server server, SslContextFactory.Server ssl, ConnectionFactory... protocols) {
		super(server, ssl, protocols);
	}

	@Override
	protected void doStart() throws Exception {
		synchronized (accepted) {
			stopped = false;
		}
		super.doStart();
	}

	/* called for each connection when it is accepted */
	@Override
	protected void configure(Socket socket) {
		super.configure(socket);
		final boolean late;
		synchronized (accepted) {
			late = stopped;
			if (!late) {
				if (accepted.size() >= nextCleanup) {
					accepted.removeIf(Socket::isClosed);
					nextCleanup = Math.max(FIRST_CLEANUP, 2 * accepted.size());
				}
				accepted.add(socket);
			}
		}
		if (late) {
			close(socket);
		}
	}

	@Override
	protected void doStop() throws Exception {
		try {
			super.doStop();
		} finally {
			final List<Socket> left;
			synchronized (accepted) {
				stopped = true;
				left = new ArrayList<Socket>(accepted);
				accepted.clear();
			}
			left.forEach(ClosingConnector::close);
		}
	}

	private static void close(Socket socket) {
		try {
			socket.close();
		} catch (final IOException ex) {
			// it is of no use any more
			return;
		}
	}
}
