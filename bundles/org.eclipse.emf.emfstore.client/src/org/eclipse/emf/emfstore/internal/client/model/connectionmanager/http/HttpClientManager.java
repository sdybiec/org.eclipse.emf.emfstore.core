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
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

import org.eclipse.emf.emfstore.client.exceptions.ESCertificateException;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.common.SocketUtil;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat;
import org.eclipse.emf.emfstore.internal.server.exceptions.ConnectionException;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SerializationException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SessionTimedOutException;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileChunk;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackageEnvelope;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.eclipse.emf.emfstore.internal.common.ESCollections;
import org.eclipse.emf.emfstore.internal.common.model.util.FileUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackageProxy;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.util.ChangePackageUtil;
import com.google.common.base.Optional;

/**
 * Sends server calls over the HTTP transport. Everything except the call itself, such as uploading and
 * downloading change packages in fragments, is inherited.
 */
public class HttpClientManager {

	private static final String GZIP = "gzip"; //$NON-NLS-1$
	private static final int CHUNK_SIZE = 64 * 1024;
	private static final int MAX_ERROR_DETAIL = 2048;

	/**
	 * System property choosing how model objects are encoded: {@code binary} (the default) or {@code xmi}, which is
	 * larger to hold in memory but readable when troubleshooting. The server answers in the same encoding.
	 */
	public static final String OBJECT_ENCODING_PROPERTY = "emfstore.connection.http.encoding"; //$NON-NLS-1$

