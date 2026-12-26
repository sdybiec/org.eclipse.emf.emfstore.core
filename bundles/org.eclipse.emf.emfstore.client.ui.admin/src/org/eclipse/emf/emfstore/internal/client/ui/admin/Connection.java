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
package org.eclipse.emf.emfstore.internal.client.ui.admin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.text.MessageFormat;
import java.util.HexFormat;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.emf.emfstore.client.exceptions.ESCertificateException;
import org.eclipse.emf.emfstore.internal.admin.AdminClient;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.client.model.Usersession;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.osgi.service.prefs.BackingStoreException;
import org.osgi.service.prefs.Preferences;

/**
 * How to reach the administration interface of a server: with the certificate and the session that the client has already.
 *
 * @param server the name of the server
 * @param user the name of the user
 * @param address the address of the interface
 * @param fingerprints the fingerprints of the certificates that the server may have, separated by commas
 * @param sessionId the id of the session. It is a secret
 */
record Connection(String server, String user, String address, String fingerprints, String sessionId) {

	private static final String PREFERENCES = "org.eclipse.emf.emfstore.client.ui.admin"; //$NON-NLS-1$
	private static final int DEFAULT_PORT = 8090;
	private static final int HANDLE_LENGTH = 12;

	/**
	 * Finds out how to reach a server.
	 *
	 * @param server the server
	 * @return the connection
	 * @throws IOException if the user isn't logged in, or the server's certificate isn't known
	 */
	static Connection to(ServerInfo server) throws IOException {
		final Usersession session = server.getLastUsersession();
		if (session == null || session.getSessionId() == null) {
			throw new IOException(Messages.View_NotLoggedIn);
		}
		try {
			final StringBuilder fingerprints = new StringBuilder();
			for (final Certificate certificate : KeyStoreManager.getInstance().getCertificates(server)) {
				fingerprints.append(fingerprints.length() == 0 ? "" : ",") //$NON-NLS-1$ //$NON-NLS-2$
					.append(HexFormat.of().formatHex(sha256(certificate.getEncoded())));
			}
			if (fingerprints.length() == 0) {
				throw new IOException(
					MessageFormat.format(Messages.View_NoCertificate, server.getCertificateAlias()));
			}
			return new Connection(server.getName(), session.getUsername(), getAddress(server),
				fingerprints.toString(), session.getSessionId().getId());
		} catch (final ESCertificateException | CertificateEncodingException ex) {
			throw new IOException(ex.getMessage(), ex);
		}
	}

	private static byte[] sha256(byte[] bytes) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(bytes); //$NON-NLS-1$
		} catch (final NoSuchAlgorithmException ex) {
			// every Java has it
			throw new IllegalStateException(ex);
		}
	}

	/** Returns the client. */
	AdminClient open() throws IOException {
		return AdminClient.session(address, fingerprints, sessionId);
	}

	/** Returns the name under which the server lists the session of this client. */
	String handle() {
		return HexFormat.of().formatHex(sha256(sessionId.getBytes(StandardCharsets.UTF_8))).substring(0,
			HANDLE_LENGTH);
	}

	// ---- addresses

	private static Preferences getAddresses() {
		return InstanceScope.INSTANCE.getNode(PREFERENCES).node("addresses"); //$NON-NLS-1$
	}

	private static String getKey(ServerInfo server) {
		return server.getUrl() + ':' + server.getPort();
	}

	private static String getAddress(ServerInfo server) {
		return getAddresses().get(getKey(server), "https://" + server.getUrl() + ':' + DEFAULT_PORT); //$NON-NLS-1$
	}

	/**
	 * Remembers the address of a server's administration interface.
	 *
	 * @param server the server
	 * @param address the address
	 */
	static void setAddress(ServerInfo server, String address) {
		getAddresses().put(getKey(server), address);
		try {
			getAddresses().flush();
		} catch (final BackingStoreException ex) {
			WorkspaceUtil.logException(ex.getMessage(), ex);
		}
	}

	@Override
	public String toString() {
		return server;
	}
}
