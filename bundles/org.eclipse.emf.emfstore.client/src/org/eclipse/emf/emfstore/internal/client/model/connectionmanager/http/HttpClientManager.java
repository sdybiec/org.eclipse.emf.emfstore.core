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
package org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.ProtocolException;
import java.net.URL;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;

import org.eclipse.emf.emfstore.client.exceptions.ESCertificateException;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ProjectEventStream;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.common.SocketUtil;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat;
import org.eclipse.emf.emfstore.internal.server.exceptions.ConnectionException;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SerializationException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SessionTimedOutException;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileChunk;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;

/**
 * Sends server calls over the HTTP transport. Everything except the call itself, such as uploading and
 * downloading change packages in fragments, is inherited.
 */
public class HttpClientManager {

	private static final String GZIP = "gzip"; //$NON-NLS-1$
	/* Buffers are created for every call, so they stay small; most calls send and receive a few kilobytes. */
	private static final int CHUNK_SIZE = 16 * 1024;
	private static final int MAX_ERROR_DETAIL = 2048;

	/**
	 * System property choosing how model objects are encoded: {@code binary} (the default) or {@code xmi}, which is
	 * larger to hold in memory but readable when troubleshooting. The server answers in the same encoding.
	 */
	public static final String OBJECT_ENCODING_PROPERTY = "emfstore.connection.http.encoding"; //$NON-NLS-1$

	private final String serverInterface;
	private URL baseUrl;
	private SSLSocketFactory socketFactory;
	private int trustedChanges;

	/**
	 * Creates a client manager.
	 *
	 * @param serverInterface the name of the server interface in request paths
	 */
	public HttpClientManager(String serverInterface) {
		this.serverInterface = serverInterface;
	}

	/**
	 * Prepares calls to a server.
	 *
	 * @param serverInfo the server
	 * @throws ConnectionException if the address or the certificate is unusable
	 */
	public void initConnection(ServerInfo serverInfo) throws ConnectionException {
		final String host = serverInfo.getUrl();
		if (host == null || host.isEmpty() || host.contains(":") || host.contains("/")) { //$NON-NLS-1$ //$NON-NLS-2$
			throw new ConnectionException(Messages.HttpClientManager_MalformedUrl);
		}
		try {
			baseUrl = new URL("https", host, serverInfo.getPort(), //$NON-NLS-1$
				WireFormat.PATH_PREFIX + serverInterface + '/');
			trustCertificates();
		} catch (final MalformedURLException ex) {
			throw new ConnectionException(Messages.HttpClientManager_MalformedUrl, ex);
		} catch (final ESCertificateException ex) {
			throw new ConnectionException(Messages.HttpClientManager_CertificateFailed, ex);
		}
	}

	private synchronized void trustCertificates() throws ESCertificateException {
		// first the number: a change in between leads to another round, not to a missing certificate
		trustedChanges = KeyStoreManager.getInstance().getChanges();
		socketFactory = SocketUtil.disableSSLv3(KeyStoreManager.getInstance().getSSLContext().getSocketFactory());
	}

