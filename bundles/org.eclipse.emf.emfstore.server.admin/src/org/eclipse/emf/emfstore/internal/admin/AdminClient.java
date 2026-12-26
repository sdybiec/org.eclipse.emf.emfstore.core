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
package org.eclipse.emf.emfstore.internal.admin;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * Calls the administration interface of a server. It accepts exactly one certificate, the server's, because that is
 * usually signed by nobody.
 */
public final class AdminClient {

	/** The file in the server's folder that lets the owner of the folder administrate the running server. */
	public static final String ACCESS_FILE = "admin.json"; //$NON-NLS-1$

	private static final int CONNECT_SECONDS = 10;
	private static final int OK = 200;
	private static final int MULTIPLE_CHOICES = 300;

	private final String url;
	private final String authorization;
	private final HttpClient http;

	private AdminClient(String url, String fingerprint, String authorization) throws IOException {
		this.url = url.endsWith("/") ? url.substring(0, url.length() - 1) : url; //$NON-NLS-1$
		this.authorization = authorization;
		if (!this.url.startsWith("https://")) { //$NON-NLS-1$
			throw new IOException("The address has to start with https://"); //$NON-NLS-1$
		}
		try {
			final SSLContext context = SSLContext.getInstance("TLS"); //$NON-NLS-1$
			context.init(null, new TrustManager[] { new PinnedCertificate(fingerprint) }, new SecureRandom());
			http = HttpClient.newBuilder().sslContext(context).version(HttpClient.Version.HTTP_1_1)
				.proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(CONNECT_SECONDS)).build();
		} catch (final GeneralSecurityException ex) {
			throw new IOException(ex);
		}
	}

	/**
	 * Connects to the server that runs with a folder on this machine.
	 *
	 * @param home the server's folder
	 * @return the client
	 * @throws IOException if no server with an administration interface runs there
	 */
	public static AdminClient local(Path home) throws IOException {
		final Path file = home.resolve(ACCESS_FILE);
		if (!Files.exists(file)) {
			throw new IOException("No running server found: " + file + " does not exist. Start the server, set" //$NON-NLS-1$ //$NON-NLS-2$
				+ " emfstore.admin.port in its es.properties, or name its folder with --home."); //$NON-NLS-1$
		}
		final Map<String, Object> access;
		try {
			access = Json.parseObject(Files.readString(file));
		} catch (final IllegalArgumentException ex) {
			throw new IOException(file + " is damaged. Restart the server.", ex); //$NON-NLS-1$
		}
		return new AdminClient(String.valueOf(access.get("url")), String.valueOf(access.get("certificate")), //$NON-NLS-1$ //$NON-NLS-2$
			"Bearer " + access.get("token")); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * Connects with a user's name and password.
	 *
	 * @param url the address of the administration interface
	 * @param fingerprint the SHA-256 fingerprint of the server's certificate
	 * @param user the user's name
	 * @param password the user's password
	 * @return the client
	 * @throws IOException if the address or the fingerprint is not valid
	 */
	public static AdminClient remote(String url, String fingerprint, String user, char[] password)
		throws IOException {
		final byte[] credentials = (user + ':' + new String(password)).getBytes(StandardCharsets.UTF_8);
		return new AdminClient(url, fingerprint, "Basic " + Base64.getEncoder().encodeToString(credentials)); //$NON-NLS-1$
	}

	/**
	 * Connects with the session of a client that is logged in.
	 *
	 * @param url the address of the administration interface
	 * @param fingerprints the SHA-256 fingerprints of the certificates that the server may have, separated by commas
	 * @param sessionId the id of the session
	 * @return the client
	 * @throws IOException if the address or the fingerprint is not valid
	 */
	public static AdminClient session(String url, String fingerprints, String sessionId) throws IOException {
		return new AdminClient(url, fingerprints, "Session " + sessionId); //$NON-NLS-1$
	}

	/**
	 * Reads something.
	 *
	 * @param path the path
	 * @return the answer
	 * @throws IOException if the server can't be reached or refuses the call
	 */
	public Object get(String path) throws IOException {
		return send(HttpRequest.newBuilder(URI.create(url + path)).GET());
	}

	/**
	 * Changes something.
	 *
	 * @param path the path
	 * @param body the arguments
	 * @return the answer
	 * @throws IOException if the server can't be reached or refuses the call
	 */
	public Object post(String path, Map<String, Object> body) throws IOException {
		return send(HttpRequest.newBuilder(URI.create(url + path)).header("Content-Type", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
			.POST(HttpRequest.BodyPublishers.ofString(Json.write(body))));
	}

	private Object send(HttpRequest.Builder request) throws IOException {
		final HttpResponse<String> response;
		try {
			response = http.send(request.header("Authorization", authorization).build(), //$NON-NLS-1$
				HttpResponse.BodyHandlers.ofString());
		} catch (final InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted", ex); //$NON-NLS-1$
		} catch (final IOException ex) {
			throw new IOException("Can't reach the server at " + url + ": " + reason(ex), ex); //$NON-NLS-1$ //$NON-NLS-2$
		}
		final Object answer;
		try {
			answer = Json.parse(response.body());
		} catch (final IllegalArgumentException ex) {
			throw new IOException("Unexpected answer from " + url + ", status " + response.statusCode(), ex); //$NON-NLS-1$ //$NON-NLS-2$
		}
		if (response.statusCode() < OK || response.statusCode() >= MULTIPLE_CHOICES) {
			final Object error = answer instanceof Map ? ((Map<?, ?>) answer).get("error") : null; //$NON-NLS-1$
			throw new Refused(response.statusCode(),
				error == null ? "status " + response.statusCode() : error.toString()); //$NON-NLS-1$
		}
		return answer;
	}

	private static String reason(Throwable ex) {
		Throwable cause = ex;
		while (cause.getCause() != null && cause.getCause() != cause) {
			cause = cause.getCause();
		}
		return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
	}

	/** The server's refusal. */
	public static final class Refused extends IOException {

		private static final long serialVersionUID = 1L;
		private final int status;

		Refused(int status, String message) {
			super(message);
			this.status = status;
		}

		/**
		 * Returns the HTTP status.
		 *
		 * @return the status
		 */
		public int getStatus() {
			return status;
		}
	}

	/** Accepts certain certificates, whatever host name it contains. */
	private static final class PinnedCertificate extends X509ExtendedTrustManager {

		private final List<String> expected;

		PinnedCertificate(String fingerprint) throws IOException {
			expected = List.of(normalize(fingerprint).split(",")); //$NON-NLS-1$
			if (!expected.stream().allMatch(text -> text.matches("[0-9a-f]{64}"))) { //$NON-NLS-1$
				throw new IOException("The certificate's fingerprint has to be SHA-256: 64 hexadecimal digits."); //$NON-NLS-1$
			}
		}

		private static String normalize(String fingerprint) {
			return fingerprint.replace(":", "").trim().toLowerCase(java.util.Locale.ROOT); //$NON-NLS-1$ //$NON-NLS-2$
		}

		private void check(X509Certificate[] chain) throws CertificateException {
			final String actual = HexFormat.of().formatHex(BackupArchive.sha256().digest(chain[0].getEncoded()));
			if (!expected.contains(actual)) {
				throw new CertificateException("the server has another certificate, " + actual); //$NON-NLS-1$
			}
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
			check(chain);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket)
			throws CertificateException {
			check(chain);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine)
			throws CertificateException {
			check(chain);
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
			throw new CertificateException();
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String type, Socket socket)
			throws CertificateException {
			throw new CertificateException();
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String type, SSLEngine engine)
			throws CertificateException {
			throw new CertificateException();
		}

		@Override
		public X509Certificate[] getAcceptedIssuers() {
			return new X509Certificate[0];
		}
	}
}
