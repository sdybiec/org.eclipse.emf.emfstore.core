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
package org.eclipse.emf.emfstore.client.test.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.admin.AdminClient;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.swtbot.eclipse.finder.SWTWorkbenchBot;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTable;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotToolbarButton;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The views of servers and of their administration, against a server that is reached over HTTPS. */
public class ServerViewsTest {

	private static final String SERVERS = "org.eclipse.emf.emfstore.client.ui.views.RepositoryView";
	private static final String ADMINISTRATION = "org.eclipse.emf.emfstore.client.ui.admin.ServerAdministrationView";
	private static final int TIMEOUT = 20000;

	private final SWTWorkbenchBot bot = new SWTWorkbenchBot();
	private ConnectionManager oldConnection;
	private AdminConnectionManager oldAdminConnection;
	private ESServer server;
	private ESUsersession session;

	private static Path home() {
		return new File(ServerConfiguration.getServerHome()).toPath();
	}

	private static File passwordFile() {
		return new File(ServerConfiguration.getConfDirectory(), "initial-super-user-password.txt");
	}

	private static void deleteServer() throws IOException {
		assertTrue(CommonUtil.isTesting());
		new File(ServerConfiguration.getServerKeyStorePath()).delete();
		ServerKeyStoreManager.getCertificateFile().delete();
		new File(ServerConfiguration.getConfFile()).delete();
		passwordFile().delete();
		final File[] files = home().toFile().listFiles();
		for (final File file : files == null ? new File[0] : files) {
			if (file.getName().startsWith("project-") || file.getName().startsWith("storage.uss")
				|| "audit".equals(file.getName()) || "backups".equals(file.getName())) {
				FileUtils.forceDelete(file);
			}
		}
		ServerConfiguration.setProperties(new Properties(), false);
		ServerKeyStoreManager.getInstance().unloadKeyStore();
	}

	/** Starts a new server with an administration interface, and shares a project. */
	@Before
	public void before() throws Exception {
		CommonUtil.setTesting(true);
		ServerUtil.stopServer();
		deleteServer();
		System.setProperty(ServerConfiguration.ADMIN_PORT, "0");
		final ESWorkspaceProviderImpl workspace = ESWorkspaceProviderImpl.getInstance();
		oldConnection = workspace.getConnectionManager();
		oldAdminConnection = workspace.getAdminConnectionManager();
		workspace.setConnectionManager(new HttpConnectionManager());
		workspace.setAdminConnectionManager(new HttpAdminConnectionManager());
		server = ESServer.FACTORY.createAndStartLocalServer();
		server.setName("Test server");
		session = server.login(ServerUtil.superUser(),
			new String(Files.readAllBytes(passwordFile().toPath()), StandardCharsets.US_ASCII).trim());
		ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("Shared")
			.shareProject(session, new NullProgressMonitor());
		showView(SERVERS);
	}

	/** Leaves nothing for other tests. */
	@After
	public void after() throws Exception {
		bot.viewById(SERVERS).close();
		for (final SWTBotView view : bot.views()) {
			if (ADMINISTRATION.equals(view.getReference().getId())) {
				view.close();
			}
		}
		for (final ESLocalProject project : new ArrayList<ESLocalProject>(
			ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects())) {
			project.delete(new NullProgressMonitor());
		}
		try {
			session.logout();
		} catch (final ESException ex) {
			// the test ended the session or the server
			assertFalse(ex.toString(), ex.getMessage().isEmpty());
		}
		ESWorkspaceProvider.INSTANCE.getWorkspace().removeServer(server);
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(oldConnection);
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(oldAdminConnection);
		ServerUtil.stopServer();
		System.clearProperty(ServerConfiguration.ADMIN_PORT);
		deleteServer();
		// the view remembers the address
		InstanceScope.INSTANCE.getNode("org.eclipse.emf.emfstore.client.ui.admin").node("addresses").clear();
	}

	private static void showView(final String id) {
		UIThreadRunnable.syncExec(new VoidResult() {
			public void run() {
				try {
					PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().showView(id);
				} catch (final PartInitException ex) {
					throw new IllegalStateException(ex);
				}
			}
		});
	}