	/* The answer to a login tells which certificate the server uses next. A failure must not fail the login. */
	private static void trustNextCertificate(HttpURLConnection connection) {
		final String announced = connection.getHeaderField(WireFormat.NEXT_CERTIFICATE_HEADER);
		if (announced == null || !(connection instanceof HttpsURLConnection)) {
			return;
		}
		try {
			final X509Certificate next = (X509Certificate) CertificateFactory.getInstance("X.509") //$NON-NLS-1$
				.generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(announced)));
			KeyStoreManager.getInstance()
				.trustSuccessor(((HttpsURLConnection) connection).getServerCertificates()[0], next);
		} catch (final CertificateException | IOException | IllegalArgumentException | IllegalStateException
			| ESCertificateException ex) {
			WorkspaceUtil.logException("Could not trust the server's next certificate", ex); //$NON-NLS-1$
		}
	}

	/**
	 * Executes a server call with return value.
	 *
	 * @param <T> return type
	 * @param methodName method name
	 * @param returnType return type
	 * @param parameters parameters
	 * @return returned object from server
	 * @throws ESException in case of failure
	 */
	public <T> T callWithResult(String methodName, Class<T> returnType, Object... parameters) throws ESException {
		return executeCall(methodName, returnType, parameters);
	}

	/**
	 * Executes a server call with list return value.
	 *
	 * @param <T> return type
	 * @param methodName method name
	 * @param returnType list return type
	 * @param parameters parameters
	 * @return list return type
	 * @throws ESException in case of failure
	 */
	@SuppressWarnings("unchecked")
	public <T> List<T> callWithListResult(String methodName, Class<T> returnType, Object... parameters)
		throws ESException {
		final List<T> result = new ArrayList<T>();
		final Object callResult = executeCall(methodName, Object.class, parameters);
		if (callResult instanceof Object[]) {
			for (final Object obj : (Object[]) callResult) {
				result.add((T) obj);
			}
		} else if (callResult instanceof List<?>) {
			for (final Object obj : (List<?>) callResult) {
				result.add((T) obj);
			}
		}
		return result;
	}

	/**
	 * Executes a server call without return value.
	 *
	 * @param methodName method name
	 * @param parameters parameters
	 * @throws ESException in case of failure
	 */
	public void call(String methodName, Object... parameters) throws ESException {
		executeCall(methodName, null, parameters);
	}

	@SuppressWarnings("unchecked")
	private <T> T executeCall(String methodName, Class<T> returnType, Object[] params) throws ESException {
		return (T) invoke(methodName, params);
	}
	/**
	 * Sends one call and reads its result.
	 *
	 * @param methodName the method name
	 * @param params the parameters, the session first if the method takes one
	 * @return the result
	 * @throws ESException if the call fails or the server refuses it
	 */
	protected Object invoke(String methodName, Object[] params) throws ESException {
		if (baseUrl == null) {
			throw new ConnectionException(ConnectionManager.REMOTE);
		}
		final HttpURLConnection connection;
		try {
			connection = (HttpURLConnection) new URL(baseUrl, methodName).openConnection();
		} catch (final IOException ex) {
			throw new ConnectionException(ConnectionManager.REMOTE + ex.getMessage(), ex);
		}
		if (connection instanceof HttpsURLConnection) {
			trustNewCertificates();
			((HttpsURLConnection) connection).setSSLSocketFactory(socketFactory);
			((HttpsURLConnection) connection).setHostnameVerifier(KeyStoreManager.getInstance().getHostnameVerifier());
		}
		// the session travels in a header, so the server can check it before reading the arguments
		String session = null;
		Object[] arguments = params;
		if (params.length > 0 && params[0] instanceof SessionId) {
			session = ((SessionId) params[0]).getId();
			arguments = Arrays.copyOfRange(params, 1, params.length);
		}
		final boolean[] answered = new boolean[1];
		try {
			try {
				sendRequest(connection, session, arguments);
			} catch (final ConnectionException ex) {
				// the server may have refused the session before reading the body
				final ESException refusal = readRefusal(connection);
				if (refusal != null) {
					throw refusal;
				}
				throw ex.getCause() instanceof ProtocolException ? refusedUpload(connection, ex) : ex;
			}
			return readResponse(connection, answered);
		} finally {
			// After a complete answer, closing its stream has returned the connection to the JDK's
			// keep-alive pool, so the next call skips a new TCP and TLS handshake. disconnect() would
			// close that pooled connection. Anything else may leave the connection in an unknown
			// state, so it is closed.
			if (!answered[0]) {
				connection.disconnect();
			}
		}
	}

	/**
	 * System property with the gzip level, 0 to 9, for this client's requests and the server's answers to it. 0
	 * turns compression off, for example on a fast local network. 9 makes the data about 10% smaller than the
	 * default 6, for a client on a slow link. Read on every call.
	 */
	public static final String COMPRESSION_PROPERTY = "emfstore.connection.http.compression"; //$NON-NLS-1$

	private static int compressionLevel() throws ESException {
		final String value = System.getProperty(COMPRESSION_PROPERTY);
		if (value == null) {
			return WireFormat.DEFAULT_COMPRESSION;
		}
		final Integer level = WireFormat.parseCompression(value, 0);
		if (level == null) {
			throw new ConnectionException("Unknown value of " + COMPRESSION_PROPERTY + ": " + value); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return level.intValue();
	}

	private static WireFormat.ObjectEncoding objectEncoding() throws ESException {
		final String name = System.getProperty(OBJECT_ENCODING_PROPERTY);
		final WireFormat.ObjectEncoding encoding = WireFormat.ObjectEncoding.parse(name);
		if (encoding == null) {
			throw new ConnectionException("Unknown value of " + OBJECT_ENCODING_PROPERTY + ": " + name); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return encoding;
	}

	/*
	 * A call that carries a large value asks the server to confirm before the body is sent, so an expired session is
	 * refused without uploading it. Small calls skip the extra round trip.
	 */
	private static boolean isLarge(Object[] params) {
		for (final Object param : params) {
			if (param instanceof AbstractChangePackage || param instanceof Project || param instanceof FileChunk
				|| param instanceof byte[]) {
				return true;
			}
		}
		return false;
	}

	private void sendRequest(HttpURLConnection connection, String session, Object[] params) throws ESException {
		final WireFormat.ObjectEncoding encoding = objectEncoding();
		final int level = compressionLevel();
		try {
			connection.setRequestMethod("POST"); //$NON-NLS-1$
			connection.setDoOutput(true);
			connection.setConnectTimeout(Configuration.getConnectionTimeouts().getConnectionTimeout());
			connection.setReadTimeout(Configuration.getConnectionTimeouts().getReplyTimeout());
			connection.setRequestProperty("Content-Type", WireFormat.CONTENT_TYPE); //$NON-NLS-1$
			if (level > 0) {
				connection.setRequestProperty("Content-Encoding", GZIP); //$NON-NLS-1$
				connection.setRequestProperty("Accept-Encoding", GZIP); //$NON-NLS-1$
				connection.setRequestProperty(WireFormat.COMPRESSION_HEADER, String.valueOf(level));
			}
			connection.setRequestProperty(WireFormat.OBJECT_ENCODING_HEADER, encoding.name().toLowerCase(java.util.Locale.ROOT));
			if (session != null) {
				connection.setRequestProperty("Authorization", "Bearer " + session); //$NON-NLS-1$ //$NON-NLS-2$
				if (isLarge(params)) {
					connection.setRequestProperty("Expect", "100-continue"); //$NON-NLS-1$ //$NON-NLS-2$
				}
			}
			connection.setChunkedStreamingMode(CHUNK_SIZE);
		} catch (final IOException ex) {
			throw new ConnectionException(ConnectionManager.REMOTE + ex.getMessage(), ex);
		}
		DataOutputStream out = null;
		try {
			final OutputStream stream = new BufferedOutputStream(connection.getOutputStream(), CHUNK_SIZE);
			out = new DataOutputStream(level > 0 ? WireFormat.gzip(stream, level, false) : stream);
		} catch (final SSLException ex) {
			throw new ConnectionException(ConnectionManager.REMOTE
				+ "This client does not trust the server's certificate, or the server has no certificate." //$NON-NLS-1$
				+ " Import the server's file emfstoreServer.crt. (" + ex.getMessage() + ')', ex); //$NON-NLS-1$
		} catch (final IOException ex) {
			throw new ConnectionException(ConnectionManager.REMOTE + ex.getMessage(), ex);
		}
		try {
			out.writeInt(params.length);
			for (final Object param : params) {
				try {
					WireFormat.writeValue(out, param, encoding);
				} catch (final IOException ex) {
					if (ex instanceof java.net.SocketException || ex instanceof java.net.SocketTimeoutException) {
						throw ex;
					}
					throw new SerializationException(ex);
				}
			}
			out.close();
		} catch (final IOException ex) {
			throw new ConnectionException(ConnectionManager.REMOTE + ex.getMessage(), ex);
		}
	}

	/* Java only says that the "server rejected operation" if something else than "go on" answers a large call */
	private static ConnectionException refusedUpload(HttpURLConnection connection, ConnectionException failure) {
		try {
			return new ConnectionException(describe(connection), failure);
		} catch (final IOException ex) {
			return failure;
		}
	}

	private static String describe(HttpURLConnection connection) throws IOException {
		return ConnectionManager.REMOTE + "HTTP " + connection.getResponseCode() + ' ' //$NON-NLS-1$
			+ connection.getResponseMessage() + errorDetail(connection);
	}

	private static String errorDetail(HttpURLConnection connection) {
		final InputStream error = connection.getErrorStream();
		if (error == null) {
			return ""; //$NON-NLS-1$
		}
		try {
			final byte[] bytes = error.readNBytes(MAX_ERROR_DETAIL);
			final String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
				.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			return text.isEmpty() ? "" : ": " + text; //$NON-NLS-1$ //$NON-NLS-2$
		} catch (final IOException ex) {
			return ""; //$NON-NLS-1$
		} finally {
			try {
				error.close();
			} catch (final IOException ex) {
				// ignore
			}
		}
	}

	private static final java.util.regex.Pattern INVALID_TOKEN = java.util.regex.Pattern
		.compile("error=\"invalid_token\"(?:,\\s*error_description=\"([^\"]*)\")?"); //$NON-NLS-1$

	/**
	 * Reads the server's refusal of a session, if that is what it answered. The reason comes from the
	 * {@code WWW-Authenticate} challenge, because the body of a 401 can be dropped.
	 */
	private static ESException readRefusal(HttpURLConnection connection) {
		try {
			if (connection.getResponseCode() != HttpURLConnection.HTTP_UNAUTHORIZED) {
				return null;
			}
			final String challenge = connection.getHeaderField("WWW-Authenticate"); //$NON-NLS-1$
			if (challenge != null) {
				final java.util.regex.Matcher matcher = INVALID_TOKEN.matcher(challenge);
				if (matcher.find()) {
					return new SessionTimedOutException(matcher.group(1) == null ? "" : matcher.group(1)); //$NON-NLS-1$
				}
				return new AccessControlException("The server requires a session"); //$NON-NLS-1$
			}
			InputStream body = connection.getErrorStream();
			if (body == null) {
				return null;
			}
			if (GZIP.equals(connection.getContentEncoding())) {
				body = new GZIPInputStream(body);
			}
			final DataInputStream in = new DataInputStream(new BufferedInputStream(body));
			try {
				if (in.readByte() != WireFormat.ERROR) {
					return null;
				}
				return WireFormat.readError(in);
			} finally {
				in.close();
			}
		} catch (final IOException ex) {
			return null;
		}
	}

	/**
	 * Reads the answer to a call.
	 *
	 * @param answered set to {@code true} once the whole answer was read to the end of the body, whether a result or
	 *            an error the server reported, so the connection can be kept for the next call
	 */
	private static Object readResponse(HttpURLConnection connection, boolean[] answered) throws ESException {
		try {
			final int status = connection.getResponseCode();
			trustNextCertificate(connection);
			ServerTimeZones.put(connection.getURL().getHost(), connection.getURL().getPort(),
				connection.getHeaderField(WireFormat.CHECKSUM_TIME_ZONE_HEADER));
			if (status == HttpURLConnection.HTTP_UNAUTHORIZED) {
				final ESException refusal = readRefusal(connection);
				if (refusal != null) {
					throw refusal;
				}
			}
			if (status != HttpURLConnection.HTTP_OK) {
				throw new ConnectionException(describe(connection));
			}
			final InputStream raw = new BufferedInputStream(connection.getInputStream(), CHUNK_SIZE);
			InputStream body = raw;
			if (GZIP.equals(connection.getContentEncoding())) {
				body = new GZIPInputStream(body);
			}
			final DataInputStream in = new DataInputStream(body);
			try {
				final byte kind = in.readByte();
				if (kind == WireFormat.RESULT) {
					final Object result = WireFormat.readValue(in, receivingFiles());
					answered[0] = WireFormat.drainBody(raw) == 0;
					return result;
				}
				final ESException error = WireFormat.readError(in);
				answered[0] = WireFormat.drainBody(raw) == 0;
				throw error;
			} finally {
				in.close();
			}
		} catch (final IOException ex) {
			throw new ConnectionException(ConnectionManager.REMOTE + ex.getMessage(), ex);
		}
	}

	/**
	 * System property: the number of operations from which a client that keeps its change packages in files receives
	 * a change package straight into a file. Default {@value #FILE_THRESHOLD_DEFAULT}.
	 */
	public static final String FILE_THRESHOLD_PROPERTY = "emfstore.connection.http.fileThreshold"; //$NON-NLS-1$

	/** Default of {@link #FILE_THRESHOLD_PROPERTY}. */
	public static final int FILE_THRESHOLD_DEFAULT = 10000;

	/*
	 * A client that keeps change packages in files receives large ones into files; small ones stay in memory, where
	 * conflict detection reads them faster.
	 */
	private static WireFormat.ChangePackageFiles receivingFiles() {
		if (Configuration.getClientBehavior().useInMemoryChangePackage()) {
			return null;
		}
		final int threshold = Math.max(0, Integer.getInteger(FILE_THRESHOLD_PROPERTY, FILE_THRESHOLD_DEFAULT));
		return new WireFormat.ChangePackageFiles() {
			public int getThreshold() {
				return threshold;
			}

			public FileBasedChangePackage create() throws IOException {
				return WireFormat.newTemporaryChangePackage(true);
			}
		};
	}

	private void trustNewCertificates() throws ConnectionException {
		if (trustedChanges != KeyStoreManager.getInstance().getChanges()) {
			try {
				trustCertificates();
			} catch (final ESCertificateException ex) {
				throw new ConnectionException(Messages.HttpClientManager_CertificateFailed, ex);
			}
		}
	}

	/**
	 * Lets the server send the events of a project.
	 *
	 * @param sessionId the session
	 * @param projectId the project
	 * @return the open stream
	 * @throws ESException if there is no connection to a server
	 * @throws IOException if the server refuses or can't be reached
	 */
	public ProjectEventStream openEvents(SessionId sessionId, ProjectId projectId) throws ESException, IOException {
		if (baseUrl == null) {
			throw new ConnectionException(ConnectionManager.REMOTE);
		}
		trustNewCertificates();
		return new HttpProjectEventStream(baseUrl, socketFactory, KeyStoreManager.getInstance().getHostnameVerifier(),
			sessionId.getId(), projectId.getId());
	}
}
