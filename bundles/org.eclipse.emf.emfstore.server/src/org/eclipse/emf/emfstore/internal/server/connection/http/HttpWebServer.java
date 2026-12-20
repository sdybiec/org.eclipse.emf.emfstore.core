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
package org.eclipse.emf.emfstore.internal.server.connection.http;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.SSLContext;

import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.exceptions.ServerKeyStoreException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESServerInitException;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.util.thread.QueuedThreadPool;

/**
 * The embedded Jetty server of the HTTP transport. Each server interface registers an {@link HttpEndpoint}; the
 * server runs while at least one is registered.
 * <p>
 * Every call is a POST to {@code /emfstore/v1/<interface>/<method>}. The body holds the argument count and the
 * arguments in {@link WireFormat}; the response holds {@link WireFormat#RESULT} and the result, or
 * {@link WireFormat#ERROR} and the error. Bodies are gzip compressed when the peer says it accepts that.
 */
public final class HttpWebServer {

	private static final String GZIP = "gzip"; //$NON-NLS-1$
	private static final int MAX_ARGUMENTS = 64;
	private static final int MAX_THREADS = 200;
	private static final int IDLE_TIMEOUT_MS = 30 * 60 * 1000;

	private static HttpWebServer instance;

	private final Map<String, HttpEndpoint> endpoints = new ConcurrentHashMap<String, HttpEndpoint>();
	private Server server;
	private int port = -1;

	private HttpWebServer() {
	}

	/**
	 * @return the server of this process
	 */
	public static synchronized HttpWebServer getInstance() {
		if (instance == null) {
			instance = new HttpWebServer();
		}
		return instance;
	}

	/**
	 * Returns the port the HTTP transport uses, as the server configuration sets it.
	 *
	 * @return the port
	 */
	public static int getConfiguredPort() {
		final String key = "http".equals(ServerConfiguration.getTransport()) //$NON-NLS-1$
			? ServerConfiguration.XML_RPC_PORT
			: ServerConfiguration.HTTP_PORT;
		final String fallback = "http".equals(ServerConfiguration.getTransport()) //$NON-NLS-1$
			? ServerConfiguration.XML_RPC_PORT_DEFAULT
			: ServerConfiguration.HTTP_PORT_DEFAULT;
		final String fromSystem = System.getProperty(key);
		final String value = fromSystem != null ? fromSystem : ServerConfiguration.getProperties().getProperty(key,
			fallback);
		try {
			return Integer.parseInt(value.trim());
		} catch (final NumberFormatException ex) {
			return Integer.parseInt(fallback);
		}
	}

	/**
	 * Registers an endpoint and starts the server if it is not running.
	 *
	 * @param endpoint the endpoint
	 * @throws ESServerInitException if the server cannot start
	 */
	public synchronized void addEndpoint(HttpEndpoint endpoint) throws ESServerInitException {
		endpoints.put(endpoint.getName(), endpoint);
		if (server == null) {
			start(getConfiguredPort());
		}
	}

	/**
	 * Removes an endpoint and stops the server when none is left.
	 *
	 * @param name the endpoint's name
	 */
	public synchronized void removeEndpoint(String name) {
		endpoints.remove(name);
		if (endpoints.isEmpty() && server != null) {
			try {
				server.stop();
			} catch (final Exception ex) {
				// SUPPRESS CHECKSTYLE IllegalCatch: Jetty declares Exception
				ModelUtil.logException("Stopping the HTTP transport failed", ex); //$NON-NLS-1$
			}
			server = null;
			port = -1;
		}
	}

	/**
	 * @return the port the server listens on, or -1 if it is not running
	 */
	public synchronized int getPort() {
		return port;
	}

	private void start(int requestedPort) throws ESServerInitException {
		final QueuedThreadPool threads = new QueuedThreadPool(MAX_THREADS);
		threads.setName("emfstore-http"); //$NON-NLS-1$
		final Server newServer = new Server(threads);

		final SslContextFactory.Server ssl = new SslContextFactory.Server();
		ssl.setSslContext(createSslContext());
		ssl.setIncludeProtocols("TLSv1.3", "TLSv1.2"); //$NON-NLS-1$ //$NON-NLS-2$
		ssl.setSniRequired(false);
		final HttpConfiguration httpConfiguration = new HttpConfiguration();
		final SecureRequestCustomizer secure = new SecureRequestCustomizer();
		// EMFStore's certificates need not name the host, as with XML-RPC; clients trust the certificate itself
		secure.setSniHostCheck(false);
		secure.setSniRequired(false);
		httpConfiguration.addCustomizer(secure);
		final ServerConnector connector = new ServerConnector(newServer, ssl,
			new HttpConnectionFactory(httpConfiguration));
		connector.setPort(requestedPort);
		connector.setIdleTimeout(IDLE_TIMEOUT_MS);
		newServer.addConnector(connector);
		newServer.setHandler(new CallHandler());
		try {
			newServer.start();
		} catch (final Exception ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: Jetty declares Exception
			try {
				newServer.stop();
			} catch (final Exception ignored) {
				// SUPPRESS CHECKSTYLE IllegalCatch: best effort
			}
			throw new ESServerInitException("Could not start the HTTP transport on port " + requestedPort, ex); //$NON-NLS-1$
		}
		server = newServer;
		port = connector.getLocalPort();
		ModelUtil.logInfo("HTTP transport listening on port " + port); //$NON-NLS-1$
	}

