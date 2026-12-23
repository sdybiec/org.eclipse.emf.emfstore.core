/*
 * Copyright (c) 2026 Contributors to this EMFStore fork.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package com.humanfactor.emf.bindery.benchmark.tests;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.eclipse.emf.common.util.Monitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.internal.client.model.AdminBroker;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.Usersession;
import org.eclipse.emf.emfstore.internal.client.model.impl.WorkspaceBase;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.RolesPackage;
import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;

import com.humanfactor.emf.bindery.core.EDocument;
import com.humanfactor.emf.bindery.core.EDocument.UnsavedChanges;
import com.humanfactor.emf.bindery.core.EDocumentConflict;
import com.humanfactor.emf.bindery.core.EDocumentCredentialProvider;
import com.humanfactor.emf.bindery.core.EDocumentEngine;
import com.humanfactor.emf.bindery.core.EDocumentEngines;
import com.humanfactor.emf.bindery.core.EDocumentError;
import com.humanfactor.emf.bindery.core.EDocumentException;
import com.humanfactor.emf.bindery.engine.emfstore.EmfStoreDocument;
import com.humanfactor.emf.bindery.engine.emfstore.EmfStoreDocumentEngine;
import com.humanfactor.emf.bindery.engine.vellum.VellumDocument;
import com.humanfactor.emf.bindery.engine.vellum.VellumDocumentEngine;
import com.humanfactor.emf.bindery.examples.library.Library;
import com.humanfactor.emf.repository.api.LockUnavailableException;
import com.humanfactor.emf.repository.client.SyncOutcomeException;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

/**
 * One user: a Bindery engine and its local workspace, in a process of its own. Reads commands from standard input and
 * answers each with one line, with the time, allocation and CPU time it took. Apart from {@link #connect} and
 * {@link Actions}, which name the engine's types, nothing here depends on the store.
 */
public final class Client implements IApplication {

	/** The actions Bindery's engines share without a common type for them. */
	private interface Actions {
		void run(Map<String, ?> options, Monitor monitor) throws EDocumentException;
	}

	/** Reads counters of the JVM that are not part of the standard Java API. */
	private static long counter(String type, Object bean, String method) throws ReflectiveOperationException {
		Class<?> api = Class.forName(type, true, ClassLoader.getPlatformClassLoader());
		return (Long) api.getMethod(method).invoke(bean);
	}

	private static long allocated() throws ReflectiveOperationException {
		return counter("com.sun.management.ThreadMXBean", ManagementFactory.getThreadMXBean(),
				"getTotalThreadAllocatedBytes");
	}

	private static long cpu() throws ReflectiveOperationException {
		return counter("com.sun.management.OperatingSystemMXBean", ManagementFactory.getOperatingSystemMXBean(),
				"getProcessCpuTime");
	}

	private EDocumentEngine engine;
	private Runnable dispose = () -> {
		// not connected yet
	};
	private String base;
	private boolean emfstore;
	private java.net.URI address;
	private HttpClient http;
	private Map<String, Object> options;
	private EDocument document;

	@Override
	public Object start(IApplicationContext context) throws Exception {
		context.applicationRunning();
		PrintStream out = System.out;
		System.setOut(System.err); // only answers go to standard output
		BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
		out.println("@@ ready");
		String line;
		while ((line = in.readLine()) != null && !line.equals("quit")) {
			String[] words = line.split(" ");
			String result;
			String error = "";
			long allocated = allocated();
			long cpu = cpu();
			long start = System.nanoTime();
			try {
				result = run(words);
			} catch (Exception | LinkageError e) {
				e.printStackTrace();
				result = "";
				error = e instanceof EDocumentException known ? known.getError().name() : e.toString();
			}
			long nanos = System.nanoTime() - start;
			out.println("@@ {\"nanos\":" + nanos + ",\"cpu\":" + (cpu() - cpu) + ",\"allocated\":"
					+ (allocated() - allocated) + ",\"error\":\"" + error.replaceAll("[\"\\\\\\p{Cntrl}]", " ")
					+ "\",\"result\":\"" + result + "\"}");
			out.flush();
		}
		dispose.run();
		return EXIT_OK;
	}

	private String run(String[] words) throws Exception {
		switch (words[0]) {
		case "engine" -> connect(words[1], Integer.parseInt(words[2]), Path.of(words[3]), Path.of(words[4]),
				words.length > 5 ? words[5] : null);
		case "create" -> {
			Library library = Model.create(words[1], Integer.parseInt(words[2]));
			URI uri = emfstore ? URI.createURI(base).appendSegment("new").appendSegment(words[1])
					: URI.createURI(base).appendSegment(words[1]).appendSegment(words[1]);
			document = engine.create(uri, library, options, null);
			return document.getURI().toString();
		}
		case "open" -> document = engine.open(URI.createURI(words[1]), options, null);
		case "edit" -> Model.edit(document, words[1].equals("mixed"), Integer.parseInt(words[2]),
				Long.parseLong(words[3]), Integer.parseInt(words[4]), Integer.parseInt(words[5]));
		case "grant" -> grant(URI.createURI(words[1]).lastSegment(), Integer.parseInt(words[2]));
		case "save" -> document.save(options, null);
		case "commit" -> action(words[0]).run(options, null);
		case "update" -> action(words[0]).run(options, null);
		case "sync" -> action(words[0]).run(options, null);
		case "keepmine" -> {
			Map<EObject, EDocumentConflict.Resolution> choices = new HashMap<>();
			for (EDocumentConflict conflict : document.getConflicts().getConflicts()) {
				choices.put(conflict.element(), EDocumentConflict.Resolution.KEEP_MINE);
			}
			document.getConflicts().resolve(choices, null);
			return Integer.toString(choices.size());
		}
		case "contend" -> {
			return contend(Integer.parseInt(words[1]), Integer.parseInt(words[2]), Long.parseLong(words[3]),
					Integer.parseInt(words[4]), Integer.parseInt(words[5]), Integer.parseInt(words[6]));
		}
		case "digest" -> {
			Library library = (Library) document.getRoot();
			return Model.digest(library) + " "
					+ (1 + library.getBooks().size() + library.getAuthors().size());
		}
		case "close" -> {
			document.close(UnsavedChanges.SAVE, options, null);
			document = null;
		}
		default -> throw new IllegalArgumentException(words[0]);
		}
		return "";
	}

