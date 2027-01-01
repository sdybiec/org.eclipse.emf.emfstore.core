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
package org.eclipse.emf.emfstore.server.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.admin.ServerCalls;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLease;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests the interface for web clients: who may read what, and what the answers say.
 */
public class WebInterfaceTest extends AbstractAdministrationTest {

	private static final String SITE = "https://models.example.com";

	private HttpClient http;
	private String session;

	@Override
	@Before
	public void before() throws Exception {
		System.setProperty(ServerConfiguration.WEB_PORT, "0");
		System.setProperty(ServerConfiguration.WEB_ORIGINS, "https://other.example.com, " + SITE);
		super.before();
		connect();
	}

	@Override
	@After
	public void after() throws Exception {
		System.clearProperty(ServerConfiguration.WEB_PORT);
		System.clearProperty(ServerConfiguration.WEB_ORIGINS);
		super.after();
	}

	private void connect() throws Exception {
		final KeyStore trusted = KeyStore.getInstance("PKCS12");
		trusted.load(null, null);
		trusted.setCertificateEntry("server", ServerKeyStoreManager.getInstance().getServerCertificate());
		final TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		factory.init(trusted);
		final SSLContext context = SSLContext.getInstance("TLS");
		context.init(null, factory.getTrustManagers(), null);
		http = HttpClient.newBuilder().sslContext(context).build();
	}

	private HttpRequest.Builder request(String path) {
		final HttpRequest.Builder result = HttpRequest.newBuilder(URI.create(
			"https://localhost:" + EMFStoreController.getInstance().getWebServer().getPort() + "/web/v1/" + path));
		return session == null ? result : result.header("Authorization", "Bearer " + session);
	}

	private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private int status(String path) throws Exception {
		return send(request(path)).statusCode();
	}

