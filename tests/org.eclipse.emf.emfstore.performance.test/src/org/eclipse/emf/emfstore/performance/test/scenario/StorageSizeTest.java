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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithServer;
import org.eclipse.emf.emfstore.client.test.common.dsl.Delete;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.common.model.util.CompressedFiles;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.Test;

/**
 * Measures how large stored changes and project states are, with and without compression. Text and edits are random, with
 * the same start each time, because repeated ones would make compression look better than it is.
 * <p>
 * Run it with {@code -Demfstore.perf.testClass=StorageSizeTest}. The system property {@code emfstore.perf.sizes} names
 * the numbers of elements, 1,000 and 10,000 by default.
 */
public class StorageSizeTest extends ESTestWithServer {

	private static final int COMMITS = 5;
	private static final int[] EDITS = { 1, 10, 100, 1000 };
	private static final int[] LEVELS = { 1, 6 };
	private static final String[] WORDS = ("the of and to in is for that with as on by this from at it are be or an which " //$NON-NLS-1$
		+ "pump valve motor sensor controller pressure temperature voltage current signal interface requirement shall provide " //$NON-NLS-1$
		+ "maximum minimum between during after before system unit module assembly bearing housing bracket cable connector " //$NON-NLS-1$
		+ "supply return flow rate limit alarm operator display button switch relay fuse terminal board software hardware test " //$NON-NLS-1$
		+ "procedure result approved pending review design drawing revision material steel aluminum copper plastic weight " //$NON-NLS-1$
		+ "length width height tolerance surface finish supplier order delivery stock number customer contract service " //$NON-NLS-1$
		+ "maintenance interval replace inspect clean adjust calibrate measure record report failure cause effect severity " //$NON-NLS-1$
		+ "occurrence detection action responsible due date status open closed").split(" "); //$NON-NLS-1$ //$NON-NLS-2$

	private final Random random = new Random(7);
	private final List<TestElement> roots = new ArrayList<TestElement>();
	private final List<TestElement> all = new ArrayList<TestElement>();
	/* nothing refers to these, so they can be deleted */
	private final List<TestElement> added = new ArrayList<TestElement>();

	@Test
	public void sizes() throws Exception {
		for (final String size : System.getProperty("emfstore.perf.sizes", "1000,10000").split(",")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			startEMFStore();
			try {
				measure(Integer.parseInt(size.trim()));
			} finally {
				stopEMFStore();
			}
		}
	}

	private void measure(int elements) throws Exception {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("sizes"); //$NON-NLS-1$
		fill(elements);
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				project.getModelElements().addAll(roots);
				return null;
			}
		});
		final ESUsersession session = ESServer.FACTORY.createServer(ServerUtil.localhost(), ServerUtil.defaultPort(),
			"emfstore test certificate (do not use in production!)") //$NON-NLS-1$
			.login(ServerUtil.superUser(), ServerUtil.superUserPassword());
		project.shareProject(session, new NullProgressMonitor());
		final Path folder = new File(ServerConfiguration.getServerHome(),
			"project-" + project.getGlobalProjectId().getId()).toPath(); //$NON-NLS-1$
		report(elements + " elements, project state", //$NON-NLS-1$
			List.of(read(folder.resolve("projectstate-" + project.getBaseVersion().getIdentifier() + ".ups")))); //$NON-NLS-1$ //$NON-NLS-2$
		for (final int edits : EDITS) {
			final List<byte[]> changes = new ArrayList<byte[]>();
			for (int i = 0; i < COMMITS; i++) {
				RunESCommand.run(new Callable<Void>() {
					public Void call() {
						for (int k = 0; k < edits; k++) {
							edit();
						}
						return null;
					}
				});
				project.commit(new NullProgressMonitor());
				changes.add(read(folder.resolve("changepackage-" + project.getBaseVersion().getIdentifier() + ".ucp"))); //$NON-NLS-1$ //$NON-NLS-2$
			}
			report(elements + " elements, changes of " + edits + " edits", changes); //$NON-NLS-1$ //$NON-NLS-2$
		}
		Delete.allLocalProjects();
	}

	private void fill(int elements) {
		roots.clear();
		all.clear();
		added.clear();
		for (int i = 0; i < elements; i++) {
			final TestElement element = element();
			if (i % 100 == 0) {
				roots.add(element);
			} else {
				any(roots).getContainedElements().add(element);
			}
			all.add(element);
		}
	}

	private <T> T any(List<T> list) {
		return list.get(random.nextInt(list.size()));
	}

	private TestElement element() {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(text(3));
		element.setDescription(text(5 + random.nextInt(20)));
		if (!all.isEmpty()) {
			element.setReference(any(all));
		}
		return element;
	}

	private String text(int words) {
		final StringBuilder result = new StringBuilder();
		for (int i = 0; i < words; i++) {
			result.append(i == 0 ? "" : " ").append(WORDS[random.nextInt(WORDS.length)]); //$NON-NLS-1$ //$NON-NLS-2$
			if (random.nextInt(6) == 0) {
				result.append(' ').append(random.nextInt(10000));
			}
		}
		return result.toString();
	}

	/* 40% names, 20% descriptions, 10% references, 20% new elements and 10% deleted ones */
	private void edit() {
		final int what = random.nextInt(10);
		if (what < 4) {
			any(all).setName(text(3));
		} else if (what < 6) {
			any(all).setDescription(text(5 + random.nextInt(20)));
		} else if (what < 7) {
			any(all).setReference(any(all));
		} else if (what < 9 || added.isEmpty()) {
			final TestElement element = element();
			any(roots).getContainedElements().add(element);
			added.add(element);
		} else {
			final TestElement element = added.remove(random.nextInt(added.size()));
			((TestElement) element.eContainer()).getContainedElements().remove(element);
		}
	}

	private static byte[] read(Path file) throws IOException {
		try (InputStream in = CompressedFiles.open(file)) {
			return in.readAllBytes();
		}
	}

	private static void report(String what, List<byte[]> files) throws IOException {
		long bytes = 0;
		for (final byte[] file : files) {
			bytes += file.length;
		}
		final StringBuilder line = new StringBuilder(
			String.format(Locale.ROOT, "SIZE %s: %.1f KB", what, bytes / 1e3 / files.size())); //$NON-NLS-1$
		for (final int level : LEVELS) {
			long compressed = 0;
			double millis = Double.MAX_VALUE;
			for (int round = 0; round < 5; round++) {
				compressed = 0;
				final long start = System.nanoTime();
				for (final byte[] file : files) {
					final ByteArrayOutputStream result = new ByteArrayOutputStream();
					try (OutputStream out = CompressedFiles.compress(result, level)) {
						out.write(file);
					}
					compressed += result.size();
				}
				millis = Math.min(millis, (System.nanoTime() - start) / 1e6);
			}
			line.append(String.format(Locale.ROOT, ", level %d: %.1f KB in %.1f ms", level, compressed / 1e3 / files.size(), //$NON-NLS-1$
				millis / files.size()));
		}
		System.out.println(line);
	}
}
