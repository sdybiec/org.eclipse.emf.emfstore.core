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

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithServer;
import org.eclipse.emf.emfstore.client.test.common.dsl.Delete;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.performance.test.scenario.LatencyProxy.Traffic;
import org.eclipse.emf.emfstore.server.ESConflict;
import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Runs typical client operations against a real server through a {@link LatencyProxy} and records time,
 * round trips, bytes on the wire and allocation for each. Allocation is measured twice: on the calling thread, which
 * is the client's own work unless it hands work to other threads, and in the whole JVM, which also counts helper
 * threads and the in-process server.
 * <p>
 * The scenarios use only EMFStore's public API, so this class compiles and runs unchanged against
 * EMFStore 1.9.0 (the {@code baseline-1.9.0} branch) and against this fork. Sync exists only in the
 * fork; on 1.9.0 the sync scenario runs an update followed by a commit, which is what a 1.9.0 client has
 * to do instead.
 * </p>
 * <p>
 * Settings are system properties, all optional:
 * </p>
 * <ul>
 * <li>{@code emfstore.perf.profile}: {@code lan} (default, no delay), {@code wan} (25 ms each way, 1 MB/s)
 * or {@code slow} (100 ms each way, 128 KB/s)</li>
 * <li>{@code emfstore.perf.delayMillis} and {@code emfstore.perf.bytesPerSecond}: override the profile</li>
 * <li>{@code emfstore.perf.elements}: size of the shared project (default 1000)</li>
 * <li>{@code emfstore.perf.changes}: changes in a small commit (default 10)</li>
 * <li>{@code emfstore.perf.largeChanges}: changes in a large commit and in revert (default 1000)</li>
 * <li>{@code emfstore.perf.repetitions}: measured repetitions after one warm-up round (default 3)</li>
 * <li>{@code emfstore.perf.largeMergeRepetitions}: measured repetitions of merge-large and conflict-large (default:
 * as many as of the others). They take 1.9.0 about half a minute each, against less than a second here</li>
 * <li>{@code emfstore.perf.label}: name of the build under test, used in the output (default
 * {@code unnamed})</li>
 * <li>{@code emfstore.perf.output}: directory for the JSON results (default: none written)</li>
 * <li>{@code emfstore.perf.limits}: a properties file of upper limits, as {@code <scenario>.roundTrips},
 * {@code <scenario>.bytes} (both directions) and {@code <scenario>.connections}; the test fails if a
 * scenario goes over one</li>
 * <li>{@code emfstore.perf.histogram}: a directory; the first measured round writes the JVM's class histogram
 * just before and just after the checkout there, as {@code <label>-before-checkout.txt} and
 * {@code <label>-after-checkout.txt}, to see which classes a checked-out project keeps</li>
 * <li>{@code emfstore.perf.heapTrace}: if {@code true}, prints the heap in use after a full collection after
 * every measured scenario, as {@code HEAP} lines, to see whether memory grows over a session</li>
 * <li>{@code emfstore.perf.requireTransactional}: if {@code true}, the test fails unless the workspace uses a
 * transactional editing domain, so a TED run cannot silently measure the plain one</li>
 * </ul>
 */
public class ScenarioPerformanceTest extends ESTestWithServer {

	/** A limit whose name ends like this replaces the plain one when the workspace uses a transactional editing domain. */
	private static final String TRANSACTIONAL_LIMIT = ".ted"; //$NON-NLS-1$

	private static final String PREFIX = "emfstore.perf."; //$NON-NLS-1$
	private static final long SEED = 4711L;

	private static LatencyProxy proxy;

	private final Map<String, List<Measurement>> results = new LinkedHashMap<String, List<Measurement>>();
	private final Random random = new Random(SEED);
	private int nameCounter;
	private boolean histogramWritten;

