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
package org.eclipse.emf.emfstore.example.website;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.emf.emfstore.client.ESReplica;
import org.eclipse.emf.emfstore.client.ESReplicaChange;
import org.eclipse.emf.emfstore.client.ESReplicaListener;
import org.eclipse.emf.emfstore.client.ESReplicaOptions;
import org.eclipse.emf.emfstore.client.ESReplicaView;
import org.eclipse.emf.emfstore.client.ESReplicaViewCache;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;

/**
 * A web site about a bowling project. It keeps a read-only copy of the project in memory, answers all requests from
 * there, and tells open pages when they have changed.
 * <p>
 * It has no TLS and no sign-in. In production, put a web server with both in front of it.
 * </p>
 */
@SuppressWarnings("nls")
public final class WebSite implements AutoCloseable {

	private static final long HEARTBEAT_SECONDS = 15;
	private static final Duration OLD = Duration.ofMinutes(1);
	private static final int WAITING_CONNECTIONS = 4096;
	private static final int LONGEST_SEARCH = 50;

	private final Server server = new Server();
	private final ServerConnector connector = new ServerConnector(server);
	private final ESReplica replica;
	private final ESReplicaViewCache views;
	private final Events events = new Events(this::getState);
	private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(
		task -> Thread.ofPlatform().daemon().name("website-heartbeat").unstarted(task));
	private final byte[] script = resource("/site/site.js");
	private final byte[] style = resource("/site/site.css");

	/**
	 * Opens the site.
	 *
	 * @param mainServer the EMFStore server, or a proxy in front of it
	 * @param projectId the project to show
	 * @param user the name of an account that can read the project
	 * @param password its password
	 * @param folder where to keep the copy, so that the site starts even if the main server can't be reached, or
	 *            <code>null</code>
	 * @param address where to listen. Port 0 takes a free one.
	 * @param cacheBytes how much memory finished pages may take; 0 computes a page for each request
	 * @throws ESException if there is no copy, and the main server can't be reached
	 * @throws IOException if the address can't be used
	 */
	public WebSite(ESServer mainServer, String projectId, String user, String password, File folder,
		InetSocketAddress address, long cacheBytes) throws ESException, IOException {
		replica = mainServer.openReplica(projectId, user, password, new ESReplicaOptions()
			// a request never waits for an update
			.setTwoCopies(true)
			.setFolder(folder)
			.addIndex(Pages.FANS)
			.setListener(new Announcer()), null);
		views = replica.createViewCache(cacheBytes);
		connector.setHost(address.getHostString());
		connector.setPort(address.getPort());
		// after a commit, all open pages ask at once. A refused connection is only tried again after a second.
		connector.setAcceptQueueSize(WAITING_CONNECTIONS);
		server.addConnector(connector);
		server.setHandler(new Requests());
		try {
			server.start();
		} catch (final Exception ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: Jetty declares no other
			close();
			throw new IOException("Could not listen on " + address, ex);
		}
		heartbeat.scheduleWithFixedDelay(events::announce, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
	}

	/**
	 * @return the port of the site
	 */
	public int getPort() {
		return connector.getLocalPort();
	}

	/**
	 * @return the finished pages, for example to see how many requests they answered
	 */
	public ESReplicaViewCache getViews() {
		return views;
	}

	/**
	 * @return the copy of the project
	 */
	public ESReplica getReplica() {
		return replica;
	}

	/**
	 * @return how many pages are open and wait for news
	 */
	public int getOpenPages() {
		return events.getCount();
	}

	@Override
	public void close() {
		heartbeat.shutdownNow();
		events.end();
		try {
			server.stop();
		} catch (final Exception ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: Jetty declares no other
			throw new IllegalStateException(ex);
		} finally {
			replica.close();
		}
	}

	private String getState() {
		final Instant lastCurrent = replica.getLastCurrent();
		// the reason isn't for the public, see ESReplica.getProblem
		final boolean current = lastCurrent != null && lastCurrent.isAfter(Instant.now().minus(OLD));
		return "{\"version\": " + replica.getVersion().getIdentifier() + ", \"current\": " + current + ", \"since\": "
			+ (lastCurrent == null ? null : '"' + lastCurrent.toString() + '"') + '}';
	}

	private static byte[] resource(String name) {
		try (InputStream in = WebSite.class.getResourceAsStream(name)) {
			return in.readAllBytes();
		} catch (final IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private final class Announcer implements ESReplicaListener {

		public void changed(ESReplica changed, ESReplicaChange change) {
			events.announce();
		}
	}

	private final class Requests extends Handler.Abstract {

		@Override
		public boolean handle(Request request, Response response, Callback callback) {
			response.getHeaders().put("X-Content-Type-Options", "nosniff");
			response.getHeaders().put("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'");
			if (!List.of("GET", "HEAD").contains(request.getMethod())) {
				response.getHeaders().put(HttpHeader.ALLOW, "GET, HEAD");
				Response.writeError(request, response, callback, HttpStatus.METHOD_NOT_ALLOWED_405);
				return true;
			}
			final String path = Request.getPathInContext(request);
			switch (path) {
			case "/events" -> events.open(request, response, callback);
			case "/status" -> send(response, callback, "application/json", getState().getBytes(StandardCharsets.UTF_8));
			case "/site.js" -> send(response, callback, "text/javascript; charset=utf-8", script);
			case "/site.css" -> send(response, callback, "text/css; charset=utf-8", style);
			case "/" -> send(request, response, callback, Pages.HOME, null);
			case "/search" -> send(request, response, callback, Pages.SEARCH, getSearch(request));
			default -> {
				if (path.startsWith("/leagues/")) {
					send(request, response, callback, Pages.LEAGUE, path.substring("/leagues/".length()));
				} else if (path.startsWith("/players/")) {
					send(request, response, callback, Pages.PLAYER, path.substring("/players/".length()));
				} else {
					response.setStatus(HttpStatus.NOT_FOUND_404);
					send(response, callback, "text/html; charset=utf-8", Pages.notFound("Not found").body());
				}
			}
			}
			return true;
		}

		private String getSearch(Request request) {
			final String text = Request.extractQueryParameters(request).getValue("q");
			final String part = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
			return part.substring(0, Math.min(part.length(), LONGEST_SEARCH));
		}

		private <P> void send(Request request, Response response, Callback callback, ESReplicaView<P, Page> view,
			P parameter) {
			// The version first: the page can be newer then, but not older than the answer says.
			final int version = replica.read(model -> model.getVersion().getIdentifier());
			// not within a read: only here, the cache computes a page once if many readers ask for it at the same time
			final Page found = views.get(view, parameter);
			response.getHeaders().put("X-Model-Version", version);
			response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-cache");
			final Page page;
			if (found == null) {
				response.setStatus(HttpStatus.NOT_FOUND_404);
				page = Pages.notFound("Not found");
			} else {
				page = found;
				response.getHeaders().put(HttpHeader.ETAG, page.tag());
				if (page.tag().equals(request.getHeaders().get(HttpHeader.IF_NONE_MATCH))) {
					response.setStatus(HttpStatus.NOT_MODIFIED_304);
					callback.succeeded();
					return;
				}
			}
			send(response, callback, "text/html; charset=utf-8", page.body());
		}

		private void send(Response response, Callback callback, String type, byte[] body) {
			response.getHeaders().put(HttpHeader.CONTENT_TYPE, type);
			response.getHeaders().put(HttpHeader.CONTENT_LENGTH, body.length);
			response.write(true, ByteBuffer.wrap(body), callback);
		}
	}
}