	private final String serverInterface;
	private URL baseUrl;
	private SSLSocketFactory socketFactory;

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
			socketFactory = SocketUtil.disableSSLv3(KeyStoreManager.getInstance().getSSLContext().getSocketFactory());
		} catch (final MalformedURLException ex) {
			throw new ConnectionException(Messages.HttpClientManager_MalformedUrl, ex);
		} catch (final ESCertificateException ex) {
			throw new ConnectionException(Messages.HttpClientManager_CertificateFailed, ex);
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
		final Object[] adjustedParams = adjustParameters(params);
		final Object result = invoke(methodName, adjustedParams);
		return (T) adjustResult(
			ESCollections.find(params, SessionId.class),
			ESCollections.find(params, ProjectId.class),
			result);
	}

	private Object[] adjustParameters(final Object[] params) throws ESException {
		if (!Configuration.getClientBehavior().getChangePackageFragmentSize().isPresent()) {
			return params;
		}

		final Optional<SessionId> maybeSessionId = ESCollections.find(params, SessionId.class);
		final Optional<ProjectId> maybeProjectId = ESCollections.find(params, ProjectId.class);

		if (!maybeSessionId.isPresent() || !maybeProjectId.isPresent()) {
			// do not attempt to split
			return params;
		}

		for (int i = 0; i < params.length; i++) {
			final Object param = params[i];
			if (FileBasedChangePackage.class.isInstance(param) && !ChangePackageProxy.class.isInstance(param)) {
				params[i] = uploadInFragments(
					maybeSessionId.get(),
					maybeProjectId.get(),
					FileBasedChangePackage.class.cast(param));
			}
		}

		return params;
	}

	@SuppressWarnings({ "rawtypes", "unchecked" })
	private <T> T adjustResult(
		final Optional<SessionId> maybeSessionId,
		final Optional<ProjectId> maybeProjectId,
		final T result) throws ESException {
		if (result instanceof Object[]) {
			final Object[] objects = (Object[]) result;
			for (int i = 0; i < objects.length; i++) {
				final Object item = objects[i];
				objects[i] = adjustResult(maybeSessionId, maybeProjectId, item);
			}
			return (T) objects;
		} else if (result instanceof List) {
			final List l = (List) result;
			for (int i = 0; i < l.size(); i++) {
				l.set(i, adjustResult(maybeSessionId, maybeProjectId, l.get(i)));
			}
		} else if (result instanceof ChangePackageProxy) {
			return (T) downloadAndResolveChangePackage((ChangePackageProxy) result, maybeSessionId, maybeProjectId);
		}

		return result;
	}

	private AbstractChangePackage downloadAndResolveChangePackage(final ChangePackageProxy proxy,
		final Optional<SessionId> maybeSession, Optional<ProjectId> maybeProjectId) throws ESException {

		if (!maybeSession.isPresent()) {
			throw new ESException(Messages.HttpClientManager_NoValidSessionId);
		}

		if (!maybeProjectId.isPresent()) {
			throw new ESException(Messages.HttpClientManager_NoValidProjectId);
		}

		int fragmentIndex = 0;
		final FileBasedChangePackage changePackage = VersioningFactory.eINSTANCE
			.createFileBasedChangePackage();
		changePackage.initialize(FileUtil.createLocationForTemporaryChangePackage());
		final File file = new File(changePackage.getTempFilePath());
		FileWriter writer = null;
		try {
			writer = new FileWriter(file);

			ChangePackageEnvelope envelope;
			do {
				envelope = executeCall("downloadChangePackageFragment", ChangePackageEnvelope.class, new Object[] { //$NON-NLS-1$
					maybeSession.get(),
					maybeProjectId.get(),
					proxy.getId(),
					fragmentIndex
				});
				for (final String s : envelope.getFragment()) {
					writer.write(s + System.getProperty("line.separator")); //$NON-NLS-1$
				}
				fragmentIndex += 1;
			} while (!envelope.isLast());
		} catch (final IOException ex) {
			throw new ESException(Messages.HttpClientManager_DownloadOfFragmentFailed, ex);
		} finally {
			if (writer != null) {
				try {
					writer.close();
				} catch (final IOException ex) {
					throw new ESException(Messages.HttpClientManager_DownloadOfFragmentFailed, ex);
				}
			}
		}

		try {
			changePackage.setLogMessage(
				ModelUtil.clone(proxy.getLogMessage()));
			changePackage.save();
		} catch (final IOException ex) {
			throw new ESException(Messages.HttpClientManager_SaveChangePackageFailed, ex);
		}
		return changePackage;
	}

	private ChangePackageProxy uploadInFragments(SessionId sessionId,
		ProjectId projectId, FileBasedChangePackage changePackage)
		throws ESException {

		// get() is guarded
		final Iterator<ChangePackageEnvelope> envelopes = ChangePackageUtil.splitChangePackage(
			changePackage,
			Configuration.getClientBehavior().getChangePackageFragmentSize().get());

		String proxyId = null;
		while (envelopes.hasNext()) {
			proxyId = uploadChangePackageFragment(
				sessionId,
				projectId,
				envelopes.next());
		}

		final ChangePackageProxy proxy = VersioningFactory.eINSTANCE.createChangePackageProxy();
		proxy.setLogMessage(ModelUtil.clone(changePackage.getLogMessage()));
		proxy.setId(proxyId);
		return proxy;
	}

	private String uploadChangePackageFragment(final SessionId sessionId,
		final ProjectId projectId, final ChangePackageEnvelope envelope) throws ESException {
		return (String) invoke("uploadChangePackageFragment", //$NON-NLS-1$
			new Object[] {
				sessionId,
				projectId,
				envelope
			});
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
			((HttpsURLConnection) connection).setSSLSocketFactory(socketFactory);
		}
		// the session travels in a header, so the server can check it before reading the arguments
		String session = null;
		Object[] arguments = params;
		if (params.length > 0 && params[0] instanceof SessionId) {
			session = ((SessionId) params[0]).getId();
			arguments = Arrays.copyOfRange(params, 1, params.length);
		}
		try {
			try {
				sendRequest(connection, session, arguments);
			} catch (final ConnectionException ex) {
				// the server may have refused the session before reading the body
				final ESException refusal = readRefusal(connection);
				if (refusal != null) {
					throw refusal;
				}
				throw ex;
			}
			return readResponse(connection);
		} finally {
			connection.disconnect();
		}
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
				|| param instanceof ChangePackageEnvelope || param instanceof byte[]) {
				return true;
			}
		}
		return false;
	}

	private void sendRequest(HttpURLConnection connection, String session, Object[] params) throws ESException {
		final WireFormat.ObjectEncoding encoding = objectEncoding();
		try {
			connection.setRequestMethod("POST"); //$NON-NLS-1$
			connection.setDoOutput(true);
			connection.setConnectTimeout(Configuration.getConnectionTimeouts().getConnectionTimeout());
			connection.setReadTimeout(Configuration.getConnectionTimeouts().getReplyTimeout());
			connection.setRequestProperty("Content-Type", WireFormat.CONTENT_TYPE); //$NON-NLS-1$
			connection.setRequestProperty("Content-Encoding", GZIP); //$NON-NLS-1$
			connection.setRequestProperty("Accept-Encoding", GZIP); //$NON-NLS-1$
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
			out = new DataOutputStream(new GZIPOutputStream(
				new BufferedOutputStream(connection.getOutputStream(), CHUNK_SIZE)));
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

	private static Object readResponse(HttpURLConnection connection) throws ESException {
		try {
			final int status = connection.getResponseCode();
			if (status == HttpURLConnection.HTTP_UNAUTHORIZED) {
				final ESException refusal = readRefusal(connection);
				if (refusal != null) {
					throw refusal;
				}
			}
			if (status != HttpURLConnection.HTTP_OK) {
				throw new ConnectionException(ConnectionManager.REMOTE + "HTTP " + status + ' ' //$NON-NLS-1$
					+ connection.getResponseMessage() + errorDetail(connection));
			}
			InputStream body = new BufferedInputStream(connection.getInputStream(), CHUNK_SIZE);
			if (GZIP.equals(connection.getContentEncoding())) {
				body = new GZIPInputStream(body);
			}
			final DataInputStream in = new DataInputStream(body);
			try {
				final byte kind = in.readByte();
				if (kind == WireFormat.RESULT) {
					return WireFormat.readValue(in, receivingFiles());
				}
				throw WireFormat.readError(in);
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
}