	private Object get(String path) throws Exception {
		final HttpResponse<String> answer = send(request(path));
		assertEquals(answer.body(), 200, answer.statusCode());
		return Json.parse(answer.body());
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> getObject(String path) throws Exception {
		return (Map<String, Object>) get(path);
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> elements(Map<String, Object> state) {
		return (List<Map<String, Object>>) state.get("elements");
	}

	private HttpResponse<String> logIn(String user, String password) throws Exception {
		final HttpResponse<String> answer = send(request("login").header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(Json.write(Json.object("user", user, "password", password)))));
		session = answer.statusCode() == 200 ? (String) Json.parseObject(answer.body()).get("session") : null;
		return answer;
	}

	private void logInAsSuperUser() throws Exception {
		assertEquals(200, logIn(ServerUtil.superUser(),
			Files.readString(passwordFile().toPath(), StandardCharsets.US_ASCII).trim()).statusCode());
	}

	private static String changesSince(Map<String, Object> state) {
		return "changes?since=" + state.get("version") + "&checksum=" + state.get("checksum");
	}

	/** Nothing listens unless the port is set. */
	@Test
	public void theInterfaceIsOffByDefault() throws Exception {
		System.clearProperty(ServerConfiguration.WEB_PORT);
		restartWith("unused", "x");
		assertNull(EMFStoreController.getInstance().getWebServer());
	}

	/** Only a login gives access, and it takes the right password. */
	@Test
	public void readingNeedsALogin() throws Exception {
		final String project = "projects/" + projectId(share("secret")).getId();
		for (final String path : List.of("projects", project + "/model", project + "/metamodel", project + "/events",
			project + "/changes?since=0&checksum=0")) {
			assertEquals(path, 401, status(path));
		}
		session = "made-up";
		assertEquals(401, status("projects"));
		session = null;
		final HttpResponse<String> refused = logIn(ServerUtil.superUser(), "wrong");
		assertEquals(401, refused.statusCode());
		assertFalse(refused.body(), refused.body().contains("Exception"));
		// longer than what the server's key can encrypt
		assertEquals(401, logIn(ServerUtil.superUser(), "x".repeat(5000)).statusCode());
		assertEquals(413, logIn(ServerUtil.superUser(), "x".repeat(100000)).statusCode());
		assertEquals(415, send(request("login").POST(HttpRequest.BodyPublishers.ofString("{}"))).statusCode());
		assertEquals(405, status("login"));
		logInAsSuperUser();
		assertEquals(1, ((List<?>) get("projects")).size());
		assertEquals(404, status("nothing"));
		assertEquals(405, send(request("projects").DELETE()).statusCode());
	}

	/** A client learns why a large request is refused, even if the server could tell before reading it. */
	@Test
	public void aRefusedRequestGetsItsReason() throws Exception {
		final String commits = "projects/" + projectId(share("refused")).getId() + "/commits";
		final String large = "x".repeat(3000000);
		session = "ended";
		for (final HttpClient.Version version : HttpClient.Version.values()) {
			if (version.ordinal() > HttpClient.Version.HTTP_2.ordinal()) {
				continue; // later Java versions know HTTP/3
			}
			for (int i = 0; i < 20; i++) {
				assertEquals(401, send(request(commits).version(version).header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(large))).statusCode());
				assertEquals(413, send(request("login").version(version).header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(large))).statusCode());
			}
		}
	}

	/** Users see the projects they may read, and lose access with their account. */
	@Test
	public void rightsAreThoseOfTheDesktop() throws Exception {
		createAlice();
		connect();
		final ESLocalProject project = share("hers");
		final String path = "projects/" + projectId(project).getId();
		assertEquals(200, logIn("alice", PASSWORD).statusCode());
		assertEquals(List.of(), get("projects"));
		for (final String what : List.of("/model", "/metamodel", "/events", "/changes?since=0&checksum=0")) {
			assertEquals(what, 403, status(path + what));
		}
		cli("user-role", "alice", "reader", projectId(project).getId());
		assertEquals(1, ((List<?>) get("projects")).size());
		assertEquals(200, status(path + "/model"));
		cli("user-disable", "alice");
		assertEquals(401, status(path + "/model"));
	}

	/** A browser needs one connection only, however many projects it follows. Without HTTP/2 it still gets its answers. */
	@Test
	public void followedProjectsShareAConnection() throws Exception {
		final String events = "projects/" + projectId(share("followed")).getId() + "/events";
		logInAsSuperUser();
		final List<InputStream> open = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			final HttpResponse<InputStream> answer = http.send(request(events).build(),
				HttpResponse.BodyHandlers.ofInputStream());
			assertEquals(200, answer.statusCode());
			assertEquals(HttpClient.Version.HTTP_2, answer.version());
			open.add(answer.body());
		}
		assertEquals(200, status("projects"));
		for (final InputStream each : open) {
			each.close();
		}
		final HttpResponse<String> old = send(request("projects").version(HttpClient.Version.HTTP_1_1));
		assertEquals(200, old.statusCode());
		assertEquals(HttpClient.Version.HTTP_1_1, old.version());
	}

	/** Only pages of the configured sites get to read answers. */
	@Test
	public void onlyConfiguredSitesMayUseIt() throws Exception {
		final HttpResponse<String> asked = send(request("projects").header("Origin", SITE)
			.method("OPTIONS", HttpRequest.BodyPublishers.noBody()));
		assertEquals(204, asked.statusCode());
		assertEquals(SITE, asked.headers().firstValue("Access-Control-Allow-Origin").get());
		assertTrue(asked.headers().firstValue("Access-Control-Allow-Headers").get().contains("Authorization"));
		// also with an error, which a page couldn't read otherwise
		assertEquals(SITE, send(request("projects").header("Origin", SITE)).headers()
			.firstValue("Access-Control-Allow-Origin").get());
		assertFalse(send(request("projects").header("Origin", "https://evil.example.com")).headers()
			.firstValue("Access-Control-Allow-Origin").isPresent());
	}

	/** The changes name what is new, changed and gone. */
	@Test
	public void changesNameTheElements() throws Exception {
		final ESLocalProject project = share("versions");
		final TestElement one = Create.testElement("one");
		final TestElement two = Create.testElement("two");
		final TestElement child = Create.testElement("child");
		Add.toProject(project, one);
		Add.toProject(project, two);
		Add.toContainedElements(one, child);
		project.commit(new NullProgressMonitor());
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> first = getObject(path + "model");
		assertEquals(3, elements(first).size());
		assertEquals(1L, ((Number) first.get("version")).longValue());
		assertEquals(List.of("http://eclipse.org/emf/emfstore/test/model"), first.get("packages"));
		assertEquals(List.of(), getObject(path + changesSince(first)).get("elements"));

		final String childId = project.getModelElementId(child).getId();
		Add.toContainedElements(two, child);
		project.commit(new NullProgressMonitor());
		final Map<String, Object> second = getObject(path + changesSince(first));
		assertEquals(List.of(), second.get("deleted"));
		final Map<String, Object> container = elements(second).stream()
			.filter(each -> each.get("id").equals(project.getModelElementId(two).getId())).findFirst().get();
		assertEquals("http://eclipse.org/emf/emfstore/test/model#//TestElement", container.get("class"));
		assertEquals(Boolean.TRUE, container.get("root"));
		assertEquals(Map.of("name", "two", "containedElements", List.of(childId)), container.get("values"));

		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				org.eclipse.emf.ecore.util.EcoreUtil.delete(child, true);
				return null;
			}
		});
		project.commit(new NullProgressMonitor());
		assertEquals(List.of(childId), getObject(path + changesSince(second)).get("deleted"));
	}

	/** A copy that can't be brought up to date is told so, instead of getting changes that don't fit it. */
	@Test
	public void aCopyTheServerCannotUpdateHasToLoadAgain() throws Exception {
		final ESLocalProject project = share("trimmed");
		commitElement(project);
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> old = getObject(path + "model");
		commitElement(project);
		assertEquals(410, status(path + "changes?since=1&checksum=42"));
		assertEquals(410, status(path + "changes?since=7&checksum=42"));
		assertEquals(400, status(path + "changes?since=x"));
		assertEquals(200, status(path + changesSince(old)));
		for (int version = 0; version < 3; version++) {
			commitElement(project);
		}
		trim("--keep-versions", "1", "--force", "--yes");
		assertEquals(410, status(path + changesSince(old)));
		assertEquals(5, elements(getObject(path + "model")).size());
	}

	/** The events are those that desktop clients get. */
	@Test
	public void eventsTellAboutVersions() throws Exception {
		final ESLocalProject project = share("news");
		logInAsSuperUser();
		final HttpResponse<InputStream> answer = http.send(
			request("projects/" + projectId(project).getId() + "/events").header("Origin", SITE).build(),
			HttpResponse.BodyHandlers.ofInputStream());
		assertEquals(200, answer.statusCode());
		assertEquals(SITE, answer.headers().firstValue("Access-Control-Allow-Origin").get());
		commitElement(project);
		try (BufferedReader lines = new BufferedReader(
			new InputStreamReader(answer.body(), StandardCharsets.UTF_8))) {
			String line = lines.readLine();
			while (!line.startsWith("event")) {
				line = lines.readLine();
			}
			assertEquals("event: version", line);
			assertTrue(lines.readLine().startsWith("data: version=1&"));
		}
	}

	// ---- edits

	private static final String TEST_ELEMENT = "http://eclipse.org/emf/emfstore/test/model#//TestElement";

	private static Map<String, Object> element(String id, boolean isRoot, Map<String, Object> values) {
		final Map<String, Object> result = new java.util.HashMap<String, Object>(
			Map.of("id", id, "class", TEST_ELEMENT, "values", values));
		if (isRoot) {
			result.put("root", Boolean.TRUE);
		}
		return result;
	}

	private static Map<String, Object> edits(String id, Map<String, Object> base, List<?> elements,
		List<String> deleted) {
		return new java.util.HashMap<String, Object>(Map.of("id", id, "version", base.get("version"), "checksum",
			base.get("checksum"), "message", "from the web", "elements", elements, "deleted", deleted));
	}

	private HttpResponse<String> post(String path, Object content) throws Exception {
		return send(request(path).header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(Json.write(content))));
	}

	private Map<String, Object> commit(String path, Map<String, Object> edits) throws Exception {
		final HttpResponse<String> answer = post(path + "commits", edits);
		assertEquals(answer.body(), 200, answer.statusCode());
		return Json.parseObject(answer.body());
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> state(Map<String, Object> answer) {
		return (Map<String, Object>) answer.get("state");
	}

	private static long version(Map<String, Object> state) {
		return ((Number) state.get("version")).longValue();
	}

	/** What a web client commits is a version like any other, with its author, for a desktop client. */
	@Test
	public void aDesktopClientGetsWhatAWebClientCommits() throws Exception {
		final ESLocalProject project = share("edited");
		final TestElement one = Create.testElement("one");
		final TestElement two = Create.testElement("two");
		final TestElement child = Create.testElement("child");
		Add.toProject(project, one);
		Add.toProject(project, two);
		Add.toContainedElements(one, child);
		project.commit(new NullProgressMonitor());
		final String oneId = project.getModelElementId(one).getId();
		final String twoId = project.getModelElementId(two).getId();
		final String childId = project.getModelElementId(child).getId();
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		final Map<String, Object> answer = commit(path, edits("commit-0000000001", model, List.of(
			element("_new", false, Map.of("name", "new", "references", List.of(childId))),
			element(twoId, true, Map.of("containedElements", List.of("_new", childId), "strings", List.of("b", "a")))),
			List.of(oneId)));
		assertEquals(List.of(), answer.get("overwritten"));
		assertEquals(2L, version(state(answer)));
		assertEquals(List.of(oneId), state(answer).get("deleted"));

		project.update(new NullProgressMonitor());
		assertEquals(2, project.getBaseVersion().getIdentifier());
		assertEquals(1, project.getModelElements().size());
		assertEquals(List.of("new", "child"), two.getContainedElements().stream().map(TestElement::getName).toList());
		assertEquals("_new", project.getModelElementId(two.getContainedElements().get(0)).getId());
		assertEquals(List.of(child), two.getContainedElements().get(0).getReferences());
		assertEquals(List.of("b", "a"), two.getStrings());
		final org.eclipse.emf.emfstore.server.model.ESHistoryInfo info = project.getHistoryInfos(
			org.eclipse.emf.emfstore.server.model.query.ESHistoryQuery.FACTORY.rangeQuery(project.getBaseVersion(), 1, 0,
				false, false, false, false),
			new NullProgressMonitor()).get(0);
		assertEquals("from the web", info.getLogMessage().getMessage());
		assertEquals(ServerUtil.superUser(), info.getLogMessage().getAuthor());
	}

	/** Edits to different features are kept side by side. Where both changed the same, the web client's edit wins. */
	@Test
	public void editsAreMergedWithWhatOthersCommitted() throws Exception {
		final ESLocalProject project = share("merged");
		final TestElement one = Create.testElement("one");
		Add.toProject(project, one);
		project.commit(new NullProgressMonitor());
		final String id = project.getModelElementId(one).getId();
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				one.setDescription("desktop");
				return null;
			}
		});
		project.commit(new NullProgressMonitor());
		Map<String, Object> answer = commit(path,
			edits("commit-0000000001", model, List.of(element(id, true, Map.of("name", "web"))), List.of()));
		assertEquals(List.of(), answer.get("overwritten"));
		assertEquals(Map.of("name", "web", "description", "desktop"), elements(state(answer)).get(0).get("values"));

		// the client still has the first version
		answer = commit(path,
			edits("commit-0000000002", model, List.of(element(id, true, Map.of("description", "web"))), List.of()));
		assertEquals(List.of(id), answer.get("overwritten"));
		project.update(new NullProgressMonitor());
		assertEquals("web", one.getName());
		assertEquals("web", one.getDescription());
	}

	/** A client can bring in what others committed before it commits, and decide about what both changed. */
	@Test
	public void editsCanBeMergedWithoutStoringThem() throws Exception {
		final ESLocalProject project = share("undecided");
		final TestElement one = Create.testElement("one");
		final TestElement two = Create.testElement("two");
		Add.toProject(project, one);
		Add.toProject(project, two);
		project.commit(new NullProgressMonitor());
		final String oneId = project.getModelElementId(one).getId();
		final String twoId = project.getModelElementId(two).getId();
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				one.setName("desktop");
				two.setDescription("desktop");
				return null;
			}
		});
		project.commit(new NullProgressMonitor());
		final Map<String, Object> request = new LinkedHashMap<String, Object>(edits("unused", model, List.of(
			element(oneId, true, Map.of("name", "web")), element(twoId, true, Map.of("name", "web"))), List.of()));
		request.remove("id");

		request.put("ask", Boolean.TRUE);
		Map<String, Object> answer = merge(path, request);
		assertEquals(List.of(List.of(oneId)), answer.get("conflicts"));
		assertFalse(answer.containsKey("state"));
		@SuppressWarnings("unchecked")
		final Map<String, Object> newest = (Map<String, Object>) answer.get("theirs");
		assertEquals("desktop", values(newest, oneId).get("name"));
		request.put("mine", List.of(oneId));
		answer = merge(path, request);
		assertEquals(List.of(), answer.get("conflicts"));
		assertEquals("web", values(edited(answer), oneId).get("name"));
		request.remove("mine");

		request.put("ask", Boolean.FALSE);
		answer = merge(path, request);
		assertEquals(2L, version(state(answer)));
		assertEquals("desktop", values(state(answer), oneId).get("name"));
		assertEquals("web", values(edited(answer), oneId).get("name"));
		assertEquals(Map.of("name", "web", "description", "desktop"), values(edited(answer), twoId));

		request.put("theirs", List.of(oneId));
		answer = merge(path, request);
		assertEquals(List.of(twoId), elements(edited(answer)).stream().map(WebInterfaceTest::id).toList());
		assertEquals(2L, version(getObject(path + "version")));

		request.put("id", "commit-0000000001");
		request.put("onlyNewest", Boolean.TRUE);
		assertEquals(409, post(path + "commits", request).statusCode());
		assertEquals(2L, version(getObject(path + "version")));
	}

	private Map<String, Object> merge(String path, Map<String, Object> edits) throws Exception {
		final HttpResponse<String> answer = post(path + "merges", edits);
		assertEquals(answer.body(), 200, answer.statusCode());
		return Json.parseObject(answer.body());
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> edited(Map<String, Object> answer) {
		return (Map<String, Object>) answer.get("edits");
	}

	private static Object id(Map<String, Object> element) {
		return element.get("id");
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> values(Map<String, Object> state, String id) {
		return (Map<String, Object>) elements(state).stream().filter(each -> id.equals(id(each))).findFirst().get()
			.get("values");
	}

	/** The server's setting decides whose order a list gets that both users changed. */
	@Test
	public void theOrderOfAListFollowsTheSetting() throws Exception {
		final ESLocalProject project = share("ordered");
		final TestElement one = Create.testElement("one");
		one.getStrings().addAll(List.of("a", "b", "c"));
		Add.toProject(project, one);
		project.commit(new NullProgressMonitor());
		final String id = project.getModelElementId(one).getId();
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				one.getStrings().move(2, 0);
				return null;
			}
		});
		project.commit(new NullProgressMonitor());
		final List<Map<String, Object>> edit = List
			.of(element(id, true, Map.of("strings", List.of("c", "b", "a"))));
		final Map<String, Object> theirs = commit(path, edits("commit-0000000001", model, edit, List.of()));
		assertEquals(Map.of("name", "one", "strings", List.of("b", "c", "a")),
			elements(state(theirs)).get(0).get("values"));
		System.setProperty(ServerConfiguration.WEB_MERGE_ORDER, "mine-first");
		try {
			final Map<String, Object> mine = commit(path, edits("commit-0000000002", model, edit, List.of()));
			assertEquals(Map.of("name", "one", "strings", List.of("c", "b", "a")),
				elements(state(mine)).get(0).get("values"));
		} finally {
			System.clearProperty(ServerConfiguration.WEB_MERGE_ORDER);
		}
	}

	/** A client that didn't get the answer sends its commit again. */
	@Test
	public void aRepeatedCommitIsStoredOnce() throws Exception {
		final ESLocalProject project = share("repeated");
		commitElement(project);
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		final Map<String, Object> edits = edits("commit-0000000001", model,
			List.of(element("_new", true, Map.of("name", "new"))), List.of());
		assertEquals(2L, version(state(commit(path, edits))));
		assertEquals(2L, version(state(commit(path, edits))));
		commitElement(project(project));
		assertEquals(3L, version(state(commit(path, edits))));
		// also when the server was restarted in between
		final String port = String.valueOf(EMFStoreController.getInstance().getWebServer().getPort());
		ServerUtil.stopServer();
		System.setProperty(ServerConfiguration.WEB_PORT, port);
		start();
		logInAsSuperUser();
		assertEquals(3L, version(state(commit(path, edits))));
		assertEquals(3, elements(getObject(path + "model")).size());
		// nothing is stored for edits that change nothing
		final Map<String, Object> now = getObject(path + "model");
		assertEquals(3L, version(state(commit(path, edits("commit-0000000002", now,
			List.of(element("_new", true, Map.of("name", "new"))), List.of())))));
	}

	/** Many clients commit at once. Each gets its turn, and the server merges each commit only once. */
	@Test
	public void commitsWaitForEachOther() throws Exception {
		final int clients = 8;
		final int commits = 5;
		final ESLocalProject project = share("busy");
		commitElement(project);
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		final long[] before = createdVersions();
		final ExecutorService pool = Executors.newFixedThreadPool(clients);
		try {
			final List<Future<?>> all = new ArrayList<>();
			for (int client = 0; client < clients; client++) {
				final String name = "client-" + client;
				all.add(pool.submit(() -> {
					Map<String, Object> copy = model;
					for (int i = 0; i < commits; i++) {
						final String id = '_' + name + '-' + i;
						copy = state(commit(path, edits("commit-00000" + id, copy,
							List.of(element(id, true, Map.of("name", name))), List.of())));
					}
					return null;
				}));
			}
			for (final Future<?> each : all) {
				each.get();
			}
		} finally {
			pool.shutdownNow();
		}
		final Map<String, Object> newest = getObject(path + "model");
		assertEquals(1 + clients * commits, elements(newest).size());
		assertEquals(1 + clients * commits, version(newest));
		final long[] after = createdVersions();
		assertEquals(clients * commits, after[0] - before[0]);
		assertEquals("refused because another one was faster", 0, after[1] - before[1]);
	}

	/** More clients want to commit than the server takes at once. Who is refused can tell that from maintenance. */
	@Test
	public void tooManyCommitsAreNotTakenForMaintenance() throws Exception {
		final int accepted = 25;
		final ESLocalProject project = share("crowded");
		commitElement(project);
		logInAsSuperUser();
		final ProjectId id = projectId(project);
		final String path = "projects/" + id.getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		// as a desktop client does while it syncs, so that all commits wait
		final ProjectLease held = ProjectLease.fromWire(connection().acquireProjectLease(id(admin), id, 1000L));
		final ExecutorService pool = Executors.newFixedThreadPool(accepted + 1);
		try {
			final CompletionService<HttpResponse<String>> all = new ExecutorCompletionService<>(pool);
			for (int client = 0; client <= accepted; client++) {
				final String element = "_crowd-" + client;
				all.submit(() -> post(path + "commits", edits("commit-00000" + element, model,
					List.of(element(element, true, Map.of("name", element))), List.of())));
			}
			final HttpResponse<String> refused = all.take().get();
			assertEquals(refused.body(), 423, refused.statusCode());
			assertTrue(refused.body(), refused.body().contains("Too many others commit"));
			connection().releaseProjectLease(id(admin), id, held.getToken());
			for (int i = 0; i < accepted; i++) {
				final HttpResponse<String> answer = all.take().get();
				assertEquals(answer.body(), 200, answer.statusCode());
			}
		} finally {
			pool.shutdownNow();
		}
		assertEquals(1 + accepted, elements(getObject(path + "model")).size());
	}

	/* how many were asked for, and how many of those failed */
	private static long[] createdVersions() {
		return ServerCalls.getInstance().getCounters().entrySet().stream()
			.filter(each -> each.getKey().endsWith(".createVersion")).findFirst().get().getValue();
	}

	private static ESLocalProject project(ESLocalProject project) throws Exception {
		project.update(new NullProgressMonitor());
		return project;
	}

	/** A client can ask for a merge when it doesn't know whether its last commit was stored. */
	@Test
	public void aMergeKnowsACommitWithoutAnAnswer() throws Exception {
		final ESLocalProject project = share("unanswered");
		final TestElement one = Create.testElement("one");
		Add.toProject(project, one);
		project.commit(new NullProgressMonitor());
		final String id = project.getModelElementId(one).getId();
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> edits = edits("commit-0000000001", getObject(path + "model"),
			List.of(element(id, true, Map.of("name", "web"))), List.of());
		final Map<String, Object> request = new LinkedHashMap<String, Object>(edits);
		request.remove("id");
		request.put("unanswered", edits);
		request.put("ask", Boolean.TRUE);
		// it wasn't stored, and isn't now
		assertEquals("web", values(edited(merge(path, request)), id).get("name"));
		assertEquals(1L, version(getObject(path + "version")));
		commit(path, edits);
		project(project);
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				one.setName("desktop");
				return null;
			}
		});
		project.commit(new NullProgressMonitor());
		// it was stored, so that somebody changed the name after the client, and not at the same time
		final Map<String, Object> answer = merge(path, request);
		assertEquals(List.of(), answer.get("conflicts"));
		assertEquals(List.of(), elements(edited(answer)));
		assertEquals("desktop", values(state(answer), id).get("name"));
	}

	/** Edits made with another version of the model are told apart from wrong ones, because nothing is wrong with them. */
	@Test
	public void editsOfAnotherModelAreRefused() throws Exception {
		final ESLocalProject project = share("upgraded");
		final TestElement one = Create.testElement("one");
		Add.toProject(project, one);
		project.commit(new NullProgressMonitor());
		final String id = project.getModelElementId(one).getId();
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		for (final String each : List.of(id, "_new")) {
			final Map<String, Object> old = element(each, true, Map.of("name", "web"));
			old.put("class", TEST_ELEMENT.replace("#//", "/0#//"));
			final Map<String, Object> edits = edits("commit-0000000001", model, List.of(old), List.of());
			assertEquals(422, post(path + "commits", edits).statusCode());
			assertEquals(422, post(path + "merges", edits).statusCode());
		}
	}

	/** Reading isn't enough for a commit. */
	@Test
	public void onlyWritersCommit() throws Exception {
		createAlice();
		connect();
		final ESLocalProject project = share("read only");
		commitElement(project);
		final String path = "projects/" + projectId(project).getId() + '/';
		logInAsSuperUser();
		final Map<String, Object> edits = edits("commit-0000000001", getObject(path + "model"),
			List.of(element("_new", true, Map.of())), List.of());
		session = null;
		assertEquals(401, post(path + "commits", edits).statusCode());
		assertEquals(200, logIn("alice", PASSWORD).statusCode());
		assertEquals(403, post(path + "commits", edits).statusCode());
		cli("user-role", "alice", "reader", projectId(project).getId());
		assertEquals(403, post(path + "commits", edits).statusCode());
		cli("user-role", "alice", "writer", projectId(project).getId());
		assertEquals(200, post(path + "commits", edits).statusCode());
	}

	/** Whatever a client sends, only sound versions are stored. */
	@Test
	public void editsThatDoNotFitTheModelAreRefused() throws Exception {
		final ESLocalProject project = share("strict");
		final TestElement one = Create.testElement("one");
		final TestElement child = Create.testElement("child");
		Add.toProject(project, one);
		Add.toContainedElements(one, child);
		project.commit(new NullProgressMonitor());
		final String a = project.getModelElementId(one).getId();
		final String b = project.getModelElementId(child).getId();
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		final Map<String, Object> unknownClass = element("_new", true, Map.of());
		unknownClass.put("class", "http://eclipse.org/emf/emfstore/test/model#//Nothing");
		final Map<String, List<?>> wrong = new java.util.LinkedHashMap<String, List<?>>();
		wrong.put("no feature nothing", List.of(element(a, true, Map.of("nothing", "x"))));
		wrong.put("no elements of the class", List.of(unknownClass));
		wrong.put("which doesn't exist", List.of(element(a, true, Map.of("reference", "_missing"))));
		wrong.put("is named twice", List.of(element(a, true, Map.of()), element(a, true, Map.of())));
		wrong.put("contain each other", List.of(element(a, false, Map.of()),
			element(b, false, Map.of("containedElements", List.of(a)))));
		wrong.put("is in two places", List.of(element("_new", true, Map.of("containedElements2", List.of(b)))));
		wrong.put("has no place", List.of(element("_new", false, Map.of())));
		wrong.put("is not allowed", List.of(element("<new>", true, Map.of())));
		wrong.put("holds a value twice", List.of(element(a, true, Map.of("references", List.of(b, b)))));
		wrong.put("outside the project", List.of(element(a, true,
			Map.of("reference", Map.of("href", "file:/etc/passwd#/", "class", TEST_ELEMENT)))));
		wrong.put("text for", List.of(element(a, true, Map.of("name", 7))));
		wrong.put("A list is missing", List.of(element(a, true, Map.of("strings", "x"))));
		for (final Map.Entry<String, List<?>> each : wrong.entrySet()) {
			final HttpResponse<String> answer = post(path + "commits",
				edits("commit-0000000001", model, each.getValue(), List.of()));
			assertEquals(each.getKey() + ": " + answer.body(), 400, answer.statusCode());
			assertTrue(each.getKey() + ": " + answer.body(), answer.body().contains(each.getKey()));
		}
		// a child of a deleted element isn't left without a place
		assertEquals(400, post(path + "commits", edits("commit-0000000001", model, List.of(), List.of(a))).statusCode());
		assertEquals(400, post(path + "commits", edits("short", model, List.of(), List.of())).statusCode());
		assertEquals(400, post(path + "commits", Map.of()).statusCode());
		final Map<String, Object> stale = edits("commit-0000000001", model, List.of(), List.of(a, b));
		stale.put("checksum", "42");
		assertEquals(410, post(path + "commits", stale).statusCode());
		assertEquals(405, status(path + "commits"));
		assertEquals(1L, version(getObject(path + "model")));
	}

	/** The elements a client edited come back as they are, though nobody else changed them. */
	@Test
	public void editsCanBeGivenUp() throws Exception {
		final ESLocalProject project = share("discarded");
		final TestElement one = Create.testElement("one");
		Add.toProject(project, one);
		project.commit(new NullProgressMonitor());
		final String id = project.getModelElementId(one).getId();
		logInAsSuperUser();
		final String path = "projects/" + projectId(project).getId() + '/';
		final Map<String, Object> model = getObject(path + "model");
		final HttpResponse<String> answer = post(path + "changes",
			Map.of("version", model.get("version"), "checksum", model.get("checksum"), "elements", List.of(id, "_new")));
		assertEquals(answer.body(), 200, answer.statusCode());
		final Map<String, Object> state = Json.parseObject(answer.body());
		assertEquals(Map.of("name", "one"), elements(state).get(0).get("values"));
		assertEquals(List.of("_new"), state.get("deleted"));
	}
}
