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
package org.eclipse.emf.emfstore.performance.test.scenario;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.bowling.League;
import org.eclipse.emf.emfstore.bowling.Player;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithServer;
import org.eclipse.emf.emfstore.client.test.common.dsl.Delete;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.example.website.SampleAuthor;
import org.eclipse.emf.emfstore.example.website.WebSite;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.server.auth.ESAuthenticationControlType;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Measures the example's web site: how long it takes until open pages show a commit, and how many requests the finished
 * pages answer. The network between the site and the main server can be slow; the one to the readers isn't.
 * <ul>
 * <li>{@code emfstore.perf.elements}: the number of players, and of fans</li>
 * <li>{@code emfstore.perf.changes}: the players that win between two commits</li>
 * <li>{@code emfstore.perf.repetitions}: the commits per scenario</li>
 * <li>{@code emfstore.perf.readers}: the open pages</li>
 * <li>{@code emfstore.perf.intervalMs}: the time between commits</li>
 * </ul>
 */
@SuppressWarnings("nls")
public class WebSitePerformanceTest extends ESTestWithServer {

	private static final long CACHE_BYTES = 100_000_000;
	private static final String USER = "website";
	private static final String PASSWORD = "a secret for tests";
	private static final long TIMEOUT_SECONDS = 60;
	private static final String[] SEARCHES = { "ada", "berg", "costa", "finn", "hugo", "ivanov", "jan", "7" };

	private static String oldPolicy;

	private final int players = Integer.getInteger("emfstore.perf.elements", 1000);
	private final int changes = Integer.getInteger("emfstore.perf.changes", 10);
	private final int commits = Integer.getInteger("emfstore.perf.repetitions", 3);
	private final int readers = Integer.getInteger("emfstore.perf.readers", 100);
	private final long intervalMs = Long.getLong("emfstore.perf.intervalMs", 3000);
	private final Random random = new Random(1);
	private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
	private final ScheduledExecutorService clicks = Executors.newSingleThreadScheduledExecutor();
	private SampleAuthor author;
	private List<String> paths;

	@BeforeClass
	public static void beforeClass() throws Exception {
		startEMFStore();
		// so that the server keeps the password of the site's account
		oldPolicy = ServerConfiguration.getProperties().getProperty(ServerConfiguration.AUTHENTICATION_POLICY);
		storePolicy(ESAuthenticationControlType.model.name());
		ServerUtil.stopServer();
		ServerUtil.startServer();
	}

	@AfterClass
	public static void afterClass() throws IOException {
		storePolicy(oldPolicy);
		stopEMFStore();
	}

	private static void storePolicy(String policy) throws IOException {
		ServerConfiguration.store(Collections.singletonMap(ServerConfiguration.AUTHENTICATION_POLICY, policy));
	}

	@Test
	public void measure() throws Exception {
		final ESUsersession session = server(ServerUtil.defaultPort()).login(ServerUtil.superUser(),
			ServerUtil.superUserPassword());
		Delete.allRemoteProjects(server(ServerUtil.defaultPort()), session);
		author = new SampleAuthor(session, players, new NullProgressMonitor());
		paths = findPaths();
		final ACOrgUnitId user = createUser(session);
		System.out.println(String.format("WEBSITE %d players, %d open pages, a commit with %d changes every %d ms",
			players, readers, changes, intervalMs));
		// warms up everything
		run(null, 0, 0, CACHE_BYTES);
		run("no delay, finished pages kept", 0, 0, CACHE_BYTES);
		run("no delay, finished pages not kept", 0, 0, 0);
		run("25 ms each way, 1 MB/s", 25, 1024 * 1024, CACHE_BYTES);
		run("100 ms each way, 128 KB/s", 100, 128 * 1024, CACHE_BYTES);
		clicks.shutdown();
		ServerUtil.deleteUser(sessionOf(session), user);
	}

	/*
	 * The site has its own account, which may only read. The server gives all logins of one account the same session, and
	 * the client has one connection for each. With the author's account, the site would use the author's fast connection.
	 */
	private ACOrgUnitId createUser(ESUsersession session) throws ESException {
		final ACOrgUnitId user = ServerUtil.createUser(session, USER);
		ServerUtil.changeUser(session, user, USER, PASSWORD);
		ESWorkspaceProviderImpl.getInstance().getAdminConnectionManager().addParticipant(sessionOf(session),
			ESLocalProjectImpl.class.cast(author.getProject()).toInternalAPI().getProjectId(), user, Roles.reader());
		return user;
	}

