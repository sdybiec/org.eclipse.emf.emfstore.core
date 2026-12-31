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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithServer;
import org.eclipse.emf.emfstore.client.test.common.dsl.Delete;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.query.ESHistoryQuery;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.Test;

/**
 * Measures how the server copes with projects of very many versions. Committing them would take hours, so this extends
 * the files of a real project: its two last commits rename the same elements to and fro, and are repeated in turn. That
 * makes a valid history of any length, with a saved project every {@value #SNAPSHOT_EVERY} versions as by default.
 * <p>
 * Run it with {@code -Demfstore.perf.testClass=LongHistoryTest}. The system property {@code emfstore.perf.versions}
 * names the lengths, 1,000 and 10,000 by default. A project of 100,000 versions needs about 2 GB of disk space.
 */
public class LongHistoryTest extends ESTestWithServer {

	private static final int SNAPSHOT_EVERY = 50;
	private static final int REAL = SNAPSHOT_EVERY;
	private static final int COMMITS = 20;

	private int versions;

	@Test
	public void longHistories() throws Exception {
		for (final String length : System.getProperty("emfstore.perf.versions", "1000,10000").split(",")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			versions = Integer.parseInt(length.trim());
			assertEquals("a multiple of " + SNAPSHOT_EVERY, 0, versions % SNAPSHOT_EVERY); //$NON-NLS-1$
			measureHistory();
		}
	}

	private void measureHistory() throws Exception {
		startEMFStore();
		final ESLocalProject first = createProject();
		final String id = first.getGlobalProjectId().getId();
		stopEMFStore();

		final Path folder = new File(ServerConfiguration.getServerHome(), "project-" + id).toPath(); //$NON-NLS-1$
		extend(folder);

		final long start = System.nanoTime();
		startEMFStore();
		measure("server start", start); //$NON-NLS-1$
		try {
			final ESUsersession session = login();
			final ESRemoteProject remote = find(session, id);
			measure("login after start, find project", start); //$NON-NLS-1$

			final ESLocalProject local = time("checkout", new Callable<ESLocalProject>() { //$NON-NLS-1$
				public ESLocalProject call() throws Exception {
					return remote.checkout("long", session, new NullProgressMonitor()); //$NON-NLS-1$
				}
			});
			assertEquals(versions, local.getBaseVersion().getIdentifier());
			final ESLocalProject other = remote.checkout("other", session, new NullProgressMonitor()); //$NON-NLS-1$
			commitsAndUpdates(local, other);
			time("newest 25 versions", history(remote, session, versions, 25)); //$NON-NLS-1$
			time("25 versions in the middle", history(remote, session, versions / 2, 25)); //$NON-NLS-1$
			time("checkout from the middle", new Callable<Void>() { //$NON-NLS-1$
				public Void call() throws Exception {
					final ESPrimaryVersionSpec middle = ESVersionSpec.FACTORY.createPRIMARY(versions / 2 + SNAPSHOT_EVERY / 2);
					remote.checkout("middle", session, remote.resolveVersionSpec(session, middle, new NullProgressMonitor()), //$NON-NLS-1$
						new NullProgressMonitor());
					return null;
				}
			});
			reportHeap("after normal use"); //$NON-NLS-1$
			time("look for a tag, which reads all versions", new Callable<Object>() { //$NON-NLS-1$
				public Object call() throws Exception {
					try {
						return remote.resolveVersionSpec(session, ESVersionSpec.FACTORY.createTAG("none", "trunk"), //$NON-NLS-1$ //$NON-NLS-2$
							new NullProgressMonitor());
					} catch (final ESException ex) {
						return null; // there is none
					}
				}
			});
			reportHeap("after reading all versions"); //$NON-NLS-1$
			commitsAndUpdates(local, other);
			remote.delete(session, new NullProgressMonitor());
			Delete.allLocalProjects();
		} finally {
			stopEMFStore();
		}
	}

	private static ESUsersession login() throws Exception {
		return ESServer.FACTORY.createServer(ServerUtil.localhost(), ServerUtil.defaultPort(),
			"emfstore test certificate (do not use in production!)") //$NON-NLS-1$
			.login(ServerUtil.superUser(), ServerUtil.superUserPassword());
	}

	private static ESRemoteProject find(ESUsersession session, String id) throws Exception {
		for (final ESRemoteProject project : session.getServer().getRemoteProjects(session)) {
			if (id.equals(project.getGlobalProjectId().getId())) {
				return project;
			}
		}
		throw new IllegalStateException("The project is gone"); //$NON-NLS-1$
	}