	@BeforeClass
	public static void beforeClass() throws IOException {
		startEMFStore();
		final String profile = setting("profile", "lan"); //$NON-NLS-1$ //$NON-NLS-2$
		long delay = 0;
		long bandwidth = 0;
		if ("wan".equals(profile)) { //$NON-NLS-1$
			delay = 25;
			bandwidth = 1024 * 1024;
		} else if ("slow".equals(profile)) { //$NON-NLS-1$
			delay = 100;
			bandwidth = 128 * 1024;
		} else if (!"lan".equals(profile)) { //$NON-NLS-1$
			throw new IllegalArgumentException("Unknown profile " + profile); //$NON-NLS-1$
		}
		delay = Long.parseLong(setting("delayMillis", String.valueOf(delay))); //$NON-NLS-1$
		bandwidth = Long.parseLong(setting("bytesPerSecond", String.valueOf(bandwidth))); //$NON-NLS-1$
		proxy = new LatencyProxy(ServerUtil.localhost(), ServerUtil.defaultPort(), delay, bandwidth);
	}

	@AfterClass
	public static void afterClass() {
		if (proxy != null) {
			proxy.close();
		}
		stopEMFStore();
	}

	private static String setting(String name, String defaultValue) {
		return System.getProperty(PREFIX + name, defaultValue);
	}

	private static int intSetting(String name, int defaultValue) {
		return Integer.parseInt(setting(name, String.valueOf(defaultValue)));
	}

	@Test
	public void scenarios() throws Exception {
		final int elements = intSetting("elements", 1000); //$NON-NLS-1$
		final int changes = intSetting("changes", 10); //$NON-NLS-1$
		final int largeChanges = intSetting("largeChanges", 1000); //$NON-NLS-1$
		final int repetitions = intSetting("repetitions", 3); //$NON-NLS-1$
		if (Boolean.parseBoolean(setting("requireTransactional", "false"))) { //$NON-NLS-1$ //$NON-NLS-2$
			assertTrue("Expected a transactional editing domain, found " + editingDomain(), //$NON-NLS-1$
				isTransactional());
		}

		final ESServer server = ESServer.FACTORY.createServer(ServerUtil.localhost(), proxy.getPort(),
			"emfstore test certificate (do not use in production!)"); //$NON-NLS-1$
		final ESUsersession session = server.login(ServerUtil.superUser(), ServerUtil.superUserPassword());
		Delete.allRemoteProjects(server, session);

		for (int round = 0; round <= repetitions; round++) {
			final boolean record = round > 0 || repetitions == 0;
			runRound(session, elements, changes, largeChanges, record,
				round <= intSetting("largeMergeRepetitions", repetitions)); //$NON-NLS-1$
		}

		final Map<String, Summary> summaries = summarize();
		report(elements, changes, largeChanges, repetitions, summaries);
		checkLimits(summaries);
	}

