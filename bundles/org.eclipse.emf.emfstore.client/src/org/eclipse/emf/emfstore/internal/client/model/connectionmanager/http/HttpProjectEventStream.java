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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ProjectEventStream;
import org.eclipse.emf.emfstore.internal.server.connection.http.ProjectEvents;
import org.eclipse.emf.emfstore.internal.server.exceptions.UnknownSessionException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * Reads the server-sent events of a project, see {@link ProjectEvents}.
 */
final class HttpProjectEventStream implements ProjectEventStream {

	/** The server gives a sign of life every 20 seconds or more often. */
	private static final int READ_TIMEOUT_MS = 60000;
	/** The server answers at once. One that stops may accept a connection and forget it. */
	private static final int ANSWER_TIMEOUT_MS = 10000;

	private final HttpURLConnection connection;
	private final SocketKeeper sockets;
	private final BufferedReader reader;

	/**
	 * Connects.
	 *
	 * @param interfaceUrl the URL of the server's interface, with a slash at its end
	 * @param socketFactory decides which certificates are trusted
	 * @param verifier decides which host names are accepted
	 * @param session the session's id
	 * @param projectId the project's id
	 * @throws IOException if the server refuses or can't be reached
	 * @throws ESException if the server doesn't know the session
	 */
	HttpProjectEventStream(URL interfaceUrl, SSLSocketFactory socketFactory, HostnameVerifier verifier, String session,
		String projectId) throws IOException, ESException {
		connection = (HttpURLConnection) new URL(interfaceUrl, ProjectEvents.PATH + '?' + ProjectEvents.PROJECT + '='
			+ URLEncoder.encode(projectId, StandardCharsets.UTF_8)).openConnection();
		sockets = new SocketKeeper(socketFactory);
		if (connection instanceof HttpsURLConnection) {
			// a factory of its own also keeps the stream away from the connections that calls share
			((HttpsURLConnection) connection).setSSLSocketFactory(sockets);
			((HttpsURLConnection) connection).setHostnameVerifier(verifier);
		}
		connection.setConnectTimeout(Configuration.getConnectionTimeouts().getConnectionTimeout());
		connection.setReadTimeout(ANSWER_TIMEOUT_MS);
		connection.setUseCaches(false);
		connection.setRequestProperty("Accept", "text/event-stream"); //$NON-NLS-1$ //$NON-NLS-2$
		connection.setRequestProperty("Authorization", "Bearer " + session); //$NON-NLS-1$ //$NON-NLS-2$
		boolean connected = false;
		try {
			final int status = connection.getResponseCode();
			if (status == HttpURLConnection.HTTP_NOT_FOUND || status == HttpURLConnection.HTTP_BAD_METHOD) {
				throw new NotOfferedException("HTTP " + status); //$NON-NLS-1$
			}
			if (status == HttpURLConnection.HTTP_UNAUTHORIZED) {
				throw new UnknownSessionException("HTTP " + status); //$NON-NLS-1$
			}
			if (status != HttpURLConnection.HTTP_OK) {
				throw new IOException("HTTP " + status); //$NON-NLS-1$
			}
			sockets.setReadTimeout(READ_TIMEOUT_MS);
			reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
			connected = true;
		} finally {
			if (!connected) {
				sockets.close();
			}
		}
	}

	/**
	 * {@inheritDoc}
	 */
	public Event next() throws IOException {
		String kind = null;
		String data = ""; //$NON-NLS-1$
		while (true) {
			final String line = reader.readLine();
			if (line == null) {
				return null;
			}
			if (line.startsWith("event:")) { //$NON-NLS-1$
				kind = line.substring("event:".length()).trim(); //$NON-NLS-1$
			} else if (line.startsWith("data:")) { //$NON-NLS-1$
				data = line.substring("data:".length()).trim(); //$NON-NLS-1$
			} else if (line.isEmpty()) {
				final Event event = parse(kind, data);
				if (event != null) {
					return event;
				}
				kind = null;
				data = ""; //$NON-NLS-1$
			}
		}
	}

	private static Event parse(String kind, String data) throws IOException {
		if (kind == null) {
			return new Event(Kind.HEARTBEAT, null, 0, null);
		}
		if (ProjectEvents.DELETED_EVENT.equals(kind)) {
			return new Event(Kind.DELETED, null, 0, null);
		}
		if (!ProjectEvents.VERSION_EVENT.equals(kind)) {
			// from a newer server
			return null;
		}
		final Map<String, String> fields = new HashMap<String, String>();
		for (final String field : data.split("&")) { //$NON-NLS-1$
			final int equals = field.indexOf('=');
			if (equals > 0) {
				fields.put(field.substring(0, equals),
					URLDecoder.decode(field.substring(equals + 1), StandardCharsets.UTF_8));
			}
		}
		final String author = fields.get(ProjectEvents.AUTHOR);
		try {
			return new Event(Kind.VERSION, fields.get(ProjectEvents.BRANCH),
				Integer.parseInt(fields.get(ProjectEvents.VERSION)),
				author == null || author.isEmpty() ? null : author);
		} catch (final NumberFormatException ex) {
			throw new IOException("Unexpected event: " + data, ex); //$NON-NLS-1$
		}
	}

	/**
	 * {@inheritDoc}
	 */
	public void close() {
		// HttpURLConnection.disconnect() would wait for the thread that reads
		sockets.close();
	}

	/** Remembers the connection's socket, because closing it is the only way to end a read at once. */
	private static final class SocketKeeper extends SSLSocketFactory {

		private final SSLSocketFactory factory;
		private Socket socket;
		private boolean closed;

		SocketKeeper(SSLSocketFactory factory) {
			this.factory = factory;
		}

		private synchronized Socket keep(Socket created) throws IOException {
			socket = created;
			if (closed) {
				created.close();
			}
			return created;
		}

		synchronized void setReadTimeout(int timeout) throws IOException {
			if (socket != null) {
				socket.setSoTimeout(timeout);
			}
		}

		void close() {
			final Socket current;
			synchronized (this) {
				closed = true;
				current = socket;
			}
			if (current != null) {
				try {
					current.close();
				} catch (final IOException ex) {
					// it is of no use any more
					return;
				}
			}
		}

		@Override
		public String[] getDefaultCipherSuites() {
			return factory.getDefaultCipherSuites();
		}

		@Override
		public String[] getSupportedCipherSuites() {
			return factory.getSupportedCipherSuites();
		}

		@Override
		public Socket createSocket() throws IOException {
			return keep(factory.createSocket());
		}

		@Override
		public Socket createSocket(Socket plain, String host, int port, boolean autoClose) throws IOException {
			return keep(factory.createSocket(plain, host, port, autoClose));
		}

		@Override
		public Socket createSocket(String host, int port) throws IOException {
			return keep(factory.createSocket(host, port));
		}

		@Override
		public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
			return keep(factory.createSocket(host, port, localHost, localPort));
		}

		@Override
		public Socket createSocket(InetAddress host, int port) throws IOException {
			return keep(factory.createSocket(host, port));
		}

		@Override
		public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
			throws IOException {
			return keep(factory.createSocket(address, port, localAddress, localPort));
		}
	}
}
