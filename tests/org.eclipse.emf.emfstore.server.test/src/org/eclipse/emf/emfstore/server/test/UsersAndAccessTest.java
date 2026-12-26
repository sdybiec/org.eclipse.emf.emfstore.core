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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.PropertiesFile;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.DisabledUsers;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.After;
import org.junit.Test;

/** Tests how administrators manage passwords, accounts, groups and the server's certificate. */
public class UsersAndAccessTest extends AbstractAdministrationTest {

	private static final String SUCCESSOR = "successor of ";

	/** Removes what this client has learned from the servers. */
	@After
	public void forgetCertificates() throws Exception {
		for (final String alias : new ArrayList<String>(KeyStoreManager.getInstance().getCertificates())) {
			if (alias.startsWith(SUCCESSOR)) {
				KeyStoreManager.getInstance().removeCertificate(alias);
			}
		}
	}

	private void createUser(String name) {
		environment.put("EMFSTORE_NEW_PASSWORD", PASSWORD);
		cli("user-create", name);
	}

	private void assertLoginRefused(String user, String password, String expected) {
		try {
			server.login(user, password);
			fail(user + " logged in");
		} catch (final ESException ex) {
			assertTrue(ex.getMessage(), expected == null || ex.getMessage().contains(expected));
			assertTrue(ex.getMessage(), expected != null || !ex.getMessage().contains("disabled"));
		}
	}

	private Map<String, Object> named(String name, String command) {
		for (final Map<String, Object> row : list(command)) {
			if (name.equals(row.get("name"))) {
				return row;
			}
		}
		throw new AssertionError(name);
	}

	// ---- passwords

