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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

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
import org.eclipse.emf.emfstore.internal.server.exceptions.ConnectionException;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidInputException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SessionTimedOutException;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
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

		/**
		 * @param sessionId the caller's session
		 * @param value a value
		 * @return the value
		 */
		Object secured(SessionId sessionId, Object value) throws InvalidInputException;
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

		/**
		 * {@inheritDoc}
		 */
		public Object secured(SessionId sessionId, Object value) throws InvalidInputException {
			SECURED_CALLS.incrementAndGet();
			if (sessionId == null) {
				throw new InvalidInputException("no session"); //$NON-NLS-1$
			}
			assertEquals(GOOD_SESSION, sessionId.getId());
			return value;
		}
	}

	private static final String GOOD_SESSION = "good-session_1"; //$NON-NLS-1$
	private static final AtomicInteger SECURED_CALLS = new AtomicInteger();

	private static SessionId session(String id) {
		final SessionId sessionId = org.eclipse.emf.emfstore.internal.server.model.ModelFactory.eINSTANCE
			.createSessionId();
		sessionId.setId(id);
		return sessionId;
	}

	private static HttpClientManager client;
	private static int port;

	@BeforeClass
	public static void beforeClass() throws Exception {
		ServerUtil.startServer();
		KeyStoreManager.getInstance().setupKeys();
		HttpWebServer.getInstance().addEndpoint(new HttpEndpoint(ENDPOINT, Echo.class, new EchoImpl(),
			new HttpEndpoint.SessionValidator() {
				public void validate(SessionId sessionId) throws ESException {
					if (!GOOD_SESSION.equals(sessionId.getId())) {
						throw new SessionTimedOutException("unknown session"); //$NON-NLS-1$
					}
				}
			}));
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
		connection.setHostnameVerifier(KeyStoreManager.getInstance().getHostnameVerifier());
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
	public void objectsCanTravelAsXmi() throws ESException {
		final String previous = System.getProperty(HttpClientManager.OBJECT_ENCODING_PROPERTY);
		System.setProperty(HttpClientManager.OBJECT_ENCODING_PROPERTY, "xmi"); //$NON-NLS-1$
		try {
			final LogMessage message = VersioningFactory.eINSTANCE.createLogMessage();
			message.setMessage("as text"); //$NON-NLS-1$
			final LogMessage echoed = client.callWithResult("echo", LogMessage.class, message); //$NON-NLS-1$
			assertEquals("as text", echoed.getMessage()); //$NON-NLS-1$
		} finally {
			if (previous == null) {
				System.clearProperty(HttpClientManager.OBJECT_ENCODING_PROPERTY);
			} else {
				System.setProperty(HttpClientManager.OBJECT_ENCODING_PROPERTY, previous);
			}
		}
	}

	@Test
	public void serverAnswersInTheRequestedEncoding() throws Exception {
		final LogMessage message = VersioningFactory.eINSTANCE.createLogMessage();
		message.setMessage("readable"); //$NON-NLS-1$
		final ByteArrayOutputStream body = new ByteArrayOutputStream();
		final DataOutputStream out = new DataOutputStream(body);
		out.writeInt(1);
		WireFormat.writeValue(out, message);
		out.close();

		final HttpsURLConnection connection = open(WireFormat.PATH_PREFIX + ENDPOINT + "/echo"); //$NON-NLS-1$
		connection.setRequestMethod("POST"); //$NON-NLS-1$
		connection.setRequestProperty(WireFormat.OBJECT_ENCODING_HEADER, "xmi"); //$NON-NLS-1$
		connection.setDoOutput(true);
		final OutputStream request = connection.getOutputStream();
		request.write(body.toByteArray());
		request.close();
		try {
			assertEquals(200, connection.getResponseCode());
			final byte[] response = readAll(connection.getInputStream());
			assertEquals(WireFormat.RESULT, response[0]);
			assertEquals("XMI tag", 10, response[1]); //$NON-NLS-1$
			final String text = new String(response, StandardCharsets.UTF_8);
			assertTrue(text, text.contains("<?xml") && text.contains("readable")); //$NON-NLS-1$ //$NON-NLS-2$
		} finally {
			connection.disconnect();
		}

		final HttpsURLConnection unknown = open(WireFormat.PATH_PREFIX + ENDPOINT + "/echo"); //$NON-NLS-1$
		unknown.setRequestMethod("POST"); //$NON-NLS-1$
		unknown.setRequestProperty(WireFormat.OBJECT_ENCODING_HEADER, "json"); //$NON-NLS-1$
		unknown.setDoOutput(true);
		final OutputStream unknownRequest = unknown.getOutputStream();
		unknownRequest.write(body.toByteArray());
		unknownRequest.close();
		try {
			assertEquals(400, unknown.getResponseCode());
		} finally {
			unknown.disconnect();
		}
	}

	private static byte[] readAll(InputStream in) throws IOException {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		final byte[] buffer = new byte[4096];
		int n;
		while ((n = in.read(buffer)) >= 0) {
			bytes.write(buffer, 0, n);
		}
		in.close();
		return bytes.toByteArray();
	}

	@Test
	public void sessionTravelsInTheHeader() throws ESException {
		assertEquals("x", client.callWithResult("secured", Object.class, session(GOOD_SESSION), "x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	@Test
	public void unknownSessionIsRefusedBeforeTheCall() {
		final byte[] large = new byte[8 * 1024 * 1024];
		for (final Object value : Arrays.<Object> asList("small", large)) { //$NON-NLS-1$
			final int calls = SECURED_CALLS.get();
			try {
				client.callWithResult("secured", Object.class, session("expired"), value); //$NON-NLS-1$ //$NON-NLS-2$
				fail();
			} catch (final ESException ex) {
				assertSame(String.valueOf(ex), SessionTimedOutException.class, ex.getClass());
				assertEquals("unknown session", ex.getMessage()); //$NON-NLS-1$
			}
			assertEquals(calls, SECURED_CALLS.get());
		}
	}

	/**
	 * A server that closes the connection before the rest of a refused call has arrived resets it, and the client may
	 * then see a lost connection in place of the refusal.
	 */
	@Test
	public void aRefusedCallLeavesItsConnectionOpen() throws Exception {
		final String call = "POST " + WireFormat.PATH_PREFIX + ENDPOINT + "/secured HTTP/1.1\r\nHost: localhost\r\n" //$NON-NLS-1$ //$NON-NLS-2$
			+ "Authorization: Bearer expired\r\nContent-Length: 5\r\n\r\n"; //$NON-NLS-1$
		try (Socket socket = SocketUtil
			.disableSSLv3(KeyStoreManager.getInstance().getSSLContext().getSocketFactory())
			.createSocket("localhost", port)) { //$NON-NLS-1$
			socket.setSoTimeout(20000);
			final BufferedReader in = new BufferedReader(
				new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
			for (int i = 0; i < 3; i++) {
				socket.getOutputStream().write(call.getBytes(StandardCharsets.ISO_8859_1));
				socket.getOutputStream().flush();
				Thread.sleep(300); // the arguments arrive after the server knows that it refuses the call
				socket.getOutputStream().write(new byte[] { 0, 0, 0, 0, 0 });
				socket.getOutputStream().flush();
				assertEquals("HTTP/1.1 401 Unauthorized", in.readLine()); //$NON-NLS-1$
				for (String line = in.readLine(); !line.isEmpty(); line = in.readLine()) {
					assertFalse(line, line.toLowerCase(Locale.ROOT).startsWith("connection: close")); //$NON-NLS-1$
				}
				int chunk;
				do {
					chunk = Integer.parseInt(in.readLine().trim(), 16);
					for (int left = chunk; left > 0; left--) {
						assertTrue(in.read() != -1);
					}
					assertEquals("", in.readLine()); //$NON-NLS-1$
				} while (chunk > 0);
			}
		}
	}

	@Test
	public void missingOrMalformedSessionsAreRejected() throws Exception {
		// without a session the call reaches the method with null, which refuses it as EMFStore always did
		try {
			client.callWithResult("secured", Object.class, null, "x"); //$NON-NLS-1$ //$NON-NLS-2$
			fail();
		} catch (final ESException ex) {
			assertSame(String.valueOf(ex), InvalidInputException.class, ex.getClass());
		}

		final String method = WireFormat.PATH_PREFIX + ENDPOINT + "/secured"; //$NON-NLS-1$
		final HttpsURLConnection malformed = open(method);
		malformed.setRequestMethod("POST"); //$NON-NLS-1$
		malformed.setRequestProperty("Authorization", "Bearer bad token!"); //$NON-NLS-1$ //$NON-NLS-2$
		malformed.setDoOutput(true);
		final OutputStream malformedOut = malformed.getOutputStream();
		malformedOut.write(new byte[] { 0, 0, 0, 1, 0 });
		malformedOut.close();
		try {
			assertEquals(400, malformed.getResponseCode());
		} finally {
			malformed.disconnect();
		}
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

	private static String words(int count) {
		final String[] vocabulary = { "model", "element", "version", "change", "operation", "project", "branch", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
			"commit", "update", "folder", "reference", "attribute" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
		final java.util.Random random = new java.util.Random(42);
		final StringBuilder text = new StringBuilder();
		for (int i = 0; i < count; i++) {
			text.append(vocabulary[random.nextInt(vocabulary.length)]).append(random.nextInt(1000)).append(' ');
		}
		return text.toString();
	}

	@Test
	public void clientCompressionLevelsWork() throws ESException {
		final String previous = System.getProperty(HttpClientManager.COMPRESSION_PROPERTY);
		final String text = words(50000);
		try {
			for (final String level : Arrays.asList("0", "1", "9")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				System.setProperty(HttpClientManager.COMPRESSION_PROPERTY, level);
				assertEquals(level, text, client.callWithResult("echo", Object.class, text)); //$NON-NLS-1$
			}
			System.setProperty(HttpClientManager.COMPRESSION_PROPERTY, "10"); //$NON-NLS-1$
			try {
				client.callWithResult("echo", Object.class, "x"); //$NON-NLS-1$ //$NON-NLS-2$
				fail("an invalid level was accepted"); //$NON-NLS-1$
			} catch (final ConnectionException expected) {
				// a configuration mistake is reported, not ignored
			}
		} finally {
			if (previous == null) {
				System.clearProperty(HttpClientManager.COMPRESSION_PROPERTY);
			} else {
				System.setProperty(HttpClientManager.COMPRESSION_PROPERTY, previous);
			}
		}
	}

	/** Size of the server's answer to an echo, as sent, or -1 if it was not compressed. */
	private static int answerSize(byte[] body, String level, boolean acceptGzip) throws Exception {
		final HttpsURLConnection connection = open(WireFormat.PATH_PREFIX + ENDPOINT + "/echo"); //$NON-NLS-1$
		connection.setRequestMethod("POST"); //$NON-NLS-1$
		if (acceptGzip) {
			connection.setRequestProperty("Accept-Encoding", "gzip"); //$NON-NLS-1$ //$NON-NLS-2$
		}
		if (level != null) {
			connection.setRequestProperty(WireFormat.COMPRESSION_HEADER, level);
		}
		connection.setDoOutput(true);
		final OutputStream out = connection.getOutputStream();
		out.write(body);
		out.close();
		try {
			assertEquals(200, connection.getResponseCode());
			final int size = readAll(connection.getInputStream()).length;
			return "gzip".equals(connection.getContentEncoding()) ? size : -1; //$NON-NLS-1$
		} finally {
			connection.disconnect();
		}
	}

	@Test
	public void serverCompressesAtTheRequestedLevel() throws Exception {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		final DataOutputStream out = new DataOutputStream(bytes);
		out.writeInt(1);
		WireFormat.writeValue(out, words(50000));
		out.close();
		final byte[] body = bytes.toByteArray();

		final int fast = answerSize(body, "1", true); //$NON-NLS-1$
		final int best = answerSize(body, "9", true); //$NON-NLS-1$
		final int byDefault = answerSize(body, null, true);
		assertTrue("level 9 (" + best + ") smaller than level 1 (" + fast + ")", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			best > 0 && best < fast);
		assertTrue("default between: " + byDefault, byDefault >= best && byDefault < fast); //$NON-NLS-1$
		assertEquals("an invalid level gets the server's default", byDefault, answerSize(body, "11", true)); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("no compression without Accept-Encoding", -1, answerSize(body, "9", false)); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * Somebody who isn't logged in can't make the server read much, not even with a small body that expands.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void bodiesWithoutASessionAreLimited() throws Exception {
		final ByteArrayOutputStream body = new ByteArrayOutputStream();
		final DataOutputStream out = new DataOutputStream(new java.util.zip.GZIPOutputStream(body));
		out.writeInt(3);
		WireFormat.writeValue(out, new byte[1024 * 1024], WireFormat.ObjectEncoding.BINARY);
		out.close();
		assertTrue(body.size() < 10000);
		final HttpsURLConnection connection = open(WireFormat.PATH_PREFIX + "EmfStore/logIn"); //$NON-NLS-1$
		connection.setRequestMethod("POST"); //$NON-NLS-1$
		connection.setRequestProperty("Content-Encoding", "gzip"); //$NON-NLS-1$ //$NON-NLS-2$
		connection.setDoOutput(true);
		connection.getOutputStream().write(body.toByteArray());
		assertEquals(400, connection.getResponseCode());
		final String answer = new String(connection.getErrorStream().readAllBytes(),
			java.nio.charset.StandardCharsets.UTF_8);
		assertTrue(answer, answer.contains("larger than")); //$NON-NLS-1$
		connection.disconnect();
	}
}
