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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.channels.ServerSocketChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLSocketFactory;

import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.server.connection.http.HttpEndpoint;
import org.eclipse.emf.emfstore.internal.server.connection.http.HttpWebServer;
import org.junit.Test;

/**
 * Tests that no client waits long for a web server that stopped just when the client connected.
 */
public class StoppingWebServerTest {

	private static final String ENDPOINT = "StoppingWebServerTest"; //$NON-NLS-1$
	private static final int STOPS = 40;
	private static final int CLIENTS = 8;
	private static final int PATIENCE_MS = 3000;
	/** The first byte of a TLS handshake. */
	private static final int TLS_HANDSHAKE = 22;

	/** An interface that is never called. */
	public interface Nothing {
		/** Does nothing. */
		void nothing();
	}

	@Test
	public void aStoppedServerLeavesNoConnectionOpen() throws Exception {
		// prepares the server's keys and its port
		ServerUtil.startServer();
		ServerUtil.stopServer();
		final AtomicInteger connected = new AtomicInteger();
		final AtomicInteger forgotten = new AtomicInteger();
		for (int i = 0; i < STOPS && forgotten.get() == 0; i++) {
			startWebServer();
			final int port = HttpWebServer.getInstance().getPort();
			final AtomicBoolean stopped = new AtomicBoolean();
			final List<Thread> clients = new ArrayList<Thread>();
			for (int j = 0; j < CLIENTS; j++) {
				final Thread client = new Thread(() -> connect(port, stopped, connected, forgotten));
				client.start();
				clients.add(client);
			}
			Thread.sleep(5);
			HttpWebServer.getInstance().removeEndpoint(ENDPOINT);
			stopped.set(true);
			for (final Thread client : clients) {
				client.join();
			}
		}
		assertTrue(connected.get() > 0);
		assertEquals(0, forgotten.get());
	}

	/** A connection that only the connector knows stays open when it is garbage collected, so it must not be lost. */
	@Test
	public void aForgottenConnectionIsClosedAlsoAfterAGarbageCollection() throws Exception {
		ServerUtil.startServer();
		ServerUtil.stopServer();
		startWebServer();
		try (ServerSocketChannel listening = ServerSocketChannel.open().bind(null);
			Socket client = new Socket("localhost", listening.socket().getLocalPort())) { //$NON-NLS-1$
			try {
				acceptAndForget(listening);
				System.gc();
			} finally {
				HttpWebServer.getInstance().removeEndpoint(ENDPOINT);
			}
			client.setSoTimeout(PATIENCE_MS);
			assertEquals(-1, client.getInputStream().read());
		}
	}

	/* does what Jetty does for a connection until it forgets it */
	private static void acceptAndForget(ServerSocketChannel listening) throws Exception {
		final Field field = HttpWebServer.class.getDeclaredField("server"); //$NON-NLS-1$
		field.setAccessible(true);
		final Object server = field.get(HttpWebServer.getInstance());
		final Object connector = ((Object[]) server.getClass().getMethod("getConnectors").invoke(server))[0]; //$NON-NLS-1$
		final Method configure = connector.getClass().getDeclaredMethod("configure", Socket.class); //$NON-NLS-1$
		configure.setAccessible(true);
		configure.invoke(connector, listening.accept().socket());
	}

	private static void startWebServer() throws Exception {
		HttpWebServer.getInstance().addEndpoint(new HttpEndpoint(ENDPOINT, Nothing.class, (Nothing) () -> {
			// never called
		}, session -> {
			// never called
		}));
	}

	/* connects again and again, and then sees whether the server closes the connections */
	private static void connect(int port, AtomicBoolean stopped, AtomicInteger connected, AtomicInteger forgotten) {
		final List<Socket> sockets = new ArrayList<Socket>();
		try {
			while (!stopped.get()) {
				sockets.add(new Socket("localhost", port)); //$NON-NLS-1$
				connected.incrementAndGet();
				Thread.sleep(1);
			}
		} catch (final IOException | InterruptedException ex) {
			// the server has stopped
		}
		for (final Socket socket : sockets) {
			try (Socket current = socket) {
				current.setSoTimeout(PATIENCE_MS);
				// Like a real client, which starts with the TLS handshake. If the port closes just while a connection is made,
				// Linux may drop it without telling the client, who only learns that when it sends something.
				current.getOutputStream().write(TLS_HANDSHAKE);
				current.getInputStream().read();
			} catch (final SocketTimeoutException ex) {
				forgotten.incrementAndGet();
				return;
			} catch (final IOException ex) {
				// closed by the server
				continue;
			}
		}
	}

	/** Servers before this fix do that. */
	@Test
	public void aWatchGivesUpSoonIfTheServerForgetsIt() throws Exception {
		final Constructor<?> constructor = Class
			.forName("org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpProjectEventStream") //$NON-NLS-1$
			.getDeclaredConstructor(URL.class, SSLSocketFactory.class, HostnameVerifier.class, String.class, String.class);
		constructor.setAccessible(true);
		try (ServerSocket silent = new ServerSocket(0)) {
			final URL url = new URL("https://localhost:" + silent.getLocalPort() + '/'); //$NON-NLS-1$
			final long start = System.nanoTime();
			try {
				constructor.newInstance(url, SSLSocketFactory.getDefault(), (HostnameVerifier) (host, session) -> true,
					"session", "project"); //$NON-NLS-1$ //$NON-NLS-2$
				fail();
			} catch (final InvocationTargetException ex) {
				assertTrue(String.valueOf(ex.getCause()), ex.getCause() instanceof SocketTimeoutException);
			}
			assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 20);
		}
	}
}
