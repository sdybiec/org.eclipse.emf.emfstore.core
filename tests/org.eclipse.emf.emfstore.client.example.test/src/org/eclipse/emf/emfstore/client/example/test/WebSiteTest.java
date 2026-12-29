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
package org.eclipse.emf.emfstore.client.example.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.bowling.Player;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithServer;
import org.eclipse.emf.emfstore.client.test.common.dsl.Delete;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.example.website.SampleAuthor;
import org.eclipse.emf.emfstore.example.website.WebSite;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Reads the example's web site as a browser would, while an author changes the project on the main server.
 */
@SuppressWarnings("nls")
public class WebSiteTest extends ESTestWithServer {

	private static final int PLAYERS = 120;
	private static final long CACHE_BYTES = 10_000_000;
	private static final long TIMEOUT_SECONDS = 20;
	private static final int OK = 200;
	private static final int NOT_MODIFIED = 304;

	private static ConnectionManager oldConnection;
	private static AdminConnectionManager oldAdminConnection;

	@Rule
	public final TemporaryFolder temporary = new TemporaryFolder();

	private final HttpClient client = HttpClient.newHttpClient();
	private ESServer server;
	private SampleAuthor author;
	private File folder;
	private WebSite site;

	@BeforeClass
	public static void beforeClass() {
		// other tests call the server directly, which has no events
		oldConnection = ESWorkspaceProviderImpl.getInstance().getConnectionManager();
		oldAdminConnection = ESWorkspaceProviderImpl.getInstance().getAdminConnectionManager();
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(new HttpConnectionManager());
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(new HttpAdminConnectionManager());
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(oldConnection);
		ESWorkspaceProviderImpl.getInstance().setAdminConnectionManager(oldAdminConnection);
	}

	@Before
	public void openSite() throws Exception {
		server = ESServer.FACTORY.createServer(ServerUtil.localhost(), ServerUtil.defaultPort(),
			"emfstore test certificate (do not use in production!)");
		final ESUsersession session = server.login(ServerUtil.superUser(), ServerUtil.superUserPassword());
		Delete.allRemoteProjects(server, session);
		author = new SampleAuthor(session, PLAYERS, new NullProgressMonitor());
		folder = temporary.newFolder();
		site = open();
	}

	@After
	public void closeSite() {
		site.close();
	}

	private WebSite open() throws Exception {
		final WebSite result = new WebSite(server, author.getProject().getGlobalProjectId().getId(), ServerUtil.superUser(),
			ServerUtil.superUserPassword(), folder, new InetSocketAddress("localhost", 0), CACHE_BYTES);
		// computes each page again and compares
		result.getViews().setCheckResults(true);
		return result;
	}

	private HttpResponse<String> get(String path, String... headers) throws Exception {
		final HttpRequest.Builder request = HttpRequest.newBuilder(uri(path));
		if (headers.length > 0) {
			request.headers(headers);
		}
		return client.send(request.build(), BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + site.getPort() + path);
	}

	private String pathOf(Player player) {
		return "/players/" + author.getProject().getModelElementId(player).getId();
	}

	private void commit() throws ESException {
		final int version = author.getProject().commit(new NullProgressMonitor()).getIdentifier();
		await("version " + version, () -> site.getReplica().getVersion().getIdentifier() == version);
	}

	private static void await(String what, Callable<Boolean> condition) {
		final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
		try {
			while (!condition.call()) {
				assertTrue("Not in time: " + what, System.nanoTime() < end);
				Thread.sleep(10);
			}
		} catch (final Exception ex) {
			throw new IllegalStateException(what, ex);
		}
	}

	private static String etag(HttpResponse<String> page) {
		return page.headers().firstValue("etag").get();
	}

	@Test
	public void theLinksLeadFromTheLeaguesToTheFans() throws Exception {
		final String home = get("/").body();
		assertTrue(home, home.contains(">League 1</a></td><td class=\"number\">50</td>"));
		assertTrue(home, home.contains(">League 3</a></td><td class=\"number\">20</td>"));
		final Matcher league = Pattern.compile("/leagues/[^\"]+").matcher(home);
		assertTrue(league.find());
		final Matcher player = Pattern.compile("/players/[^\"]+").matcher(get(league.group()).body());
		assertTrue(player.find());
		final String page = get(player.group()).body();
		assertTrue(page, page.contains("<td>Fans</td>"));
		assertEquals(OK, get("/site.js").statusCode());
		assertEquals(OK, get("/site.css").statusCode());
	}

