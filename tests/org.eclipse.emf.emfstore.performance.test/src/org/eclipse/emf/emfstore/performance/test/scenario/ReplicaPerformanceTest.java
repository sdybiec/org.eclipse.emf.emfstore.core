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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESReplica;
import org.eclipse.emf.emfstore.client.ESReplicaIndex;
import org.eclipse.emf.emfstore.client.ESReplicaOptions;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithServer;
import org.eclipse.emf.emfstore.client.test.common.dsl.Delete;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Compares a read-only replica with a checked out project that is updated. Prints the median times in milliseconds as
 * {@code REPLICA} lines. It takes the settings {@code elements}, {@code changes} and {@code repetitions} of
 * {@link ScenarioPerformanceTest}. With {@code emfstore.perf.twoCopies=true}, the replica keeps two copies of the model.
 */
public class ReplicaPerformanceTest extends ESTestWithServer {

	private static final int CHILDREN = 10;

	@Rule
	public final TemporaryFolder temporary = new TemporaryFolder();

	private final int elements = Integer.getInteger("emfstore.perf.elements", 1000); //$NON-NLS-1$
	private final int changes = Integer.getInteger("emfstore.perf.changes", 10); //$NON-NLS-1$
	private final int repetitions = Integer.getInteger("emfstore.perf.repetitions", 3); //$NON-NLS-1$
	private final boolean twoCopies = Boolean.getBoolean("emfstore.perf.twoCopies"); //$NON-NLS-1$
	private final Random random = new Random(1);
	private final ESReplicaIndex<String, TestElement> byName = ESReplicaIndex.of(TestElement.class,
		TestElement::getName);

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Test
	public void compare() throws Exception {
		final ESServer server = ESServer.FACTORY.createServer(ServerUtil.localhost(), ServerUtil.defaultPort(),
			"emfstore test certificate (do not use in production!)"); //$NON-NLS-1$
		final ESUsersession session = server.login(ServerUtil.superUser(), ServerUtil.superUserPassword());
		Delete.allRemoteProjects(server, session);
		final ESLocalProject author = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("author"); //$NON-NLS-1$
		final List<TestElement> all = populate(author);
		final ESRemoteProject remote = author.shareProject(session, new NullProgressMonitor());

		final ESLocalProject[] local = new ESLocalProject[1];
		print("checkout of a local project", time(() -> { //$NON-NLS-1$
			local[0] = remote.checkout("local", session, new NullProgressMonitor()); //$NON-NLS-1$
			return null;
		}));

		final File folder = temporary.newFolder();
		// it hears of a commit, but leaves the update to this test
		final ESReplicaOptions options = new ESReplicaOptions().setFolder(folder).setTwoCopies(twoCopies).addIndex(byName)
			.setCollectMs(TimeUnit.HOURS.toMillis(1));
		final ESReplica[] replica = new ESReplica[1];
		final Callable<Void> open = () -> {
			replica[0] = server.openReplica(remote.getGlobalProjectId().getId(), ServerUtil.superUser(),
				ServerUtil.superUserPassword(), options, null);
			return null;
		};
		final long heapBefore = usedHeap();
		print("replica: open, loading everything", time(open)); //$NON-NLS-1$
		// makes sure that the second copy is there
		rename(all);
		author.commit(new NullProgressMonitor());
		replica[0].refresh();
		System.out.println(String.format("REPLICA memory: %.1f MB", (usedHeap() - heapBefore) / 1e6)); //$NON-NLS-1$
		local[0].update(new NullProgressMonitor());
		final AtomicBoolean done = new AtomicBoolean();
		final AtomicLong longest = new AtomicLong();
		final Thread reader = new Thread(() -> readAllTheTime(replica[0], done, longest));
		reader.start();

		final List<Long> commits = new ArrayList<Long>();
		final List<Long> refreshes = new ArrayList<Long>();
		final List<Long> reads = new ArrayList<Long>();
		final List<Long> updates = new ArrayList<Long>();
		// the first round warms up
		for (int round = 0; round <= repetitions; round++) {
			rename(all);
			final int[] version = new int[1];
			commits.add(time(() -> {
				version[0] = author.commit(new NullProgressMonitor()).getIdentifier();
				return null;
			}));
			longest.set(0);
			refreshes.add(time(() -> {
				replica[0].refresh();
				return null;
			}));
			// a reader that waited for the update returns after it
			Thread.sleep(5);
			reads.add(longest.get());
			assertEquals(version[0], replica[0].getVersion().getIdentifier());
			updates.add(time(() -> {
				local[0].update(new NullProgressMonitor());
				return null;
			}));
		}
		done.set(true);
		reader.join();
		print("commit", median(commits)); //$NON-NLS-1$
		print("replica: longest read during an update", median(reads)); //$NON-NLS-1$
		printLookups(replica[0]);
		print("replica: update", median(refreshes)); //$NON-NLS-1$
		print("update of a local project", median(updates)); //$NON-NLS-1$

		print("replica: close, saving everything", time(() -> { //$NON-NLS-1$
			replica[0].close();
			return null;
		}));
		System.out.println("REPLICA file size: " + folder.listFiles((dir, name) -> name.endsWith(".bin"))[0].length()); //$NON-NLS-1$ //$NON-NLS-2$
		print("replica: open from its folder", time(open)); //$NON-NLS-1$
		replica[0].close();
	}