	private void runRound(final ESUsersession session, int elements, int changes, int largeChanges,
		boolean record, boolean largeMerges) throws Exception {
		final ESLocalProject local = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("perf"); //$NON-NLS-1$
		final List<TestElement> all = populate(local, elements);

		final ESRemoteProject[] remote = new ESRemoteProject[1];
		measure("share", record, new Callable<Void>() { //$NON-NLS-1$
			public Void call() throws Exception {
				remote[0] = local.shareProject(session, new NullProgressMonitor());
				return null;
			}
		});

		final ESLocalProject[] other = new ESLocalProject[1];
		final long heapBefore = usedHeapAfterGc();
		final boolean histogram = record && !histogramWritten && setting("histogram", null) != null; //$NON-NLS-1$
		if (histogram) {
			writeHistogram("before-checkout"); //$NON-NLS-1$
		}
		measure("checkout", record, new Callable<Void>() { //$NON-NLS-1$
			public Void call() throws Exception {
				other[0] = remote[0].checkout("perf-other", session, new NullProgressMonitor()); //$NON-NLS-1$
				return null;
			}
		});
		final long retained = usedHeapAfterGc() - heapBefore;
		if (histogram) {
			writeHistogram("after-checkout"); //$NON-NLS-1$
			histogramWritten = true;
		}
		if (record) {
			last("checkout").retainedBytes = retained; //$NON-NLS-1$
		}

		rename(local, all, changes);
		measure("commit-small", record, commit(local)); //$NON-NLS-1$
		measure("update-small", record, update(other[0])); //$NON-NLS-1$

		rename(local, all, largeChanges);
		measure("commit-large", record, commit(local)); //$NON-NLS-1$
		measure("update-large", record, update(other[0])); //$NON-NLS-1$

		measure("update-nothing", record, update(other[0])); //$NON-NLS-1$

		// each copy renames elements from its own half, so the sync has incoming changes but no conflict
		final List<TestElement> otherElements = elementsOf(other[0]);
		rename(local, all.subList(0, all.size() / 2), changes);
		local.commit(new NullProgressMonitor());
		rename(other[0], otherElements.subList(otherElements.size() / 2, otherElements.size()), changes);
		measure("sync", record, sync(other[0])); //$NON-NLS-1$

		local.update(new NullProgressMonitor());
		measureMerge("merge-small", record, local, other[0], all, otherElements, changes, false); //$NON-NLS-1$
		measureMerge("conflict-small", record, local, other[0], all, otherElements, changes, true); //$NON-NLS-1$
		if (largeMerges) {
			measureMerge("merge-large", record, local, other[0], all, otherElements, largeChanges, false); //$NON-NLS-1$
			measureMerge("conflict-large", record, local, other[0], all, otherElements, largeChanges, true); //$NON-NLS-1$
		}

		rename(other[0], elementsOf(other[0]), largeChanges);
		measure("revert-large", record, new Callable<Void>() { //$NON-NLS-1$
			public Void call() throws Exception {
				RunESCommand.run(new Callable<Void>() {
					public Void call() throws Exception {
						other[0].revert();
						return null;
					}
				});
				return null;
			}
		});

		remote[0].delete(session, new NullProgressMonitor());
		Delete.allLocalProjects();
		editLongList(record);
	}