	private static SessionId sessionOf(ESUsersession session) {
		return ESUsersessionImpl.class.cast(session).toInternalAPI().getSessionId();
	}

	private static ESServer server(int port) {
		return ESServer.FACTORY.createServer(ServerUtil.localhost(), port,
			"emfstore test certificate (do not use in production!)");
	}

	/* of leagues and players */
	private List<String> findPaths() {
		final List<String> result = new ArrayList<String>();
		for (final Player player : author.getPlayers()) {
			result.add("/players/" + author.getProject().getModelElementId(player).getId());
		}
		for (final League league : author.getProject().getAllModelElementsByClass(League.class)) {
			result.add("/leagues/" + author.getProject().getModelElementId(league).getId());
		}
		return result;
	}

	/* 40% home, 25% leagues, 25% players, 10% searches */
	private String anyPath() {
		final int kind = random.nextInt(100);
		if (kind < 40) {
			return "/";
		}
		if (kind < 65) {
			return paths.get(players + random.nextInt(paths.size() - players));
		}
		if (kind < 90) {
			return paths.get(random.nextInt(players));
		}
		return "/search?q=" + SEARCHES[random.nextInt(SEARCHES.length)];
	}

	private void run(String name, long delay, long bandwidth, long cacheBytes) throws Exception {
		try (LatencyProxy network = new LatencyProxy(ServerUtil.localhost(), ServerUtil.defaultPort(), delay, bandwidth);
			WebSite site = new WebSite(server(network.getPort()), author.getProject().getGlobalProjectId().getId(),
				USER, PASSWORD, null, new InetSocketAddress("localhost", 0),
				cacheBytes)) {
			final Statistics statistics = new Statistics();
			final List<Reader> all = new ArrayList<Reader>();
			for (int i = 0; i < readers; i++) {
				final Reader reader = new Reader(site.getPort(), anyPath(), statistics);
				reader.open();
				all.add(reader);
			}
			final int first = site.getReplica().getVersion().getIdentifier();
			awaitAll(all, first);
			final long hits = site.getViews().getHits();
			final long misses = site.getViews().getMisses();
			final long cpu = cpuTime();
			final LatencyProxy.Traffic traffic = network.snapshot();
			statistics.clear();
			for (int i = 0; i < commits; i++) {
				final long begin = System.nanoTime();
				click(all);
				author.win(changes);
				author.changeFans(changes);
				final int version = author.getProject().commit(new NullProgressMonitor()).getIdentifier();
				final long committed = System.nanoTime();
				awaitAll(all, version);
				for (final Reader reader : all) {
					statistics.shown.add(reader.shownAt - committed);
				}
				final long rest = intervalMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
				if (rest > 0) {
					Thread.sleep(rest);
				}
			}
			assertEquals(0, statistics.failures.get());
			final long answered = site.getViews().getHits() - hits;
			final long computed = site.getViews().getMisses() - misses;
			assertTrue(answered + computed > 0);
			if (name != null) {
				final LatencyProxy.Traffic used = network.snapshot().minus(traffic);
				System.out.println(String.format("WEBSITE %s:%n"
					+ "WEBSITE   from the commit until a page shows it: median %.0f ms, 95%% %.0f ms, last %.0f ms%n"
					+ "WEBSITE   answer to a request: median %.1f ms, 95%% %.1f ms%n"
					+ "WEBSITE   %d requests, %.1f%% answered with a finished page, %.1f%% not modified, %d pages computed%n"
					+ "WEBSITE   CPU time per commit, of server, site and readers together: %.0f ms%n"
					+ "WEBSITE   received from the main server per commit: %.1f KB, pages kept: %.1f MB",
					name, millis(statistics.shown, 0.5), millis(statistics.shown, 0.95), millis(statistics.shown, 1),
					millis(statistics.answers, 0.5), millis(statistics.answers, 0.95), answered + computed,
					100.0 * answered / (answered + computed), 100.0 * statistics.notModified.get() / statistics.answers.size(),
					computed, (cpuTime() - cpu) / 1e6 / commits, used.getBytesDown() / 1024.0 / commits,
					site.getViews().getBytes() / 1e6));
			}
		}
	}