	private void readAllTheTime(ESReplica replica, AtomicBoolean done, AtomicLong longest) {
		while (!done.get()) {
			final long start = System.nanoTime();
			replica.read(model -> model.find(byName, "element 1").size()); //$NON-NLS-1$
			final long nanos = System.nanoTime() - start;
			longest.accumulateAndGet(nanos, Math::max);
			LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(100));
		}
	}

	private void printLookups(ESReplica replica) {
		final int lookups = 200;
		long search = 0;
		long find = 0;
		for (int i = 0; i < 2 * lookups; i++) {
			final String name = "element " + random.nextInt(elements); //$NON-NLS-1$
			final long start = System.nanoTime();
			final long one = replica.read(model -> model.getAllModelElements().stream()
				.filter(element -> element instanceof TestElement && name.equals(((TestElement) element).getName()))
				.count());
			final long middle = System.nanoTime();
			final int other = replica.read(model -> model.find(byName, name).size());
			final long end = System.nanoTime();
			assertEquals(one, other);
			// the first half warms up
			if (i >= lookups) {
				search += middle - start;
				find += end - middle;
			}
		}
		System.out.println(String.format("REPLICA lookup by name: search %.1f us, index %.1f us", //$NON-NLS-1$
			search / 1e3 / lookups, find / 1e3 / lookups));
	}

	private static long usedHeap() throws InterruptedException {
		final Runtime runtime = Runtime.getRuntime();
		for (int i = 0; i < 3; i++) {
			System.gc();
			Thread.sleep(100);
		}
		return runtime.totalMemory() - runtime.freeMemory();
	}

	private List<TestElement> populate(ESLocalProject project) {
		final List<TestElement> all = new ArrayList<TestElement>();
		final List<TestElement> roots = new ArrayList<TestElement>();
		for (int i = 0; i < elements; i++) {
			final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
			element.setName("element " + i); //$NON-NLS-1$
			if (i % CHILDREN == 0) {
				roots.add(element);
			} else {
				roots.get(roots.size() - 1).getContainedElements().add(element);
			}
			all.add(element);
		}
		for (final TestElement element : all) {
			element.setReference(all.get(random.nextInt(all.size())));
		}
		RunESCommand.run(() -> {
			project.getModelElements().addAll(roots);
			return null;
		});
		return all;
	}

	private void rename(List<TestElement> all) {
		RunESCommand.run(() -> {
			for (int i = 0; i < changes; i++) {
				all.get(random.nextInt(all.size())).setName("renamed " + random.nextInt()); //$NON-NLS-1$
			}
			return null;
		});
	}

	private static long time(Callable<Void> work) throws Exception {
		final long start = System.nanoTime();
		work.call();
		return System.nanoTime() - start;
	}

	private static long median(List<Long> times) {
		final List<Long> measured = new ArrayList<Long>(times.subList(1, times.size()));
		Collections.sort(measured);
		return measured.get(measured.size() / 2);
	}

	private static void print(String what, long nanos) {
		System.out.println(String.format("REPLICA %s: %.1f ms", what, nanos / 1e6)); //$NON-NLS-1$
	}
}
