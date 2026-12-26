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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Properties;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.swtbot.eclipse.finder.SWTWorkbenchBot;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** A test of views against a new server that is reached over HTTPS. It has one project, "Shared". */
public abstract class AbstractServerViewTest {

	private static final int TIMEOUT = 20000;

	/** Drives the workbench. */
	protected final SWTWorkbenchBot bot = new SWTWorkbenchBot();
	/** The server. */
	protected ESServer server;
	/** The super user's session. */
	protected ESUsersession session;
	private ConnectionManager oldConnection;
	private AdminConnectionManager oldAdminConnection;

	/** @return the folder of the server */
	protected static Path home() {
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
	public void startServer() throws Exception {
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
	}

	/** Leaves nothing for other tests. */
	@After
	public void stopServer() throws Exception {
		for (final SWTBotView view : bot.views()) {
			if (view.getReference().getId().startsWith("org.eclipse.emf.emfstore.")) {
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
	}

	/** Opens a view. */
	protected static void showView(final String id) {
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
	protected interface Expectation {
		boolean isMet() throws Exception;
	}

	/** Waits until something is true. */
	protected void await(final String what, final Expectation expectation) {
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
}
