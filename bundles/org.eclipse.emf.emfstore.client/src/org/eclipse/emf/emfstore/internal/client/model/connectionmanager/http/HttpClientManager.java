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
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

import org.eclipse.emf.emfstore.client.exceptions.ESCertificateException;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.xmlrpc.XmlRpcClientManager;
import org.eclipse.emf.emfstore.internal.common.SocketUtil;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat;
import org.eclipse.emf.emfstore.internal.server.exceptions.ConnectionException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SerializationException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * Sends server calls over the HTTP transport. Everything except the call itself, such as uploading and
 * downloading change packages in fragments, is inherited.
 */
public class HttpClientManager extends XmlRpcClientManager {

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
		super(serverInterface);
		this.serverInterface = serverInterface;
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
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
	 * {@inheritDoc}
	 */
	@Override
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
		try {
			sendRequest(connection, params);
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

	private void sendRequest(HttpURLConnection connection, Object[] params) throws ESException {
		final WireFormat.ObjectEncoding encoding = objectEncoding();
		try {
			connection.setRequestMethod("POST"); //$NON-NLS-1$
			connection.setDoOutput(true);
			connection.setConnectTimeout(Configuration.getXMLRPC().getXMLRPCConnectionTimeout());
			connection.setReadTimeout(Configuration.getXMLRPC().getXMLRPCReplyTimeout());
			connection.setRequestProperty("Content-Type", WireFormat.CONTENT_TYPE); //$NON-NLS-1$
			connection.setRequestProperty("Content-Encoding", GZIP); //$NON-NLS-1$
			connection.setRequestProperty("Accept-Encoding", GZIP); //$NON-NLS-1$
			connection.setRequestProperty(WireFormat.OBJECT_ENCODING_HEADER, encoding.name().toLowerCase(java.util.Locale.ROOT));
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

	private static Object readResponse(HttpURLConnection connection) throws ESException {
		try {
			final int status = connection.getResponseCode();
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
					return WireFormat.readValue(in);
				}
				throw WireFormat.readError(in);
			} finally {
				in.close();
			}
		} catch (final IOException ex) {
			throw new ConnectionException(ConnectionManager.REMOTE + ex.getMessage(), ex);
		}
	}
}