	private static SSLContext createSslContext() throws ESServerInitException {
		try {
			final SSLContext context = SSLContext.getInstance("TLS"); //$NON-NLS-1$
			context.init(ServerKeyStoreManager.getInstance().getKeyManagerFactory().getKeyManagers(), null, null);
			return context;
		} catch (final ServerKeyStoreException ex) {
			throw new ESServerInitException(ex);
		} catch (final java.security.GeneralSecurityException ex) {
			throw new ESServerInitException(ex);
		}
	}

	/**
	 * Decodes a call, runs it and encodes the result.
	 */
	private final class CallHandler extends Handler.Abstract {

		@Override
		public boolean handle(Request request, Response response, Callback callback) throws Exception {
			final String path = Request.getPathInContext(request);
			if (path == null || !path.startsWith(WireFormat.PATH_PREFIX)) {
				return false;
			}
			if (!"POST".equals(request.getMethod())) { //$NON-NLS-1$
				Response.writeError(request, response, callback, HttpStatus.METHOD_NOT_ALLOWED_405);
				return true;
			}
			final String rest = path.substring(WireFormat.PATH_PREFIX.length());
			final int slash = rest.indexOf('/');
			final HttpEndpoint endpoint = slash > 0 ? endpoints.get(rest.substring(0, slash)) : null;
			if (endpoint == null) {
				Response.writeError(request, response, callback, HttpStatus.NOT_FOUND_404,
					"No such interface; registered: " + endpoints.keySet()); //$NON-NLS-1$
				return true;
			}
			final String methodName = rest.substring(slash + 1);

			final WireFormat.ObjectEncoding objectEncoding = WireFormat.ObjectEncoding
				.parse(request.getHeaders().get(WireFormat.OBJECT_ENCODING_HEADER));
			if (objectEncoding == null) {
				Response.writeError(request, response, callback, HttpStatus.BAD_REQUEST_400,
					"Unknown object encoding " + request.getHeaders().get(WireFormat.OBJECT_ENCODING_HEADER)); //$NON-NLS-1$
				return true;
			}

			final List<Object> arguments;
			try {
				arguments = readArguments(request);
			} catch (final IOException ex) {
				Response.writeError(request, response, callback, HttpStatus.BAD_REQUEST_400, ex.getMessage());
				return true;
			}
			if (!endpoint.hasMethod(methodName, arguments.size())) {
				Response.writeError(request, response, callback, HttpStatus.NOT_FOUND_404,
					"No method " + methodName + " with " + arguments.size() + " arguments"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				return true;
			}

			Object result = null;
			Throwable error = null;
			try {
				result = endpoint.invoke(methodName, arguments);
			} catch (final InvocationTargetException ex) {
				error = ex.getCause();
			} catch (final IllegalArgumentException ex) {
				error = new ESException(ex.getMessage());
			}
			if (error != null && !(error instanceof ESException)) {
				ModelUtil.logException("HTTP call " + endpoint.getName() + '.' + methodName + " failed", error); //$NON-NLS-1$ //$NON-NLS-2$
			}

			final String accept = request.getHeaders().get(HttpHeader.ACCEPT_ENCODING);
			final boolean gzip = accept != null && accept.contains(GZIP);
			response.setStatus(HttpStatus.OK_200);
			response.getHeaders().put(HttpHeader.CONTENT_TYPE, WireFormat.CONTENT_TYPE);
			if (gzip) {
				response.getHeaders().put(HttpHeader.CONTENT_ENCODING, GZIP);
			}
			OutputStream body = new BufferedOutputStream(Content.Sink.asOutputStream(response));
			if (gzip) {
				body = new GZIPOutputStream(body, true);
			}
			try (DataOutputStream out = new DataOutputStream(body)) {
				if (error == null) {
					out.writeByte(WireFormat.RESULT);
					WireFormat.writeValue(out, result, objectEncoding);
				} else {
					out.writeByte(WireFormat.ERROR);
					WireFormat.writeError(out, error);
				}
			} catch (final IOException ex) {
				callback.failed(ex);
				return true;
			}
			callback.succeeded();
			return true;
		}

		private List<Object> readArguments(Request request) throws IOException {
			InputStream body = new BufferedInputStream(Content.Source.asInputStream(request));
			final String encoding = request.getHeaders().get(HttpHeader.CONTENT_ENCODING);
			if (encoding != null && encoding.contains(GZIP)) {
				body = new GZIPInputStream(body);
			}
			final DataInputStream in = new DataInputStream(body);
			final int count = in.readInt();
			if (count < 0 || count > MAX_ARGUMENTS) {
				throw new IOException("Invalid argument count " + count); //$NON-NLS-1$
			}
			final List<Object> arguments = new ArrayList<Object>(count);
			for (int i = 0; i < count; i++) {
				arguments.add(WireFormat.readValue(in));
			}
			return arguments;
		}
	}
}
