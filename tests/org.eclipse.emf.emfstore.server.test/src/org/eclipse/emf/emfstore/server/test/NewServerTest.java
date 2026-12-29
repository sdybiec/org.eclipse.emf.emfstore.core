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
package org.eclipse.emf.emfstore.server.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.List;

import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.test.common.config.SharedServerKey;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Starts a server that has no configuration and no key, as after an installation.
 */
@SuppressWarnings("nls")
public class NewServerTest {

	private ConnectionManager oldConnection;
	private AdminConnectionManager oldAdminConnection;

	private static File passwordFile() {
		return new File(ServerConfiguration.getConfDirectory(), "initial-super-user-password.txt");
	}

	private static void deleteConfiguration() {
		new File(ServerConfiguration.getServerKeyStorePath()).delete();
		ServerKeyStoreManager.getCertificateFile().delete();
		new File(ServerConfiguration.getConfFile()).delete();
		passwordFile().delete();
		ServerConfiguration.setProperties(new java.util.Properties(), false);
		ServerKeyStoreManager.getInstance().unloadKeyStore();
	}

	/** Removes what other tests left. */
	@Before
	public void before() {
		CommonUtil.setTesting(true);
		ServerUtil.stopServer();
		deleteConfiguration();
		// the server shall create its key itself
		SharedServerKey.uninstall();
		// earlier tests may have replaced the connections with mocks, which don't reach this server
		final ESWorkspaceProviderImpl workspace = ESWorkspaceProviderImpl.getInstance();
		oldConnection = workspace.getConnectionManager();
		oldAdminConnection = workspace.getAdminConnectionManager();
		workspace.setConnectionManager(new HttpConnectionManager());
		workspace.setAdminConnectionManager(new HttpAdminConnectionManager());
	}

	/** Leaves nothing for other tests. */
	@After
	public void after() {
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(oldConnection);
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(oldAdminConnection);
		ServerUtil.stopServer();
		deleteConfiguration();
		SharedServerKey.install();
	}

	/**
	 * The server makes its own key and password, and a client that trusts the key can log in.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void serverCreatesItsOwnSecrets() throws Exception {
		final ESServer server = ESServer.FACTORY.createAndStartLocalServer();

		final String configuration = new String(
			Files.readAllBytes(new File(ServerConfiguration.getConfFile()).toPath()), StandardCharsets.ISO_8859_1);
		final String password = new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII)
			.trim();
		assertFalse(configuration.contains(password));
		assertTrue("comments stay", configuration.contains("# Persistence"));
		assertFalse("123456".equals(new String(ServerKeyStoreManager.getInstance().getKeyStorePassword())));
		final Certificate exported;
		try (FileInputStream in = new FileInputStream(ServerKeyStoreManager.getCertificateFile())) {
			exported = CertificateFactory.getInstance("X.509").generateCertificate(in);
		}
		final Certificate certificate = ServerKeyStoreManager.getInstance().getServerCertificate();
		assertEquals(certificate, exported);

		for (final String wrong : new String[] { "super", "", " " }) {
			try {
				server.login(ServerUtil.superUser(), wrong);
				fail("logged in with '" + wrong + '\'');
			} catch (final ESException ex) {
				// expected
			}
		}
		final ESUsersession session = server.login(ServerUtil.superUser(), password);
		assertTrue(session.isLoggedIn());
		checkSecretsStayOnTheServer(session);

		// a restart keeps both
		ServerUtil.stopServer();
		ServerKeyStoreManager.getInstance().unloadKeyStore();
		ESServer.FACTORY.createAndStartLocalServer().login(ServerUtil.superUser(), password);
		assertEquals(certificate, ServerKeyStoreManager.getInstance().getServerCertificate());
	}

	private static void checkSecretsStayOnTheServer(ESUsersession session) throws Exception {
		final SessionId sessionId = ((ESUsersessionImpl) session).toInternalAPI().getSessionId();
		assertEquals("256 random bits", 43, sessionId.getId().length());

		final AdminConnectionManager admin = ESWorkspaceProviderImpl.getInstance().getAdminConnectionManager();
		admin.initConnection(((ESUsersessionImpl) session).toInternalAPI().getServerInfo(), sessionId);
		final ACOrgUnitId alice = admin.createUser(sessionId, "alice");
		admin.changeUser(sessionId, alice, "alice", "her password");
		final List<ACUser> users = admin.getUsers(sessionId);
		assertEquals(2, users.size());
		for (final ACUser user : users) {
			assertNull(user.getName(), user.getPassword());
		}
		assertNull(((ACUser) admin.getOrgUnit(sessionId, alice)).getPassword());
		final ConnectionManager connection = ESWorkspaceProviderImpl.getInstance().getConnectionManager();
		assertNull(connection.resolveUser(sessionId, alice).getPassword());

		final ACOrgUnitId bob = admin.createUser(sessionId, "bob");
		try {
			admin.changeUser(sessionId, bob, "alice", "his password");
			fail("two users with one name");
		} catch (final ESException ex) {
			// expected
		}
		admin.deleteUser(sessionId, alice);
		admin.deleteUser(sessionId, bob);
	}
}