	/** Edits and syncs repeatedly while other users do the same. Retries when another user commits in between. */
	private String contend(int rounds, int edits, long seed, int slot, int slots, int pause)
			throws Exception {
		Random random = new Random(seed + slot);
		List<String> millis = new ArrayList<>();
		int retries = 0;
		for (int i = 0; i < rounds; i++) {
			Thread.sleep(random.nextInt(2 * pause + 1));
			Model.edit(document, false, edits, seed * 1000 + slot * 100L + i, slot, slots);
			long start = System.nanoTime();
			while (true) {
				try {
					action("sync").run(options, null);
					break;
				} catch (EDocumentException e) {
					if (!lostRace(e) || System.nanoTime() - start > Duration.ofMinutes(5).toNanos()) {
						throw e;
					}
					retries++;
					Thread.sleep(5 + random.nextInt(20));
				}
			}
			millis.add(Long.toString((System.nanoTime() - start) / 1_000_000));
		}
		return retries + " " + String.join(" ", millis);
	}

	private Actions action(String name) {
		if (document instanceof EmfStoreDocument d) {
			return name.equals("commit") ? d::commit : name.equals("update") ? d::update : d::sync;
		}
		VellumDocument d = (VellumDocument) document;
		return name.equals("commit") ? d::commit : name.equals("update") ? d::update : d::sync;
	}

	private void connect(String store, int port, Path certificate, Path workspace, String account)
			throws Exception {
		Files.createDirectories(workspace);
		emfstore = store.equals("emfstore");
		String user = account != null ? account : emfstore ? "super" : "admin";
		options = Map.of(EDocument.OPTION_CREDENTIAL_PROVIDER,
				(EDocumentCredentialProvider) request -> new EDocumentCredentialProvider.Credentials(user,
						user.toCharArray()));
		EDocumentEngines engines = new EDocumentEngines();
		if (emfstore) {
			EmfStoreDocumentEngine.setWorkspaceFolder(workspace);
			EmfStoreDocumentEngine created = new EmfStoreDocumentEngine(() -> engines);
			created.setPollInterval(Duration.ZERO); // asks every 5 minutes by default, so never within a run
			try (InputStream in = Files.newInputStream(certificate)) {
				base = created.addServer("localhost", port, in).toString();
			}
			engine = created;
			dispose = created::dispose;
		} else {
			SSLContext tls = trusting(certificate);
			address = java.net.URI.create("https://localhost:" + port);
			http = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(10)).build();
			base = "vellum://localhost:" + port;
			VellumDocumentEngine created = new VellumDocumentEngine(() -> engines,
					server -> new RepositoryHttpClient(java.net.URI.create("https://" + server), http)
							.withRequestTimeout(Duration.ofMinutes(5)),
					() -> workspace);
			engine = created;
			dispose = created::dispose;
		}
		engines.register(engine, store);
	}

	/** Lets the users u1, u2, ... write the project. */
	private void grant(String project, int users) throws Exception {
		if (emfstore) {
			WorkspaceBase workspace = (WorkspaceBase) ESWorkspaceProviderImpl.getInstance().getInternalWorkspace();
			AdminBroker broker = workspace.getAdminBroker(
					workspace.getUsersessions().stream().filter(Usersession::isLoggedIn).findFirst().orElseThrow());
			ProjectId id = ModelFactory.eINSTANCE.createProjectId();
			id.setId(project);
			for (int i = 1; i <= users; i++) {
				String name = "u" + i;
				ACOrgUnitId user = null;
				for (ACUser known : broker.getUsers()) {
					user = name.equals(known.getName()) ? known.getId() : user;
				}
				broker.addParticipant(id, user != null ? user : broker.createUser(name),
						RolesPackage.eINSTANCE.getWriterRole());
			}
		} else {
			RepositoryHttpClient admin = new RepositoryHttpClient(address, http);
			admin.login("admin", "admin");
			for (int i = 1; i <= users; i++) {
				admin.grantRole(project, "u" + i, Role.WRITER);
			}
		}
	}

	/**
	 * Whether another user committed first or, with Vellum, is syncing and so holds the project's lock. Bindery's
	 * Vellum engine reports both as SAVE_FAILED from sync.
	 */
	private static boolean lostRace(EDocumentException e) {
		// by name: Bindery had no BUSY when it used EMFStore 1.9.0
		if (e.getError() == EDocumentError.OUT_OF_DATE || e.getError().name().equals("BUSY")) {
			return true;
		}
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof LockUnavailableException || t instanceof SyncOutcomeException
					&& t.getMessage().contains("server head moved")) {
				return true;
			}
		}
		return false;
	}

	private static SSLContext trusting(Path certificate) throws Exception {
		KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
		trusted.load(null, null);
		try (InputStream in = Files.newInputStream(certificate)) {
			trusted.setCertificateEntry("server", CertificateFactory.getInstance("X.509").generateCertificate(in));
		}
		TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		managers.init(trusted);
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(null, managers.getTrustManagers(), null);
		return context;
	}

	@Override
	public void stop() {
		// the controller ends the process
	}
}
