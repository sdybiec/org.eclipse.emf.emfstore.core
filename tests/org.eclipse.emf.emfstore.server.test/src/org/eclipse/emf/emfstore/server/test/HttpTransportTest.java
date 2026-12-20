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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;

import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpClientManager;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreClientUtil;
import org.eclipse.emf.emfstore.internal.common.SocketUtil;
import org.eclipse.emf.emfstore.internal.server.connection.http.HttpEndpoint;
import org.eclipse.emf.emfstore.internal.server.connection.http.HttpWebServer;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.internal.server.model.versioning.LogMessage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests the HTTP transport end to end: Jetty, TLS, compression, the codec and error mapping. It registers its
 * own endpoint, so it runs whichever transport the rest of the suite uses.
 */
public class HttpTransportTest {

	private static final String ENDPOINT = "HttpTransportTestEcho"; //$NON-NLS-1$

	/**
	 * The interface the test endpoint offers.
	 */
	public interface Echo {

		/**
		 * @param value a value
		 * @return the value
		 */
		Object echo(Object value);

		/**
		 * @param a a number
		 * @param b another number
		 * @param negate whether to negate the sum
		 * @return the sum
		 */
		long sum(int a, long b, boolean negate);

		/**
		 * @param message the message
		 * @throws ESException always
		 */
		void deny(String message) throws ESException;

		/**
		 * @throws ESException never
		 */
		void crash() throws ESException;
	}

	/**
	 * The test endpoint.
	 */
	public static class EchoImpl implements Echo {

		/**
		 * {@inheritDoc}
		 */
		public Object echo(Object value) {
			return value;
		}

		/**
		 * {@inheritDoc}
		 */
		public long sum(int a, long b, boolean negate) {
			return negate ? -(a + b) : a + b;
		}

		/**
		 * {@inheritDoc}
		 */
		public void deny(String message) throws ESException {
			throw new AccessControlException(message);
		}

		/**
		 * {@inheritDoc}
		 */
		public void crash() {
			throw new IllegalStateException("internal detail"); //$NON-NLS-1$
		}
	}

	private static HttpClientManager client;
	private static int port;

	@BeforeClass
	public static void beforeClass() throws Exception {
		ServerUtil.startServer();
		KeyStoreManager.getInstance().setupKeys();
		HttpWebServer.getInstance().addEndpoint(new HttpEndpoint(ENDPOINT, Echo.class, new EchoImpl()));
		port = HttpWebServer.getInstance().getPort();
		final ServerInfo serverInfo = EMFStoreClientUtil.createServerInfo("localhost", port, null); //$NON-NLS-1$
		client = new HttpClientManager(ENDPOINT);
		client.initConnection(serverInfo);
	}

	@AfterClass
	public static void afterClass() {
		HttpWebServer.getInstance().removeEndpoint(ENDPOINT);
		ServerUtil.stopServer();
	}

	@Test
	public void valuesTravelBothWays() throws ESException {
		assertEquals("h\u00e9llo", client.callWithResult("echo", Object.class, "h\u00e9llo")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		final List<Object> list = Arrays.<Object> asList(1, 2L, "three", null); //$NON-NLS-1$
		assertEquals(list, client.callWithResult("echo", Object.class, list)); //$NON-NLS-1$
		assertEquals(Long.valueOf(-5L), client.callWithResult("sum", Long.class, 2, 3L, true)); //$NON-NLS-1$
		assertEquals(list, client.callWithListResult("echo", Object.class, list)); //$NON-NLS-1$

		final LogMessage message = VersioningFactory.eINSTANCE.createLogMessage();
		message.setMessage("m"); //$NON-NLS-1$
		final LogMessage echoed = client.callWithResult("echo", LogMessage.class, message); //$NON-NLS-1$
		assertEquals("m", echoed.getMessage()); //$NON-NLS-1$
	}

	@Test
	public void largeValuesStream() throws ESException {
		final byte[] data = new byte[8 * 1024 * 1024];
		for (int i = 0; i < data.length; i++) {
			data[i] = (byte) (i % 7);
		}
		final byte[] echoed = (byte[]) client.callWithResult("echo", Object.class, (Object) data); //$NON-NLS-1$
		assertTrue(Arrays.equals(data, echoed));
	}

	@Test
	public void serverExceptionsKeepTheirType() {
		try {
			client.call("deny", "no access"); //$NON-NLS-1$ //$NON-NLS-2$
			fail();
		} catch (final ESException ex) {
			assertSame(AccessControlException.class, ex.getClass());
			assertEquals("no access", ex.getMessage()); //$NON-NLS-1$
		}
	}

	@Test
	public void otherFailuresArriveAsPlainExceptions() {
		try {
			client.call("crash"); //$NON-NLS-1$
			fail();
		} catch (final ESException ex) {
			assertSame(ESException.class, ex.getClass());
		}
	}

	private static HttpsURLConnection open(String path) throws Exception {
		final HttpsURLConnection connection = (HttpsURLConnection) new URL("https", "localhost", port, path) //$NON-NLS-1$ //$NON-NLS-2$
			.openConnection();
		connection.setSSLSocketFactory(
			SocketUtil.disableSSLv3(KeyStoreManager.getInstance().getSSLContext().getSocketFactory()));
		return connection;
	}

	private static int post(String path, byte[] body) throws Exception {
		final HttpsURLConnection connection = open(path);
		connection.setRequestMethod("POST"); //$NON-NLS-1$
		connection.setDoOutput(true);
		final OutputStream out = connection.getOutputStream();
		out.write(body);
		out.close();
		try {
			return connection.getResponseCode();
		} finally {
			connection.disconnect();
		}
	}

	@Test
	public void malformedRequestsAreRejected() throws Exception {
		final String method = WireFormat.PATH_PREFIX + ENDPOINT + "/echo"; //$NON-NLS-1$
		final HttpsURLConnection get = open(method);
		assertEquals(405, get.getResponseCode());
		get.disconnect();

		assertEquals(400, post(method, new byte[] { 0, 0, 0, 1, 99 }));
		assertEquals(400, post(method, new byte[] { 127, 0, 0, 0 }));
		assertEquals(404, post(WireFormat.PATH_PREFIX + "Nothing/echo", new byte[] { 0, 0, 0, 0 })); //$NON-NLS-1$
		assertEquals(404, post(WireFormat.PATH_PREFIX + ENDPOINT + "/missing", new byte[] { 0, 0, 0, 0 })); //$NON-NLS-1$
	}

	@Test
	public void responsesAreCompressed() throws Exception {
		final HttpsURLConnection connection = open(WireFormat.PATH_PREFIX + ENDPOINT + "/crash"); //$NON-NLS-1$
		connection.setRequestMethod("POST"); //$NON-NLS-1$
		connection.setRequestProperty("Accept-Encoding", "gzip"); //$NON-NLS-1$ //$NON-NLS-2$
		connection.setDoOutput(true);
		final OutputStream out = connection.getOutputStream();
		out.write(new byte[] { 0, 0, 0, 0 });
		out.close();
		try {
			assertEquals(200, connection.getResponseCode());
			assertEquals("gzip", connection.getContentEncoding()); //$NON-NLS-1$
		} catch (final IOException ex) {
			throw ex;
		} finally {
			connection.disconnect();
		}
	}
}
