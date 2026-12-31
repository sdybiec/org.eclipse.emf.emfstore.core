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
import java.util.List;
import java.util.Map;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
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

		org.eclipse.emf.emfstore.client.util.RunESCommand.run(new java.util.concurrent.Callable<Void>() {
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
}