	/* a fifth of the readers go to another page, at any time before the next commit */
	private void click(List<Reader> all) {
		for (final Reader reader : all) {
			if (random.nextInt(5) == 0) {
				final String path = anyPath();
				clicks.schedule(() -> reader.show(path), random.nextInt((int) intervalMs), TimeUnit.MILLISECONDS);
			}
		}
	}

	private static void awaitAll(List<Reader> all, int version) throws InterruptedException {
		final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
		for (final Reader reader : all) {
			while (reader.shown < version) {
				assertTrue("Not in time", System.nanoTime() < end);
				Thread.sleep(1);
			}
		}
	}

	private static double millis(Queue<Long> times, double part) {
		final List<Long> sorted = new ArrayList<Long>(times);
		Collections.sort(sorted);
		return sorted.get(Math.min(sorted.size() - 1, (int) (sorted.size() * part))) / 1e6;
	}

	private static long cpuTime() {
		return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean())
			.getProcessCpuTime();
	}

	private static final class Statistics {
		private final Queue<Long> shown = new ConcurrentLinkedQueue<Long>();
		private final Queue<Long> answers = new ConcurrentLinkedQueue<Long>();
		private final AtomicLong notModified = new AtomicLong();
		private final AtomicInteger failures = new AtomicInteger();

		void clear() {
			shown.clear();
			answers.clear();
			notModified.set(0);
		}
	}

	/** A browser with one page of the site. Does what site.js does. */
	private final class Reader implements Flow.Subscriber<String> {

		private final String site;
		private final Statistics statistics;
		private String path;
		private String tag;
		private int wanted = -1;
		private boolean loading;
		/** The version that the page shows, and since when. */
		private volatile int shown = -1;
		private volatile long shownAt;

		Reader(int port, String path, Statistics statistics) {
			site = "http://localhost:" + port;
			this.path = path;
			this.statistics = statistics;
		}

		void open() {
			client.sendAsync(HttpRequest.newBuilder(URI.create(site + "/events")).build(),
				BodyHandlers.fromLineSubscriber(this));
		}

		synchronized void show(String newPath) {
			path = newPath;
			tag = null;
			load();
		}

		private synchronized void load() {
			if (loading) {
				return;
			}
			loading = true;
			final String asked = path;
			final int askedVersion = wanted;
			final HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(site + path));
			if (tag != null) {
				request.header("If-None-Match", tag);
			}
			final long start = System.nanoTime();
			client.sendAsync(request.build(), BodyHandlers.ofByteArray()).whenComplete((answer, failure) -> {
				if (failure != null || answer.statusCode() != 200 && answer.statusCode() != 304) {
					statistics.failures.incrementAndGet();
					return;
				}
				finished(answer, start, asked, askedVersion);
			});
		}

		private synchronized void finished(HttpResponse<byte[]> answer, long start, String asked, int askedVersion) {
			final long now = System.nanoTime();
			statistics.answers.add(now - start);
			if (answer.statusCode() == 304) {
				statistics.notModified.incrementAndGet();
			}
			loading = false;
			final int version = Integer.parseInt(answer.headers().firstValue("x-model-version").get());
			if (version > shown) {
				shownAt = now;
				shown = version;
			}
			if (asked.equals(path)) {
				tag = answer.headers().firstValue("etag").get();
			}
			if (!asked.equals(path) || wanted > askedVersion) {
				load();
			}
		}

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			subscription.request(Long.MAX_VALUE);
		}

		@Override
		public synchronized void onNext(String line) {
			final String field = "\"version\": ";
			final int start = line.indexOf(field);
			if (start >= 0) {
				final int version = Integer.parseInt(line.substring(start + field.length(), line.indexOf(',', start)));
				if (version != wanted) {
					wanted = version;
					load();
				}
			}
		}

		@Override
		public void onError(Throwable failure) {
			// the site was closed
		}

		@Override
		public void onComplete() {
			// the site was closed
		}
	}
}
