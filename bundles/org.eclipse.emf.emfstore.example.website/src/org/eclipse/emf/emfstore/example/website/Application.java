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
package org.eclipse.emf.emfstore.example.website;

import java.io.File;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;

/**
 * Runs the site. The README of this bundle lists the settings, which are environment variables.
 */
@SuppressWarnings("nls")
public class Application implements IApplication {

	private static final String PREFIX = "SITE_";
	private static final long CACHE_BYTES = 100_000_000;
	private static final int DEMO_PLAYERS = 1000;
	private static final int DEMO_CHANGES = 10;
	private static final long DEMO_SECONDS = 3;

	private final CountDownLatch stopped = new CountDownLatch(1);

	@Override
	public Object start(IApplicationContext context) throws Exception {
		context.applicationRunning();
		final String user = required("USER");
		final String password = required("PASSWORD");
		required("SERVER_CERTIFICATE");
		final ESServer server = MainServer.create();
		final boolean demo = Boolean.parseBoolean(setting("DEMO", "false"));
		final SampleAuthor author = demo
			? new SampleAuthor(server.login(user, password), DEMO_PLAYERS, new NullProgressMonitor()) : null;
		final String project = demo ? author.getProject().getGlobalProjectId().getId() : required("PROJECT");
		final String folder = setting("FOLDER", null);
		final InetSocketAddress address = new InetSocketAddress(setting("HOST", "localhost"),
			Integer.parseInt(setting("PORT", "8000")));
		try (WebSite site = new WebSite(server, project, user, password, folder == null ? null : new File(folder), address,
			CACHE_BYTES)) {
			System.out.println("Open http://" + address.getHostString() + ':' + site.getPort() + '/');
			run(author);
		}
		return EXIT_OK;
	}

	private void run(SampleAuthor author) throws InterruptedException {
		while (!stopped.await(DEMO_SECONDS, TimeUnit.SECONDS)) {
			if (author != null) {
				try {
					author.win(DEMO_CHANGES);
					author.winAtTheTop();
					author.getProject().commit(new NullProgressMonitor());
				} catch (final ESException ex) {
					// tries again with the next changes
					System.err.println("Could not commit: " + ex.getMessage());
				}
			}
		}
	}

	private static String required(String name) {
		final String value = setting(name, null);
		if (value == null) {
			throw new IllegalArgumentException("Set the environment variable " + PREFIX + name + '.');
		}
		return value;
	}

	static String setting(String name, String standard) {
		final String value = System.getenv(PREFIX + name);
		return value == null || value.isBlank() ? standard : value;
	}

	@Override
	public void stop() {
		stopped.countDown();
	}
}