	/** Something that is true sooner or later. */
	private interface Expectation {
		boolean isMet() throws Exception;
	}

	private void await(final String what, final Expectation expectation) {
		bot.waitUntil(new DefaultCondition() {
			// BEGIN SUPRESS CATCH EXCEPTION
			public boolean test() throws Exception {
				return expectation.isMet();
			}
			// END SUPRESS CATCH EXCEPTION

			public String getFailureMessage() {
				return what;
			}
		}, TIMEOUT);
	}

	// ---- the servers

	private SWTBotTree tree() {
		return bot.viewById(SERVERS).bot().tree();
	}

	private SWTBotTreeItem serverItem() {
		for (final SWTBotTreeItem item : tree().getAllItems()) {
			if (item.getText().startsWith("Test server [")) {
				return item;
			}
		}
		throw new IllegalStateException("no server");
	}

	private void awaitBelowServer(String... names) {
		await("expected " + List.of(names), () -> List.of(names).equals(serverItem().getNodes()));
	}

	/**
	 * The view lists the projects of a server that the user is logged in to, and shows what the commands change.
	 */
	@Test
	public void showsTheProjectsOfAServer() throws Exception {
		awaitBelowServer("Shared (checked out)");
		assertTrue(serverItem().getText(), serverItem().getText().endsWith("] as " + ServerUtil.superUser()));

		serverItem().select().contextMenu("Create new project...").click();
		final SWTBotShell dialog = bot.shell("Create new project");
		dialog.bot().text().setText("Another");
		dialog.bot().button("OK").click();
		awaitBelowServer("Another", "Shared (checked out)");

		serverItem().getNode("Another").select().contextMenu("Delete on server").click();
		bot.button("Yes").click();
		awaitBelowServer("Shared (checked out)");

		serverItem().select().contextMenu("Logout").click();
		awaitBelowServer("Not logged in. Double-click to log in.");
		assertFalse(serverItem().getText(), serverItem().getText().contains(" as "));
	}

	/** Closing the dialog for a new project creates none. */
	@Test
	public void aCancelledDialogCreatesNoProject() throws Exception {
		awaitBelowServer("Shared (checked out)");
		serverItem().select().contextMenu("Create new project...").click();
		bot.shell("Create new project").bot().button("Cancel").click();
		// the command is over once the view answers again
		serverItem().select();
		assertEquals(1, server.getRemoteProjects(session).size());
	}

	private static long logins() throws IOException {
		return ((List<?>) AdminClient.local(home()).get("/admin/audit?limit=1000")).stream()
			.filter(line -> "logIn".equals(((Map<?, ?>) line).get("action"))).count();
	}

	/** Every command of the old view is offered again where it applies, and a menu asks the server once. */
	@Test
	public void offersTheCommands() throws Exception {
		awaitBelowServer("Shared (checked out)");
		final long before = logins();
		final List<String> ofServer = serverItem().select().contextMenu().menuItems();
		assertTrue(logins() - before + " logins", logins() - before <= 1);
		for (final String command : List.of("Logout", "Create new project...", "Manage Users/Groups...",
			"Register EPackage", "Remove repository", "New Repository...", "Server Properties", "Administer Server")) {
			assertTrue(command + " in " + ofServer, ofServer.contains(command));
		}
		assertFalse(ofServer.toString(), ofServer.contains("Login"));
		assertFalse(ofServer.toString(), ofServer.contains("Checkout"));

		final List<String> ofProject = serverItem().getNode(0).select().contextMenu().menuItems();
		for (final String command : List.of("Checkout", "Checkout Branch...", "Export project history",
			"Import Project History", "Delete on server", "Project Properties")) {
			assertTrue(command + " in " + ofProject, ofProject.contains(command));
		}
		assertFalse(ofProject.toString(), ofProject.contains("Administer Server"));
	}