	/**
	 * Measures a hundred edits of a long list, each a command of its own as in an editor. The project may link to other
	 * resources where EMFStore has that setting, because Bindery uses it so.
	 */
	private void editLongList(boolean record) throws Exception {
		final ESLocalProject local = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("perf-list"); //$NON-NLS-1$
		try {
			ESLocalProject.class.getMethod("setLinksToOtherResourcesAllowed", boolean.class).invoke(local, true); //$NON-NLS-1$
		} catch (final NoSuchMethodException ex) {
			// 1.9.0 doesn't have the setting
		}
		final TestElement parent = TestmodelFactory.eINSTANCE.createTestElement();
		final int length = intSetting("listLength", 10000); //$NON-NLS-1$
		for (int i = 0; i < length; i++) {
			parent.getContainedElements().add(TestmodelFactory.eINSTANCE.createTestElement());
		}
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				local.getModelElements().add(parent);
				return null;
			}
		});
		measure("edit-list", record, new Callable<Void>() { //$NON-NLS-1$
			public Void call() {
				for (int i = 0; i < 100; i++) {
					RunESCommand.run(new Callable<Void>() {
						public Void call() {
							parent.getContainedElements().move(random.nextInt(length), random.nextInt(length));
							return null;
						}
					});
				}
				return null;
			}
		});
		Delete.allLocalProjects();
	}

	/**
	 * Measures an update of a copy that has local changes. Either each copy changes elements from its own half, or both
	 * rename the same elements, and the updated copy keeps its own names. Afterwards both copies are in step again.
	 */
	private void measureMerge(String scenario, boolean record, ESLocalProject local, ESLocalProject other,
		List<TestElement> elements, List<TestElement> otherElements, int count, boolean conflict) throws Exception {
		final int half = elements.size() / 2;
		if (conflict) {
			final int same = Math.min(count, elements.size());
			renameEach(local, elements.subList(0, same));
			renameEach(other, otherElements.subList(0, same));
		} else {
			rename(local, elements.subList(0, half), count);
			rename(other, otherElements.subList(half, elements.size()), count);
		}
		local.commit(new NullProgressMonitor());
		final KeepMine callback = new KeepMine();
		measure(scenario, record, new Callable<Void>() {
			public Void call() throws Exception {
				other.update(ESVersionSpec.FACTORY.createHEAD(), callback, new NullProgressMonitor());
				return null;
			}
		});
		assertEquals(scenario, conflict, callback.conflicts > 0);
		other.commit(new NullProgressMonitor());
		local.update(new NullProgressMonitor());
		assertEquals(scenario, otherElements.get(0).getName(), elements.get(0).getName());
	}

	/** Resolves every conflict for the local side. */
	private static final class KeepMine implements ESUpdateCallback {
		private int conflicts;

		public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changes,
			ESModelElementIdToEObjectMapping idToEObjectMapping) {
			return true;
		}

		public void noChangesOnServer() {
			throw new IllegalStateException("Expected incoming changes"); //$NON-NLS-1$
		}

		public boolean conflictOccurred(ESConflictSet conflictSet, IProgressMonitor monitor) {
			for (final ESConflict conflict : conflictSet.getConflicts()) {
				conflicts++;
				conflict.resolveConflict(conflict.getLocalOperations(), conflict.getRemoteOperations());
			}
			return true;
		}
	}

	private List<TestElement> populate(final ESLocalProject project, int count) {
		final List<TestElement> all = new ArrayList<TestElement>(count);
		final List<TestElement> roots = new ArrayList<TestElement>();
		TestElement parent = null;
		for (int i = 0; i < count; i++) {
			final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
			element.setName("element " + i); //$NON-NLS-1$
			element.getStrings().add("value " + i); //$NON-NLS-1$
			if (i % 10 == 0) {
				roots.add(element);
				parent = element;
			} else {
				parent.getContainedElements().add(element);
			}
			all.add(element);
		}
		for (final TestElement element : all) {
			element.setReference(all.get(random.nextInt(all.size())));
		}
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				project.getModelElements().addAll(roots);
				return null;
			}
		});
		return all;
	}

	private static List<TestElement> elementsOf(ESLocalProject project) {
		final List<TestElement> all = new ArrayList<TestElement>();
		for (final TestElement element : project.getAllModelElementsByClass(TestElement.class)) {
			all.add(element);
		}
		// the set's order varies between runs; sort by the value written at creation so the
		// same elements are changed every time
		Collections.sort(all, new java.util.Comparator<TestElement>() {
			public int compare(TestElement a, TestElement b) {
				return Integer.compare(index(a), index(b));
			}
		});
		return all;
	}

	private static int index(TestElement element) {
		return Integer.parseInt(element.getStrings().get(0).substring("value ".length())); //$NON-NLS-1$
	}

	private void rename(ESLocalProject project, final List<TestElement> elements, final int count) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				for (int i = 0; i < count; i++) {
					elements.get(random.nextInt(elements.size())).setName("renamed " + nameCounter++); //$NON-NLS-1$
				}
				return null;
			}
		});
	}

	private void renameEach(ESLocalProject project, final List<TestElement> elements) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				for (final TestElement element : elements) {
					element.setName("renamed " + nameCounter++); //$NON-NLS-1$
				}
				return null;
			}
		});
	}

	private static Callable<Void> commit(final ESLocalProject project) {
		return new Callable<Void>() {
			public Void call() throws Exception {
				project.commit(new NullProgressMonitor());
				return null;
			}
		};
	}

	private static Callable<Void> update(final ESLocalProject project) {
		return new Callable<Void>() {
			public Void call() throws Exception {
				project.update(new NullProgressMonitor());
				return null;
			}
		};
	}

	/**
	 * Calls the fork's {@code sync} if it exists, otherwise update and then commit as a 1.9.0 client would.
	 */
	private static Callable<Void> sync(final ESLocalProject project) {
		return new Callable<Void>() {
			public Void call() throws Exception {
				Class<?> options;
				try {
					options = Class.forName("org.eclipse.emf.emfstore.client.ESSyncOptions", true, //$NON-NLS-1$
						ESLocalProject.class.getClassLoader());
				} catch (final ClassNotFoundException ex) {
					project.update(new NullProgressMonitor());
					project.commit(new NullProgressMonitor());
					return null;
				}
				final Method sync = ESLocalProject.class.getMethod("sync", options, //$NON-NLS-1$
					IProgressMonitor.class);
				sync.invoke(project, options.getConstructor().newInstance(), new NullProgressMonitor());
				return null;
			}
		};
	}

	private void measure(String scenario, boolean record, Callable<Void> work) throws Exception {
		final com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory
			.getThreadMXBean();
		final long thread = Thread.currentThread().getId();
		final Traffic before = proxy.snapshot();
		final long allocatedBefore = threads.getThreadAllocatedBytes(thread);
		final long totalBefore = threads.getTotalThreadAllocatedBytes();
		final long start = System.nanoTime();
		work.call();
		final long nanos = System.nanoTime() - start;
		final long allocated = threads.getThreadAllocatedBytes(thread) - allocatedBefore;
		final long total = threads.getTotalThreadAllocatedBytes() - totalBefore;
		final Traffic traffic = proxy.snapshot().minus(before);
		if (!record) {
			return;
		}
		List<Measurement> list = results.get(scenario);
		if (list == null) {
			list = new ArrayList<Measurement>();
			results.put(scenario, list);
		}
		list.add(new Measurement(nanos, traffic, allocated, total));
		if (Boolean.parseBoolean(setting("heapTrace", "false"))) { //$NON-NLS-1$ //$NON-NLS-2$
			System.out.println(String.format("HEAP %s %-14s round=%d used=%d", setting("label", "unnamed"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				scenario, list.size(), usedHeapAfterGc()));
		}
	}

	private Measurement last(String scenario) {
		final List<Measurement> list = results.get(scenario);
		return list.get(list.size() - 1);
	}

	/**
	 * Writes the class histogram of this JVM, after a full collection, with the JDK's {@code jcmd}.
	 */
	private static void writeHistogram(String name) throws IOException, InterruptedException {
		final File directory = new File(setting("histogram", null)); //$NON-NLS-1$
		directory.mkdirs();
		final File file = new File(directory, setting("label", "unnamed") + "-" + name + ".txt"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		final File jcmd = new File(System.getProperty("java.home"), "bin/jcmd"); //$NON-NLS-1$ //$NON-NLS-2$
		final Process process = new ProcessBuilder(jcmd.getPath(), String.valueOf(ProcessHandle.current().pid()),
			"GC.class_histogram").redirectErrorStream(true).redirectOutput(file).start(); //$NON-NLS-1$
		if (process.waitFor() != 0) {
			throw new IOException("jcmd failed, see " + file); //$NON-NLS-1$
		}
	}

	private static long usedHeapAfterGc() {
		final Runtime runtime = Runtime.getRuntime();
		for (int i = 0; i < 3; i++) {
			System.gc();
			try {
				Thread.sleep(50);
			} catch (final InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}
		return runtime.totalMemory() - runtime.freeMemory();
	}

	private Map<String, Summary> summarize() {
		final Map<String, Summary> summaries = new LinkedHashMap<String, Summary>();
		for (final Map.Entry<String, List<Measurement>> entry : results.entrySet()) {
			summaries.put(entry.getKey(), new Summary(entry.getValue()));
		}
		return summaries;
	}

	private static String editingDomain() {
		return ESWorkspaceProviderImpl.getInstance().getEditingDomain().getClass().getName();
	}

	/** Whether the workspace's editing domain is EMF's transactional one, found by name to need no import. */
	private static boolean isTransactional() {
		return implementsByName(ESWorkspaceProviderImpl.getInstance().getEditingDomain().getClass(),
			"org.eclipse.emf.transaction.TransactionalEditingDomain"); //$NON-NLS-1$
	}

	private static boolean implementsByName(Class<?> type, String name) {
		if (type == null) {
			return false;
		}
		if (name.equals(type.getName())) {
			return true;
		}
		for (final Class<?> i : type.getInterfaces()) {
			if (implementsByName(i, name)) {
				return true;
			}
		}
		return implementsByName(type.getSuperclass(), name);
	}

	private void report(int elements, int changes, int largeChanges, int repetitions,
		Map<String, Summary> summaries) throws IOException {
		final String label = setting("label", "unnamed"); //$NON-NLS-1$ //$NON-NLS-2$
		final String profile = setting("profile", "lan"); //$NON-NLS-1$ //$NON-NLS-2$
		final StringBuilder json = new StringBuilder();
		json.append("{\n  \"label\": \"").append(label).append("\",\n"); //$NON-NLS-1$ //$NON-NLS-2$
		json.append("  \"profile\": \"").append(profile).append("\",\n"); //$NON-NLS-1$ //$NON-NLS-2$
		json.append("  \"elements\": ").append(elements).append(",\n"); //$NON-NLS-1$ //$NON-NLS-2$
		json.append("  \"changes\": ").append(changes).append(",\n"); //$NON-NLS-1$ //$NON-NLS-2$
		json.append("  \"largeChanges\": ").append(largeChanges).append(",\n"); //$NON-NLS-1$ //$NON-NLS-2$
		json.append("  \"repetitions\": ").append(repetitions).append(",\n"); //$NON-NLS-1$ //$NON-NLS-2$
		json.append("  \"transactional\": ").append(isTransactional()).append(",\n"); //$NON-NLS-1$ //$NON-NLS-2$
		json.append("  \"scenarios\": {"); //$NON-NLS-1$
		String separator = "\n"; //$NON-NLS-1$
		for (final Map.Entry<String, Summary> entry : summaries.entrySet()) {
			final Summary s = entry.getValue();
			System.out.println(String.format(Locale.ROOT,
				"PERF %s %s %-14s time=%7.1fms roundTrips=%4d up=%9d down=%9d connections=%2d alloc=%11d allocJvm=%11d%s", //$NON-NLS-1$
				label, profile, entry.getKey(), s.medianMillis, s.roundTrips, s.bytesUp, s.bytesDown,
				s.connections, s.allocatedBytes, s.allocatedBytesJvm,
				s.retainedBytes < 0 ? "" : " retained=" + s.retainedBytes)); //$NON-NLS-1$ //$NON-NLS-2$
			json.append(separator).append("    \"").append(entry.getKey()).append("\": {") //$NON-NLS-1$ //$NON-NLS-2$
				.append(String.format(Locale.ROOT, "\"medianMillis\": %.2f", s.medianMillis)) //$NON-NLS-1$
				.append(", \"minMillis\": ").append(String.format(Locale.ROOT, "%.2f", s.minMillis)) //$NON-NLS-1$ //$NON-NLS-2$
				.append(", \"millis\": ").append(s.millis) //$NON-NLS-1$
				.append(", \"roundTrips\": ").append(s.roundTrips) //$NON-NLS-1$
				.append(", \"bytesUp\": ").append(s.bytesUp) //$NON-NLS-1$
				.append(", \"bytesDown\": ").append(s.bytesDown) //$NON-NLS-1$
				.append(", \"connections\": ").append(s.connections) //$NON-NLS-1$
				.append(", \"allocatedBytes\": ").append(s.allocatedBytes) //$NON-NLS-1$
				.append(", \"allocatedBytesJvm\": ").append(s.allocatedBytesJvm); //$NON-NLS-1$
			if (s.retainedBytes >= 0) {
				json.append(", \"retainedBytes\": ").append(s.retainedBytes); //$NON-NLS-1$
			}
			json.append('}');
			separator = ",\n"; //$NON-NLS-1$
		}
		json.append("\n  }\n}\n"); //$NON-NLS-1$
		final String output = setting("output", null); //$NON-NLS-1$
		if (output != null) {
			final File directory = new File(output);
			directory.mkdirs();
			final File file = new File(directory, "scenarios-" + label + "-" + profile + ".json"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			final Writer writer = new OutputStreamWriter(new java.io.FileOutputStream(file), StandardCharsets.UTF_8);
			try {
				writer.write(json.toString());
			} finally {
				writer.close();
			}
			System.out.println("PERF results written to " + file.getAbsolutePath()); //$NON-NLS-1$
		}
	}

	private static void checkLimits(Map<String, Summary> summaries) throws IOException {
		final String path = setting("limits", null); //$NON-NLS-1$
		if (path == null || path.trim().length() == 0) {
			return;
		}
		final Properties limits = new Properties();
		final InputStream in = new FileInputStream(path);
		try {
			limits.load(in);
		} finally {
			in.close();
		}
		final List<String> exceeded = new ArrayList<String>();
		final boolean transactional = isTransactional();
		for (final String name : limits.stringPropertyNames()) {
			final boolean onlyTransactional = name.endsWith(TRANSACTIONAL_LIMIT);
			if (onlyTransactional ? !transactional
				: transactional && limits.containsKey(name + TRANSACTIONAL_LIMIT)) {
				continue;
			}
			final String key = onlyTransactional ? name.substring(0, name.length() - TRANSACTIONAL_LIMIT.length())
				: name;
			final int dot = key.lastIndexOf('.');
			final Summary summary = summaries.get(key.substring(0, dot));
			assertTrue("Limit for an unknown scenario: " + key, summary != null); //$NON-NLS-1$
			final String metric = key.substring(dot + 1);
			final long limit = Long.parseLong(limits.getProperty(name).trim());
			final long value;
			if ("roundTrips".equals(metric)) { //$NON-NLS-1$
				value = summary.roundTrips;
			} else if ("bytes".equals(metric)) { //$NON-NLS-1$
				value = summary.bytesUp + summary.bytesDown;
			} else if ("connections".equals(metric)) { //$NON-NLS-1$
				value = summary.connections;
			} else if ("allocatedBytes".equals(metric)) { //$NON-NLS-1$
				value = summary.allocatedBytes;
			} else {
				throw new IllegalArgumentException("Unknown metric in " + key); //$NON-NLS-1$
			}
			if (value > limit) {
				exceeded.add(name + " = " + value + " > " + limit); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		Collections.sort(exceeded);
		assertEquals("Scenarios over their limits", Collections.emptyList(), exceeded); //$NON-NLS-1$
	}

	/**
	 * One run of one scenario.
	 */
	private static final class Measurement {
		private final long nanos;
		private final Traffic traffic;
		private final long allocatedBytes;
		private final long allocatedBytesJvm;
		private long retainedBytes = -1;

		Measurement(long nanos, Traffic traffic, long allocatedBytes, long allocatedBytesJvm) {
			this.nanos = nanos;
			this.traffic = traffic;
			this.allocatedBytes = allocatedBytes;
			this.allocatedBytesJvm = allocatedBytesJvm;
		}
	}

	/**
	 * All runs of one scenario: the median time, and the largest of each count.
	 */
	private static final class Summary {
		private final double medianMillis;
		private final double minMillis;
		/** The time of every round, in the order they ran. */
		private final List<Double> millis = new ArrayList<Double>();
		private long roundTrips;
		private long bytesUp;
		private long bytesDown;
		private long connections;
		private long allocatedBytes;
		private long allocatedBytesJvm;
		private long retainedBytes = -1;

		Summary(List<Measurement> measurements) {
			final List<Long> times = new ArrayList<Long>();
			final List<Long> allocations = new ArrayList<Long>();
			final List<Long> jvmAllocations = new ArrayList<Long>();
			final List<Long> retained = new ArrayList<Long>();
			for (final Measurement m : measurements) {
				times.add(m.nanos);
				millis.add(Math.round(m.nanos / 1e4) / 100.0);
				allocations.add(m.allocatedBytes);
				jvmAllocations.add(m.allocatedBytesJvm);
				if (m.retainedBytes >= 0) {
					retained.add(m.retainedBytes);
				}
				roundTrips = Math.max(roundTrips, m.traffic.getRoundTrips());
				bytesUp = Math.max(bytesUp, m.traffic.getBytesUp());
				bytesDown = Math.max(bytesDown, m.traffic.getBytesDown());
				connections = Math.max(connections, m.traffic.getConnections());
			}
			medianMillis = median(times) / 1e6;
			minMillis = Collections.min(times) / 1e6;
			allocatedBytes = (long) median(allocations);
			allocatedBytesJvm = (long) median(jvmAllocations);
			if (!retained.isEmpty()) {
				retainedBytes = (long) median(retained);
			}
		}

		private static double median(List<Long> values) {
			final List<Long> sorted = new ArrayList<Long>(values);
			Collections.sort(sorted);
			final int n = sorted.size();
			return n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
		}
	}
}
