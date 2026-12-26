/*
 * Copyright (c) 2026 Contributors to this EMFStore fork.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package com.humanfactor.emf.bindery.benchmark.tests;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;

/**
 * Runs an EMFStore server with its default configuration, on the port and with the key store the controller gives.
 * Works with EMFStore 1.9.0 and the fork, which name the port setting differently.
 */
public final class EmfStoreServer implements IApplication {

	@Override
	public Object start(IApplicationContext context) throws Exception {
		int port = Integer.getInteger("benchmark.port");
		Path keyStore = Path.of(ServerConfiguration.getServerKeyStorePath());
		Files.createDirectories(keyStore.getParent());
		Files.copy(Path.of(System.getProperty("benchmark.keystore")), keyStore);
		Properties properties = new Properties();
		try (InputStream in = ServerConfiguration.class.getResourceAsStream(ServerConfiguration.ES_PROPERTIES)) {
			properties.load(in);
		}
		properties.setProperty("emfstore.connection.port", Integer.toString(port));
		properties.setProperty("emfstore.connection.xmlrpc.port", Integer.toString(port));
		properties.setProperty(ServerConfiguration.KEYSTORE_ALIAS, "benchmark");
		properties.setProperty(ServerConfiguration.KEYSTORE_PASSWORD, "benchmark");
		properties.setProperty(ServerConfiguration.SUPER_USER_PASSWORD, "super");
		properties.setProperty(ServerConfiguration.AUTHENTICATION_POLICY, "spfv");
		Path conf = Path.of(ServerConfiguration.getConfFile());
		Files.createDirectories(conf.getParent());
		try (OutputStream out = Files.newOutputStream(conf)) {
			properties.store(out, "benchmark");
		}
		// accounts of the many-users scenario; "grant" of the client adds them to the project
		StringBuilder users = new StringBuilder();
		for (int i = 1; i < 100; i++) {
			users.append("u" + i + "=u" + i + "\n");
		}
		Files.writeString(Path.of(ServerConfiguration.getDefaultSPFVFilePath()), users);
		EMFStoreController.runAsNewThread();
		Thread.currentThread().join();
		return EXIT_OK;
	}

	@Override
	public void stop() {
		// the controller ends the process
	}
}