	/** A server that doesn't answer is shown with the reason, without a dialog. */
	@Test
	public void saysWhenAServerDoesNotAnswer() {
		awaitBelowServer("Shared (checked out)");
		ServerUtil.stopServer();
		bot.viewById(SERVERS).toolbarButton("Refresh").click();
		await("no reason", () -> serverItem().getNodes().get(0).startsWith("The projects could not be loaded: "));
	}

	// ---- the administration

	private static void click(SWTBotView view, String action) {
		for (final SWTBotToolbarButton button : view.getToolbarButtons()) {
			if (action.equals(button.getText()) || action.equals(button.getToolTipText())) {
				button.click();
				return;
			}
		}
		throw new IllegalStateException("no button " + action);
	}

	private SWTBotView administer() throws Exception {
		awaitBelowServer("Shared (checked out)");
		serverItem().select().contextMenu("Administer Server").click();
		final SWTBotView view = bot.viewById(ADMINISTRATION);
		// the test's interface is on another port than usual
		awaitMessage("Can't reach the server at https://localhost:8090");
		click(view, "Change Address...");
		final SWTBotShell dialog = bot.shell("Address of the administration interface");
		dialog.bot().text().setText((String) Json.parseObject(
			Files.readString(home().resolve(AdminClient.ACCESS_FILE))).get("url"));
		dialog.bot().button("OK").click();
		await("not connected", () -> tab("Overview").rowCount() > 0);
		return view;
	}

	private void awaitMessage(final String start) {
		await("expected: " + start,
			() -> bot.viewById(ADMINISTRATION).bot().label(1).getText().startsWith(start));
	}

	private SWTBotTable tab(String title) {
		final SWTBotView view = bot.viewById(ADMINISTRATION);
		view.bot().tabItem(title).activate();
		return view.bot().table();
	}

	private static Map<?, ?> status() throws IOException {
		return (Map<?, ?>) AdminClient.local(home()).get("/admin/status");
	}

	/** The view shows what the server holds, with the session that the user has already. */
	@Test
	public void showsWhatTheServerDoes() throws Exception {
		final SWTBotView view = administer();
		assertEquals("Test server as " + ServerUtil.superUser(), view.bot().label(0).getText());
		assertEquals("yes", tab("Overview").cell(tab("Overview").indexOf("Accepts changes"), 1));
		assertEquals("Shared", tab("Projects").cell(0, 0));
		assertEquals(ServerUtil.superUser(), tab("Users").cell(0, 0));
		assertEquals("server-admin, project-admin: Shared", tab("Users").cell(0, 1));
		assertEquals(ServerUtil.superUser(), tab("Sessions").cell(0, 0));
		assertEquals(0, tab("Sync leases").rowCount());
		assertTrue(tab("Audit log").rowCount() > 0);
	}

	/** Backups and maintenance work from the view. */
	@Test
	public void runsTheServer() throws Exception {
		final SWTBotView view = administer();
		assertEquals(0, tab("Backups").rowCount());
		click(view, "Back Up Now");
		awaitMessage("Backup made: ");
		assertEquals(1, tab("Backups").rowCount());

		click(view, "Start Maintenance...");
		final SWTBotShell dialog = bot.shell("Server Administration");
		dialog.bot().text().setText("Back at noon");
		dialog.bot().button("OK").click();
		awaitMessage("The server accepts no changes, and none are running.");
		assertEquals("Back at noon", status().get("maintenance"));
		assertEquals("Back at noon", tab("Overview").cell(tab("Overview").indexOf("Maintenance message"), 1));

		click(view, "End Maintenance");
		awaitMessage("The server accepts changes again.");
		assertEquals(Boolean.TRUE, status().get("acceptsChanges"));
	}