	@Test
	public void textFromTheModelAndTheReaderIsShownAsText() throws Exception {
		final Player player = author.getPlayers().get(0);
		RunESCommand.run(() -> {
			player.setName("<script>alert('x')</script> & \"Co\"");
			return null;
		});
		commit();
		final String page = get(pathOf(player)).body();
		assertTrue(page, page.contains("<h1>&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; &quot;Co&quot;</h1>"));
		final String search = get("/search?q=%3Cscript%3E%22").body();
		assertFalse(search, search.contains("<script>\""));
		assertTrue(search, search.contains("0 players with \"&lt;script&gt;&quot;\""));
		assertTrue(get("/search?q=ALERT").body().contains("1 players"));
	}

	@Test
	public void onlyExistingPagesCanBeRead() throws Exception {
		for (final String path : new String[] { "/players/unknown", "/leagues/", "/unknown", pathOf(author.getPlayers().get(0))
			.replace("players", "leagues") }) {
			final HttpResponse<String> answer = get(path);
			assertEquals(path, 404, answer.statusCode());
			assertTrue(answer.body(), answer.body().contains("doesn't exist"));
		}
		assertEquals(405, client.send(HttpRequest.newBuilder(uri("/")).POST(HttpRequest.BodyPublishers.noBody()).build(),
			BodyHandlers.ofString()).statusCode());
	}

	@Test
	public void anOpenPageHearsOfACommitAndLoadsOnlyWhatChanged() throws Exception {
		final Player winner = author.getPlayers().get(0);
		final Player other = author.getPlayers().get(PLAYERS - 1);
		final HttpResponse<String> before = get(pathOf(winner));
		final HttpResponse<String> unchanged = get(pathOf(other));
		try (Socket socket = new Socket("localhost", site.getPort());
			BufferedReader events = new BufferedReader(
				new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
			socket.setSoTimeout((int) TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
			socket.getOutputStream().write("GET /events HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.UTF_8));
			assertTrue(next(events).contains("\"current\": true"));
			assertEquals(1, site.getOpenPages());

			RunESCommand.run(() -> {
				winner.setNumberOfVictories(4711);
				return null;
			});
			final int version = author.getProject().commit(new NullProgressMonitor()).getIdentifier();
			String event = next(events);
			while (!event.contains("\"version\": " + version + ',')) {
				event = next(events);
			}
			final HttpResponse<String> after = get(pathOf(winner), "If-None-Match", etag(before));
			assertEquals(OK, after.statusCode());
			assertNotEquals(etag(before), etag(after));
			assertTrue(after.body(), after.body().contains("4711"));
			assertEquals(String.valueOf(version), after.headers().firstValue("x-model-version").get());
			final HttpResponse<String> same = get(pathOf(other), "If-None-Match", etag(unchanged));
			assertEquals(NOT_MODIFIED, same.statusCode());
			assertEquals("", same.body());
		}
		// the server notices with the next event that the page was closed
		await("the page is forgotten", () -> {
			author.win(1);
			commit();
			return site.getOpenPages() == 0;
		});
	}

	private static String next(BufferedReader events) throws Exception {
		String line = events.readLine();
		while (!line.startsWith("data: ")) {
			line = events.readLine();
		}
		return line;
	}

	@Test
	public void aFinishedPageAnswersUntilItsClassesChange() throws Exception {
		get("/");
		get("/");
		assertEquals(1, site.getViews().getMisses());
		assertEquals(1, site.getViews().getHits());
		author.changeFans(3);
		commit();
		get("/");
		assertEquals("The home page doesn't show fans", 1, site.getViews().getMisses());
		author.win(1);
		commit();
		get("/");
		assertEquals(2, site.getViews().getMisses());
	}

	@Test
	public void theSiteRunsAndStartsWithoutTheMainServer() throws Exception {
		author.win(1);
		commit();
		final String home = get("/").body();
		ServerUtil.stopServer();
		try {
			assertEquals(home, get("/").body());
			site.close();
			site = open();
			assertEquals(home, get("/").body());
		} finally {
			ServerUtil.startServer();
		}
		RunESCommand.run(() -> {
			author.getPlayers().get(0).setNumberOfVictories(4711);
			return null;
		});
		commit();
		final String after = get("/").body();
		assertTrue(after, after.contains("4711"));
	}

	@Test
	public void closingTheSiteEndsTheOpenPages() throws Exception {
		try (Socket socket = new Socket("localhost", site.getPort());
			BufferedReader events = new BufferedReader(
				new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
			socket.setSoTimeout((int) TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
			socket.getOutputStream().write("GET /events HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.UTF_8));
			next(events);
			site.close();
			String line = events.readLine();
			while (line != null) {
				line = events.readLine();
			}
		}
		site = open();
	}
}
