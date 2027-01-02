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

import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.common.ChecksumTimeZone;

/**
 * The time zones in which the servers that this client talked to compute checksums.
 */
public final class ServerTimeZones {

	private static final Map<String, TimeZone> ZONES = new ConcurrentHashMap<String, TimeZone>();

	private ServerTimeZones() {
	}

	/**
	 * Remembers what a server answered.
	 *
	 * @param host the server
	 * @param port its port
	 * @param id the id of its time zone, or {@code null} if it is an older server, which doesn't tell
	 */
	static void put(String host, int port, String id) {
		final TimeZone zone = ChecksumTimeZone.find(id);
		if (zone != null) {
			ZONES.put(key(host, port), zone);
		}
	}

	/**
	 * @param server a server, may be {@code null}
	 * @return the time zone of its checksums, or {@code null} if it isn't known
	 */
	public static TimeZone get(ServerInfo server) {
		return server == null || server.getUrl() == null ? null : ZONES.get(key(server.getUrl(), server.getPort()));
	}

	private static String key(String host, int port) {
		return host + ':' + port;
	}
}