	/** The view says what takes up space, and deletes old versions once the user has seen how much that frees. */
	@Test
	public void trimsTheHistory() throws Exception {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects().get(0);
		for (int i = 0; i < 2; i++) {
			Add.toProject(project, Create.testElement());
			project.commit(new NullProgressMonitor());
		}
		final SWTBotView view = administer();
		assertEquals("Shared", tab("Storage").cell(0, 0));
		assertEquals("2", tab("Storage").cell(0, 5));
		assertEquals("0", tab("Storage").cell(0, 6));

		tab("Storage").select(0);
		view.bot().button("Trim History...").click();
		bot.shell("Server Administration").bot().button("OK").click();
		awaitMessage("There is nothing to delete.");

		for (final String answer : List.of("Cancel", "OK")) {
			tab("Storage").select(0);
			view.bot().button("Trim History...").click();
			final SWTBotShell days = bot.shell("Server Administration");
			days.bot().text().setText("0");
			days.bot().button("OK").click();
			await("no question", () -> bot.shell("Server Administration").bot().label(0).getText()
				.contains("before version 2"));
			bot.shell("Server Administration").bot().button(answer).click();
			await("still running", () -> view.getToolbarButtons().stream()
				.anyMatch(button -> "Refresh".equals(button.getToolTipText()) && button.isEnabled()));
			assertEquals("OK".equals(answer) ? "2" : "0", tab("Storage").cell(0, 6));
		}
		awaitMessage("The history of Shared is trimmed. That freed ");
	}

	/**
	 * A deleted project comes back.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void restoresADeletedProject() throws Exception {
		final SWTBotView view = administer();
		assertEquals(0, tab("Deleted projects").rowCount());
		ESWorkspaceProviderImpl.getInstance().getConnectionManager().deleteProject(
			((ESUsersessionImpl) session).toInternalAPI().getSessionId(),
			((ESLocalProjectImpl) ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects().get(0))
				.toInternalAPI().getProjectId(),
			true);
		click(view, "Refresh");
		await("not in the trash", () -> tab("Deleted projects").rowCount() == 1);
		assertEquals("Shared", tab("Deleted projects").cell(0, 0));
		tab("Deleted projects").select(0);
		view.bot().button("Restore Project...").click();
		bot.shell("Server Administration").bot().button("OK").click();
		awaitMessage("Shared is on the server again.");
		assertEquals(0, tab("Deleted projects").rowCount());
	}

	/** A client that is stuck loses its lease. */
	@Test
	public void releasesALease() throws Exception {
		final SWTBotView view = administer();
		ESWorkspaceProviderImpl.getInstance().getConnectionManager().acquireProjectLease(
			((ESUsersessionImpl) session).toInternalAPI().getSessionId(),
			((ESLocalProjectImpl) ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects().get(0))
				.toInternalAPI().getProjectId(),
			1000L);
		click(view, "Refresh");
		await("no lease", () -> tab("Sync leases").rowCount() == 1);
		tab("Sync leases").select(0);
		view.bot().button("Release Lease...").click();
		bot.shell("Server Administration").bot().button("OK").click();
		awaitMessage("The lease of Shared is released.");
		assertEquals(0L, status().get("leases"));
	}

	/**
	 * An administrator disables an account and enables it again.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void disablesAnAccount() throws Exception {
		AdminClient.local(home()).post("/admin/users/create", Json.object("name", "bob", "password", "his password"));
		final SWTBotView view = administer();
		final SWTBotTable users = tab("Users");
		for (final String expected : new String[] { "disabled", "enabled" }) {
			users.select(users.indexOf("bob"));
			view.bot().button("Disable or Enable...").click();
			bot.shell("Server Administration").bot().button("OK").click();
			awaitMessage("The account bob is " + expected);
			assertEquals("disabled".equals(expected) ? "yes" : "no", users.cell(users.indexOf("bob"), "Disabled"));
		}
		assertEquals(0, tab("Groups").rowCount());
	}

	/** Ending the user's own session ends the view's access too, and both views say so. */
	@Test
	public void endsASession() throws Exception {
		final SWTBotView view = administer();
		tab("Sessions").select(0);
		view.bot().button("End Session...").click();
		bot.shell("Server Administration").bot().button("OK").click();
		awaitMessage("Log in as an administrator or operator of this server.");
		assertEquals(0L, status().get("sessions"));
		assertEquals(0, tab("Projects").rowCount());

		bot.viewById(SERVERS).toolbarButton("Refresh").click();
		await("no reason", () -> serverItem().getNodes().get(0).startsWith("The projects could not be loaded: "));
	}
}
