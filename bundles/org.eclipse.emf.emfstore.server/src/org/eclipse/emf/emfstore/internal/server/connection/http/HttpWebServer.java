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
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.SSLContext;

import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.admin.ServerCalls;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.exceptions.ServerKeyStoreException;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESServerInitException;
import org.eclipse.jetty.alpn.java.server.JDK9ServerALPNProcessor;
import org.eclipse.jetty.alpn.server.ALPNServerConnectionFactory;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.http.PreEncodedHttpField;
import org.eclipse.jetty.http2.HTTP2Cipher;
import org.eclipse.jetty.http2.hpack.HpackFieldPreEncoder;
import org.eclipse.jetty.http2.server.HTTP2ServerConnectionFactory;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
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

	/** Whether Jetty can write HTTP/2. Set when this class is loaded, which is before the server creates any part of Jetty. */
	private static final boolean HTTP2 = prepareHttp2();

	private static final String GZIP = "gzip"; //$NON-NLS-1$
	private static final String BEARER = "Bearer "; //$NON-NLS-1$
	private static final Pattern SESSION_TOKEN = Pattern.compile("[A-Za-z0-9._~+/=-]{1,256}"); //$NON-NLS-1$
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
		return ServerConfiguration.getPort();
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
	 * @param name the endpoint's name
	 * @return the endpoint, or <code>null</code> if there is none of that name
	 */
	public HttpEndpoint getEndpoint(String name) {
		return endpoints.get(name);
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

		final ServerConnector connector = createConnector(newServer);
		connector.setPort(requestedPort);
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

	/**
	 * Creates a connector for HTTPS with the server's own key.
	 *
	 * @param newServer the Jetty server it is for
	 * @return the connector, without a port
	 * @throws ESServerInitException if the server's key can't be used
	 */
	public static ServerConnector createConnector(Server newServer) throws ESServerInitException {
		return createConnector(newServer, false);
	}

	/**
	 * Creates a connector for HTTPS that also speaks HTTP/2, for browsers. They open few connections to a server over
	 * HTTP/1.1, and each project in use keeps one for its events. Clients without HTTP/2 use HTTP/1.1.
	 *
	 * @param newServer the Jetty server it is for
	 * @return the connector, without a port
	 * @throws ESServerInitException if the server's key can't be used
	 */
	public static ServerConnector createBrowserConnector(Server newServer) throws ESServerInitException {
		return createConnector(newServer, true);
	}

	private static ServerConnector createConnector(Server newServer, boolean browsers) throws ESServerInitException {
		final boolean http2 = HTTP2 && browsers;
		if (browsers && !http2) {
			ModelUtil.logWarning("Other code in this program used Jetty before, so the interface for web clients runs without " //$NON-NLS-1$
				+ "HTTP/2. A browser can then have five projects in use at most."); //$NON-NLS-1$
		}
		final SslContextFactory.Server ssl = new SslContextFactory.Server();
		ssl.setSslContext(createSslContext());
		ssl.setIncludeProtocols("TLSv1.3", "TLSv1.2"); //$NON-NLS-1$ //$NON-NLS-2$
		ssl.setSniRequired(false);
		final HttpConfiguration httpConfiguration = new HttpConfiguration();
		final SecureRequestCustomizer secure = new SecureRequestCustomizer();
		// EMFStore's certificates need not name the host; clients trust the certificate itself
		secure.setSniHostCheck(false);
		secure.setSniRequired(false);
		httpConfiguration.addCustomizer(secure);
		final HttpConnectionFactory http1 = new HttpConnectionFactory(httpConfiguration);
		final ServerConnector connector;
		if (http2) {
			// HTTP/2 refuses some of the ciphers that TLS 1.2 may still choose, so they come last
			ssl.setCipherComparator(HTTP2Cipher.COMPARATOR);
			final ALPNServerConnectionFactory negotiation = withClassLoaderOf(JDK9ServerALPNProcessor.class,
				ALPNServerConnectionFactory::new);
			negotiation.setDefaultProtocol(http1.getProtocol());
			connector = new ClosingConnector(newServer, ssl, negotiation,
				new HTTP2ServerConnectionFactory(httpConfiguration), http1);
		} else {
			connector = new ClosingConnector(newServer, ssl, http1);
		}
		connector.setIdleTimeout(IDLE_TIMEOUT_MS);
		return connector;
	}

	/**
	 * Jetty looks for two parts of HTTP/2 with the thread's class loader, which in OSGi doesn't know them: the one that
	 * talks to Java's TLS and the one that writes headers. It looks for the second only once, when a program first uses
	 * Jetty.
	 */
	private static boolean prepareHttp2() {
		withClassLoaderOf(HpackFieldPreEncoder.class, () -> new PreEncodedHttpField(HttpHeader.ACCEPT, "")); //$NON-NLS-1$
		try {
			return new PreEncodedHttpField(HttpHeader.ACCEPT, "").getEncodedLength(HttpVersion.HTTP_2) > 0; //$NON-NLS-1$
		} catch (final NullPointerException ex) {
			// Jetty has no way to ask
			return false;
		}
	}

	private static <T> T withClassLoaderOf(Class<?> type, Supplier<T> action) {
		final Thread thread = Thread.currentThread();
		final ClassLoader previous = thread.getContextClassLoader();
		thread.setContextClassLoader(type.getClassLoader());
		try {
			return action.get();
		} finally {
			thread.setContextClassLoader(previous);
		}
	}

	/**
	 * Uses the server's current certificate for new connections. Open ones go on.
	 *
	 * @throws ESServerInitException if the certificate can't be used
	 */
	public synchronized void reloadCertificate() throws ESServerInitException {
		if (server != null) {
			reloadCertificate(server);
		}
	}

	/**
	 * Uses the server's current certificate for new connections to a web server.
	 *
	 * @param webServer a web server with a connector of {@link #createConnector(Server)}
	 * @throws ESServerInitException if the certificate can't be used
	 */
	public static void reloadCertificate(Server webServer) throws ESServerInitException {
		final SSLContext context = createSslContext();
		for (final Connector connector : webServer.getConnectors()) {
			final SslConnectionFactory ssl = connector.getConnectionFactory(SslConnectionFactory.class);
			try {
				ssl.getSslContextFactory().reload(factory -> factory.setSslContext(context));
			} catch (final Exception ex) {
				// SUPPRESS CHECKSTYLE IllegalCatch: Jetty declares Exception
				throw new ESServerInitException("Could not use the new certificate", ex); //$NON-NLS-1$
			}
		}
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
			if ("GET".equals(request.getMethod()) //$NON-NLS-1$
				&& path.equals(WireFormat.PATH_PREFIX + HttpConnectionHandler.NAME_IN_PATH + '/' + ProjectEvents.PATH)) {
				openEvents(request, response, callback);
				return true;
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
					"No such interface"); //$NON-NLS-1$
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

			final SessionId sessionId;
			try {
				sessionId = parseSession(request.getHeaders().get(HttpHeader.AUTHORIZATION));
			} catch (final IllegalArgumentException ex) {
				Response.writeError(request, response, callback, HttpStatus.BAD_REQUEST_400, ex.getMessage());
				return true;
			}
			// check a sent session before reading the body, so a refused caller cannot make the server parse it.
			// A call without one reaches the server method with a null session, which refuses it as EMFStore always did.
			final Boolean needsSession = endpoint.requiresSession(methodName);
			if (sessionId != null && !Boolean.FALSE.equals(needsSession)) {
				try {
					endpoint.validateSession(sessionId);
				} catch (final ESException ex) {
					skipRefusedBody(request);
					writeBody(request, response, callback, HttpStatus.UNAUTHORIZED_401, null, ex, objectEncoding);
					return true;
				}
			}

			List<Object> arguments;
			try {
				arguments = readArguments(request, sessionId == null ? endpoint.getMaxBodyWithoutSession()
					: ServerConfiguration.getMaxRequestSize());
			} catch (final IOException ex) {
				Response.writeError(request, response, callback, HttpStatus.BAD_REQUEST_400, ex.getMessage());
				return true;
			}
			// a client given a null session sends it as an ordinary first argument
			if (sessionId == null && endpoint.isNullSessionArgument(methodName, arguments)) {
				arguments = arguments.subList(1, arguments.size());
			}
			if (!endpoint.hasMethod(methodName, arguments.size())) {
				deleteUnclaimed(receivedFiles(arguments));
				Response.writeError(request, response, callback, HttpStatus.NOT_FOUND_404,
					"No method " + methodName + " with " + arguments.size() + " arguments"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				return true;
			}

			Object result = null;
			Throwable error = null;
			final Map<FileBasedChangePackage, String> receivedFiles = receivedFiles(arguments);
			try {
				result = ServerCalls.getInstance().invoke(endpoint, methodName, sessionId, arguments);
			} catch (final InvocationTargetException ex) {
				error = ex.getCause();
			} catch (final IllegalArgumentException ex) {
				error = new ESException(ex.getMessage());
			} finally {
				deleteUnclaimed(receivedFiles);
			}
			if (error != null && !(error instanceof ESException)) {
				ModelUtil.logException("HTTP call " + endpoint.getName() + '.' + methodName + " failed", error); //$NON-NLS-1$ //$NON-NLS-2$
			}

			if (error == null && "logIn".equals(methodName)) { //$NON-NLS-1$
				announceNextCertificate(response);
			}
			writeBody(request, response, callback, HttpStatus.OK_200, result, error, objectEncoding);
			return true;
		}

		private void openEvents(Request request, Response response, Callback callback) {
			final HttpEndpoint endpoint = endpoints.get(HttpConnectionHandler.NAME_IN_PATH);
			if (endpoint == null) {
				ProjectEvents.refuseWhileStopping(request, response, callback);
				return;
			}
			final SessionId sessionId;
			try {
				sessionId = parseSession(request.getHeaders().get(HttpHeader.AUTHORIZATION));
			} catch (final IllegalArgumentException ex) {
				Response.writeError(request, response, callback, HttpStatus.BAD_REQUEST_400, ex.getMessage());
				return;
			}
			try {
				if (sessionId == null) {
					throw new ESException("No session"); //$NON-NLS-1$
				}
				endpoint.validateSession(sessionId);
			} catch (final ESException ex) {
				response.getHeaders().put(HttpHeader.WWW_AUTHENTICATE, challenge(ex));
				Response.writeError(request, response, callback, HttpStatus.UNAUTHORIZED_401);
				return;
			}
			ProjectEvents.getInstance().open(request, response, callback, sessionId);
		}

		/* The client trusts this connection, so it can learn here which certificate to trust next. */
		private void announceNextCertificate(Response response) {
			try {
				final Certificate next = ServerKeyStoreManager.getInstance().getNextCertificate();
				if (next != null) {
					response.getHeaders().put(WireFormat.NEXT_CERTIFICATE_HEADER,
						Base64.getEncoder().encodeToString(next.getEncoded()));
				}
			} catch (final ServerKeyStoreException | CertificateEncodingException ex) {
				ModelUtil.logException("Could not tell a client about the next certificate", ex); //$NON-NLS-1$
			}
		}

		/*
		 * Jetty closes the connection of a request that wasn't read to its end. If the rest arrives after that, the
		 * connection is reset, and the client may see a lost connection in place of the refusal. A client that asked
		 * before sending a large body never sends it, and reading would tell it to.
		 */
		private void skipRefusedBody(Request request) {
			if (request.getHeaders().contains(HttpHeader.EXPECT)) {
				return;
			}
			try {
				WireFormat.drainBody(Content.Source.asInputStream(request));
			} catch (final IOException ex) {
				// the rest can't be read, which doesn't matter for the answer
				ModelUtil.logInfo("The rest of a refused call is missing: " + ex.getMessage()); //$NON-NLS-1$
			}
		}

		private void writeBody(Request request, Response response, Callback callback, int status, Object result,
			Throwable error, WireFormat.ObjectEncoding objectEncoding) {
			final String accept = request.getHeaders().get(HttpHeader.ACCEPT_ENCODING);
			final Integer asked = WireFormat.parseCompression(request.getHeaders().get(WireFormat.COMPRESSION_HEADER), 1);
			final int level = asked != null ? asked.intValue() : ServerConfiguration.getCompressionLevel();
			final boolean gzip = accept != null && accept.contains(GZIP) && level > 0;
			response.setStatus(status);
			if (status == HttpStatus.UNAUTHORIZED_401) {
				response.getHeaders().put(HttpHeader.WWW_AUTHENTICATE, challenge(error));
			}
			response.getHeaders().put(HttpHeader.CONTENT_TYPE, WireFormat.CONTENT_TYPE);
			response.getHeaders().put(WireFormat.CHECKSUM_TIME_ZONE_HEADER,
				ServerConfiguration.getChecksumTimeZone().getID());
			if (gzip) {
				response.getHeaders().put(HttpHeader.CONTENT_ENCODING, GZIP);
			}
			OutputStream body = new BufferedOutputStream(Content.Sink.asOutputStream(response));
			try {
				if (gzip) {
					body = WireFormat.gzip(body, level, true);
				}
				try (DataOutputStream out = new DataOutputStream(body)) {
					if (error == null) {
						out.writeByte(WireFormat.RESULT);
						WireFormat.writeValue(out, result, objectEncoding);
					} else {
						out.writeByte(WireFormat.ERROR);
						WireFormat.writeError(out, error);
					}
				}
			} catch (final IOException ex) {
				callback.failed(ex);
				return;
			}
			callback.succeeded();
		}

		/*
		 * RFC 6750: a refused session gets error="invalid_token" with the reason. The
		 * body carries the same error, but some HTTP clients drop the body of a 401.
		 */
		private String challenge(Throwable error) {
			final String reason = error.getMessage() == null ? "" : error.getMessage(); //$NON-NLS-1$
			return "Bearer error=\"invalid_token\", error_description=\"" //$NON-NLS-1$
				+ reason.replaceAll("[^\\x20-\\x7e]|[\"\\\\]", " ") + '"'; //$NON-NLS-1$ //$NON-NLS-2$
		}

		private SessionId parseSession(String authorization) {
			if (authorization == null) {
				return null;
			}
			if (!authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
				throw new IllegalArgumentException("Expected a Bearer authorization"); //$NON-NLS-1$
			}
			final String token = authorization.substring(BEARER.length()).trim();
			if (!SESSION_TOKEN.matcher(token).matches()) {
				throw new IllegalArgumentException("Malformed session token"); //$NON-NLS-1$
			}
			final SessionId sessionId = ModelFactory.eINSTANCE.createSessionId();
			sessionId.setId(token);
			return sessionId;
		}

		private List<Object> readArguments(Request request, long maxSize) throws IOException {
			final InputStream raw = new BufferedInputStream(Content.Source.asInputStream(request));
			InputStream body = raw;
			final String encoding = request.getHeaders().get(HttpHeader.CONTENT_ENCODING);
			if (encoding != null && encoding.contains(GZIP)) {
				body = new GZIPInputStream(body);
			}
			// the limit counts decompressed bytes, because a small body can expand a thousandfold
			final DataInputStream in = new DataInputStream(new LimitedInputStream(body, maxSize));
			final int count = in.readInt();
			if (count < 0 || count > MAX_ARGUMENTS) {
				throw new IOException("Invalid argument count " + count); //$NON-NLS-1$
			}
			final List<Object> arguments = new ArrayList<Object>(count);
			// a server that stores change packages in files receives them straight into files
			final WireFormat.ChangePackageFiles files = ServerConfiguration.useFileBasedChangePackageOnServer()
				? SERVER_FILES
				: null;
			try {
				for (int i = 0; i < count; i++) {
					arguments.add(WireFormat.readUntrustedValue(in, files));
				}
				// Read to the end of the body, gzip trailer included. Jetty closes a connection whose request
				// was not read to its end, so without this every call would need a new TCP and TLS handshake.
				if (in.read() != -1 || WireFormat.drainBody(raw) != 0) {
					throw new IOException("Unexpected data after the arguments"); //$NON-NLS-1$
				}
			} catch (final IOException ex) {
				deleteUnclaimed(receivedFiles(arguments));
				throw ex;
			}
			return arguments;
		}

		/*
		 * Change packages received into temporary files, with the path each was received at. A server method that
		 * keeps one moves it into the project's storage; the files of any other are deleted after the call.
		 */
		private Map<FileBasedChangePackage, String> receivedFiles(List<Object> arguments) {
			final Map<FileBasedChangePackage, String> received = new IdentityHashMap<FileBasedChangePackage, String>();
			for (final Object argument : arguments) {
				if (argument instanceof FileBasedChangePackage) {
					final FileBasedChangePackage changePackage = (FileBasedChangePackage) argument;
					received.put(changePackage, changePackage.getFilePath());
				}
			}
			return received;
		}

		private void deleteUnclaimed(Map<FileBasedChangePackage, String> received) {
			for (final Map.Entry<FileBasedChangePackage, String> entry : received.entrySet()) {
				final FileBasedChangePackage changePackage = entry.getKey();
				if (entry.getValue() != null && entry.getValue().equals(changePackage.getFilePath())) {
					WireFormat.deleteFiles(changePackage);
				}
			}
		}
	}

	private static final WireFormat.ChangePackageFiles SERVER_FILES = new WireFormat.ChangePackageFiles() {
		public int getThreshold() {
			return 0;
		}

		public FileBasedChangePackage create() throws IOException {
			return WireFormat.newTemporaryChangePackage(false);
		}
	};
}
