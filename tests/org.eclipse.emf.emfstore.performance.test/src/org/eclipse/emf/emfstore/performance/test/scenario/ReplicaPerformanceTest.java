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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESReplica;
import org.eclipse.emf.emfstore.client.ESReplicaIndex;
import org.eclipse.emf.emfstore.client.ESReplicaModel;
import org.eclipse.emf.emfstore.client.ESReplicaOptions;
import org.eclipse.emf.emfstore.client.ESReplicaView;
import org.eclipse.emf.emfstore.client.ESReplicaViewCache;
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
		printViews(replica[0]);
		print("replica: update", median(refreshes)); //$NON-NLS-1$
		print("update of a local project", median(updates)); //$NON-NLS-1$

		print("replica: close, saving everything", time(() -> { //$NON-NLS-1$
			replica[0].close();
			return null;
		}));
		System.out.println("REPLICA file size: " + folder.listFiles((dir, name) -> name.endsWith(".xmi.gz"))[0].length()); //$NON-NLS-1$ //$NON-NLS-2$
		print("replica: open from its folder", time(open)); //$NON-NLS-1$
		replica[0].close();
		options.setCollectMs(0);
		open.call();
		printTimeUntilVisible(author, all, replica[0]);
		replica[0].close();
	}

	/* a page about one element, its container and its children */
	private String page(ESReplicaModel model, String name) {
		final StringBuilder page = new StringBuilder();
		for (final TestElement element : model.find(byName, name)) {
			page.append("<h1>").append(element.getName()).append("</h1><ul>"); //$NON-NLS-1$ //$NON-NLS-2$
			final EObject container = element.eContainer();
			final List<TestElement> related = container instanceof TestElement
				? ((TestElement) container).getContainedElements()
				: element.getContainedElements();
			for (final TestElement other : related) {
				page.append("<li>").append(other.getName()).append(" refers to ") //$NON-NLS-1$ //$NON-NLS-2$
					.append(other.getReference() == null ? "nothing" : other.getReference().getName()).append("</li>"); //$NON-NLS-1$ //$NON-NLS-2$
			}
			page.append("</ul>"); //$NON-NLS-1$
		}
		return page.toString();
	}

	/* what a search page needs: all elements of a kind, sorted */
	private String list(ESReplicaModel model, String filter) {
		return model.getAllModelElementsByClass(TestElement.class).stream().map(TestElement::getName)
			.filter(name -> name.endsWith(filter)).sorted().limit(100).collect(Collectors.joining("\n")); //$NON-NLS-1$
	}

	private void printViews(ESReplica replica) throws Exception {
		final ESReplicaView<String, String> page = ESReplicaView.<String, String> of("page", this::page) //$NON-NLS-1$
			.dependingOn(TestElement.class);
		final ESReplicaView<String, String> list = ESReplicaView.<String, String> of("list", this::list) //$NON-NLS-1$
			.dependingOn(TestElement.class);
		final ESReplicaViewCache cache = replica.createViewCache(100000000L);
		printView("page", name -> replica.read(model -> page(model, name)), name -> cache.get(page, name), "element ", 20000); //$NON-NLS-1$ //$NON-NLS-2$
		printView("list", name -> replica.read(model -> list(model, name)), name -> cache.get(list, name), "", 30); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private static void printView(String what, Function<String, String> computed, Function<String, String> cached,
		String prefix, int calls) throws Exception {
		final int names = 10;
		for (int i = 0; i < names; i++) {
			assertEquals(computed.apply(prefix + i), cached.apply(prefix + i));
		}
		for (final int threads : new int[] { 1, Runtime.getRuntime().availableProcessors() }) {
			final double first = micros(computed, prefix, calls, threads);
			final double second = micros(cached, prefix, 200000, threads);
			System.out.println(String.format("REPLICA %s with %d threads: computed %.2f us, cached %.2f us", what, threads, //$NON-NLS-1$
				first, second));
		}
	}

	private static double micros(Function<String, String> view, String prefix, int calls, int threads) throws Exception {
		final Callable<Void> all = () -> {
			for (int i = 0; i < calls; i++) {
				view.apply(prefix + i % 10);
			}
			return null;
		};
		final ExecutorService executor = Executors.newFixedThreadPool(threads);
		try {
			long nanos = 0;
			// the first round warms up
			for (int round = 0; round < 2; round++) {
				nanos = time(() -> {
					for (final Future<Void> result : executor.invokeAll(Collections.nCopies(threads, all))) {
						result.get();
					}
					return null;
				});
			}
			return nanos / 1e3 / calls;
		} finally {
			executor.shutdown();
		}
	}

	private void printTimeUntilVisible(ESLocalProject author, List<TestElement> all, ESReplica replica) throws Exception {
		final ESReplicaView<String, String> page = ESReplicaView.<String, String> of("page", this::page) //$NON-NLS-1$
			.dependingOn(TestElement.class);
		final ESReplicaViewCache cache = replica.createViewCache(100000000L);
		while (!replica.isConnected()) {
			Thread.sleep(1);
		}
		final List<Long> visible = new ArrayList<Long>();
		for (int round = 0; round <= repetitions; round++) {
			rename(all);
			final String name = "visible " + round; //$NON-NLS-1$
			RunESCommand.run(() -> {
				all.get(0).setName(name);
				return null;
			});
			final AtomicLong seen = new AtomicLong();
			final Thread reader = new Thread(() -> {
				while (cache.get(page, name).isEmpty()) {
					LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(100));
				}
				seen.set(System.nanoTime());
			});
			reader.start();
			author.commit(new NullProgressMonitor());
			final long committed = System.nanoTime();
			reader.join();
			visible.add(seen.get() - committed);
		}
		// negative if the server announced the version before the author's client had finished
		print("time from the end of a commit until a view shows it", median(visible)); //$NON-NLS-1$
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