	/**
	 * A new server keeps passwords itself, so an administrator can create a user who can log in at once.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aNewServerKeepsPasswords() throws Exception {
		createUser("alice");
		server.login("alice", PASSWORD);
		assertEquals("model", object("status").get("passwords"));
	}

	/**
	 * A password file that was put into the folder of a new server is used.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aPreparedPasswordFileIsUsed() throws Exception {
		ServerUtil.stopServer();
		deleteServer();
		final File file = new File(ServerConfiguration.getDefaultSPFVFilePath());
		file.getParentFile().mkdirs();
		Files.write(file.toPath(), ("alice=" + PASSWORD).getBytes(StandardCharsets.ISO_8859_1));
		start();
		cli("user-create", "alice");
		server.login("alice", PASSWORD);
		assertEquals("spfv", object("status").get("passwords"));
	}

	/**
	 * Passwords move from the file into the server's data, and nobody needs a new one.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void passwordsMoveIntoTheServer() throws Exception {
		restartWith(ServerConfiguration.AUTHENTICATION_POLICY, "spfv");
		cli("user-create", "alice");
		cli("user-create", "bob");
		refused("no passwords", "passwords-import");
		final File file = new File(ServerConfiguration.getDefaultSPFVFilePath());
		PropertiesFile.update(file, Map.of("alice", PASSWORD, "carol", "x"));
		server.login("alice", PASSWORD);

		final Map<String, Object> answer = object("passwords-import");
		assertEquals(List.of("alice"), answer.get("imported"));
		assertEquals(List.of("bob"), answer.get("usersWithoutPassword"));
		assertEquals(List.of("carol"), answer.get("passwordsWithoutUser"));
		assertTrue(file.delete());
		server.login("alice", PASSWORD);
		assertLoginRefused("alice", "wrong", null);
		refused("doesn't read passwords", "passwords-import");
		restartWith("unused", "x");
		server.login("alice", PASSWORD);
		environment.put("EMFSTORE_NEW_PASSWORD", "another password");
		cli("user-password", "alice");
		server.login("alice", "another password");
	}

	// ---- accounts

	/**
	 * A disabled user is logged out and can't log in, also after a restart, until the account is enabled again.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aDisabledUserCannotLogIn() throws Exception {
		createUser("alice");
		final ESUsersession alice = server.login("alice", PASSWORD);
		cli("user-disable", "alice");
		assertEquals(Boolean.TRUE, named("alice", "users").get("disabled"));
		assertEquals(1, list("sessions").size());
		try {
			connection().getProjectList(id(alice));
			fail("the session goes on");
		} catch (final ESException ex) {
			assertNotEquals(null, ex.getMessage());
		}
		assertLoginRefused("alice", PASSWORD, "disabled");
		// this doesn't tell strangers which accounts exist
		assertLoginRefused("alice", "wrong", null);
		restartWith("unused", "x");
		assertLoginRefused("alice", PASSWORD, "disabled");
		cli("user-enable", "alice");
		server.login("alice", PASSWORD);
		refused("super user", "user-disable", ServerUtil.superUser());
	}

	/**
	 * Clients can't change the mark of a disabled account, although they can set other properties of users.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void clientsCannotDisableUsers() throws Exception {
		createUser("alice");
		final ACUser user = ModelUtil
			.clone(((ESUsersessionImpl) server.login("alice", PASSWORD)).toInternalAPI().getACUser());
		DisabledUsers.setDisabled(user, true);
		try {
			connection().transmitProperty(id(admin), user.getProperties().get(0), user, projectId(share("properties")));
			fail("accepted");
		} catch (final ESException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains("can't set"));
		}
		assertEquals(Boolean.FALSE, named("alice", "users").get("disabled"));
	}

	// ---- groups

	/**
	 * Members of a group have its roles, also through a group in the group.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void groupsHaveRoles() throws Exception {
		createUser("alice");
		final String project = projectId(share("grouped")).getId();
		final ESUsersession alice = server.login("alice", PASSWORD);
		cli("group-create", "editors");
		cli("group-create", "team");
		cli("group-role", "editors", "writer", project);
		cli("group-add", "editors", "team", "--group");
		assertEquals(0, server.getRemoteProjects(alice).size());
		cli("group-add", "team", "alice");
		assertEquals(1, server.getRemoteProjects(alice).size());
		assertEquals(List.of("writer: grouped"), named("editors", "groups").get("roles"));
		assertEquals(List.of("group team"), named("editors", "groups").get("members"));
		assertEquals(List.of("team"), named("alice", "users").get("groups"));

		refused("contain itself", "group-add", "team", "editors", "--group");
		refused("contain itself", "group-add", "team", "team", "--group");
		refused("no user bob", "group-add", "team", "bob");
		refused("no group admins", "group-add", "admins", "alice");
		refused("no member", "group-remove", "editors", "alice");
		cli("group-remove", "team", "alice");
		assertEquals(0, server.getRemoteProjects(alice).size());

		cli("group-add", "team", "alice");
		cli("group-role", "team", "server-admin");
		assertEquals("alice", as("alice", PASSWORD).get("/admin/users") == null ? null : "alice");
		cli("group-role", "team", "none");
		assertRefused(401, () -> as("alice", PASSWORD).get("/admin/users"));
		cli("group-delete", "team");
		assertEquals(1, list("groups").size());
		assertEquals(0, server.getRemoteProjects(alice).size());
		server.login("alice", PASSWORD);
	}

	// ---- the certificate

	/**
	 * A client learns the next certificate when it logs in, so replacing it interrupts nobody. A password that was
	 * encrypted for the old key still works.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void replacingTheCertificateInterruptsNobody() throws Exception {
		createUser("alice");
		final ESUsersession early = server.login("alice", PASSWORD);
		final String oldPassword = ((ESUsersessionImpl) early).toInternalAPI().getPassword();
		refused("No certificate is prepared", "certificate-switch");
		final Object before = object("certificate").get("fingerprint");
		refused("no host name", "certificate-prepare", "--hosts", "a b");
		final Object next = object("certificate-prepare", "--hosts", "store.example.com,192.0.2.7").get("next");
		assertNotEquals(before, next);
		assertEquals(before, object("certificate").get("fingerprint"));
		assertTrue(ServerKeyStoreManager.getNextCertificateFile().exists());
		assertEquals(0, successors());

		admin = server.login(ServerUtil.superUser(), superPassword());
		assertEquals(1, successors());
		assertEquals(next, object("certificate-switch").get("fingerprint"));
		assertNull(object("certificate").get("next"));
		assertFalse(ServerKeyStoreManager.getNextCertificateFile().exists());
		// both sessions go on, over new connections with the new certificate
		connection().getProjectList(id(admin));
		connection().getProjectList(id(early));
		assertTrue(((ESUsersessionImpl) early).toInternalAPI().getPassword().equals(oldPassword));
		early.logout();
		((ESUsersessionImpl) early).toInternalAPI().logIn();
		server.login("alice", PASSWORD);
		assertEquals(next.toString().replace(":", "").toLowerCase(), access().get("certificate"));

		// a second time, because the client now has to find the successor of a successor
		cli("certificate-prepare");
		admin = server.login(ServerUtil.superUser(), superPassword());
		cli("certificate-switch", "--delete-old-keys");
		assertEquals(0L, object("certificate").get("oldKeys"));
		connection().getProjectList(id(admin));
		server.login("alice", PASSWORD);
		restartWith("unused", "x");
		server.login("alice", PASSWORD);
	}

	/**
	 * A client that did not log in between has to import the new certificate.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aClientThatMissedTheNextCertificateRefusesTheServer() throws Exception {
		createUser("alice");
		cli("certificate-prepare");
		cli("certificate-switch");
		assertLoginRefused("alice", PASSWORD, "certificate");
		KeyStoreManager.getInstance().addCertificate("imported",
			ServerKeyStoreManager.getCertificateFile().getPath());
		try {
			server.login("alice", PASSWORD);
		} finally {
			KeyStoreManager.getInstance().removeCertificate("imported");
		}
	}

	private static String superPassword() throws Exception {
		return new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim();
	}

	private static long successors() throws Exception {
		return KeyStoreManager.getInstance().getCertificates().stream()
			.filter(alias -> alias.startsWith(SUCCESSOR)).count();
	}
}