	/** Shares a project and commits {@link #REAL} versions. */
	private static ESLocalProject createProject() throws Exception {
		final ESLocalProject local = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("long"); //$NON-NLS-1$
		final List<TestElement> roots = new ArrayList<TestElement>();
		final int elements = Integer.getInteger("emfstore.perf.elements", 1000); //$NON-NLS-1$
		for (int i = 0; i < elements; i++) {
			final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
			element.setName("element " + i); //$NON-NLS-1$
			element.setDescription("A description of ordinary length, as people write it, for the element " + i); //$NON-NLS-1$
			roots.add(element);
		}
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				local.getModelElements().addAll(roots);
				return null;
			}
		});
		local.shareProject(login(), new NullProgressMonitor());
		for (int i = 1; i <= REAL; i++) {
			rename(local, i % 2 == 0 ? "even" : "odd"); //$NON-NLS-1$ //$NON-NLS-2$
			local.commit(new NullProgressMonitor());
		}
		assertEquals(REAL, local.getBaseVersion().getIdentifier());
		return local;
	}

	private static void rename(final ESLocalProject project, final String name) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				for (int i = 0; i < 10; i++) {
					((TestElement) project.getModelElements().get(i)).setName(name + i);
				}
				return null;
			}
		});
	}

	/** Adds versions to the stopped server's files until there are {@link #versions}. */
	private void extend(Path folder) throws IOException {
		final byte[][] changes = { Files.readAllBytes(folder.resolve("changepackage-" + REAL + ".ucp")), //$NON-NLS-1$ //$NON-NLS-2$
			Files.readAllBytes(folder.resolve("changepackage-" + (REAL - 1) + ".ucp")) }; //$NON-NLS-1$ //$NON-NLS-2$
		final String[] templates = { read(folder.resolve("version-" + (REAL - 2) + ".upv")), //$NON-NLS-1$ //$NON-NLS-2$
			read(folder.resolve("version-" + (REAL - 1) + ".upv")) }; //$NON-NLS-1$ //$NON-NLS-2$
		final byte[] state = Files.readAllBytes(folder.resolve("projectstate-" + REAL + ".ups")); //$NON-NLS-1$ //$NON-NLS-2$
		for (int i = REAL; i <= versions; i++) {
			final int real = REAL - 2 + i % 2;
			final String next = " nextVersion=\"" + (real + 1) + "#/\""; //$NON-NLS-1$ //$NON-NLS-2$
			final String version = templates[i % 2]
				.replace(next, i == versions ? "" : " nextVersion=\"" + (i + 1) + "#/\"") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				.replace("previousVersion=\"" + (real - 1) + "#/\"", "previousVersion=\"" + (i - 1) + "#/\"") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
				.replace("identifier=\"" + real + "\"", "identifier=\"" + i + "\""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			Files.write(folder.resolve("version-" + i + ".upv"), version.getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$ //$NON-NLS-2$
			if (i > REAL) {
				Files.write(folder.resolve("changepackage-" + i + ".ucp"), changes[i % 2]); //$NON-NLS-1$ //$NON-NLS-2$
				if (i % SNAPSHOT_EVERY == 0) {
					Files.write(folder.resolve("projectstate-" + i + ".ups"), state); //$NON-NLS-1$ //$NON-NLS-2$
				}
			}
		}
		final Path history = folder.resolve("projectHistory.uph"); //$NON-NLS-1$
		final String last = "  <versions href=\"versions/" + REAL + "#/\"/>\n"; //$NON-NLS-1$ //$NON-NLS-2$
		final StringBuilder more = new StringBuilder(last);
		for (int i = REAL + 1; i <= versions; i++) {
			more.append(last.replace("/" + REAL + "#", "/" + i + "#")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		}
		Files.write(history, read(history).replace(last, more)
			.replace("<head identifier=\"" + REAL + "\"", "<head identifier=\"" + versions + "\"") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			.getBytes(StandardCharsets.UTF_8));
		print("history file", Files.size(history) / 1024 + " KB"); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private static String read(Path file) throws IOException {
		return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
	}

	private void commitsAndUpdates(ESLocalProject local, ESLocalProject other) throws Exception {
		final double[] commits = new double[COMMITS];
		final double[] updates = new double[COMMITS];
		for (int i = 0; i < COMMITS; i++) {
			rename(local, "commit " + i + " "); //$NON-NLS-1$ //$NON-NLS-2$
			long start = System.nanoTime();
			local.commit(new NullProgressMonitor());
			commits[i] = millis(start);
			start = System.nanoTime();
			other.update(new NullProgressMonitor());
			updates[i] = millis(start);
		}
		print("commit", spread(commits)); //$NON-NLS-1$
		print("update", spread(updates)); //$NON-NLS-1$
	}

	private static Callable<Integer> history(final ESRemoteProject remote, final ESUsersession session, final int from,
		final int count) {
		return new Callable<Integer>() {
			public Integer call() throws Exception {
				final int found = remote.getHistoryInfos(session,
					ESHistoryQuery.FACTORY.rangeQuery(ESVersionSpec.FACTORY.createPRIMARY(from), 0, count - 1, true, false, false,
						false),
					new NullProgressMonitor()).size();
				assertEquals(count, found);
				return found;
			}
		};
	}

	private <T> T time(String what, Callable<T> work) throws Exception {
		final long start = System.nanoTime();
		final T result = work.call();
		measure(what, start);
		return result;
	}

	private void measure(String what, long start) {
		print(what, String.format(Locale.ROOT, "%.1f ms", millis(start))); //$NON-NLS-1$
	}

	private void reportHeap(String when) throws InterruptedException {
		for (int i = 0; i < 3; i++) {
			System.gc();
			Thread.sleep(50);
		}
		final Runtime runtime = Runtime.getRuntime();
		print("heap " + when, (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024) + " MB"); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private void print(String what, String value) {
		System.out.println("HISTORY " + versions + " versions, " + what + ": " + value); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	private static double millis(long start) {
		return (System.nanoTime() - start) / 1e6;
	}

	private static String spread(double[] millis) {
		final double[] sorted = Arrays.copyOf(millis, millis.length);
		Arrays.sort(sorted);
		return String.format(Locale.ROOT, "%.1f ms (%.1f to %.1f)", sorted[sorted.length / 2], sorted[0], //$NON-NLS-1$
			sorted[sorted.length - 1]);
	}
}
