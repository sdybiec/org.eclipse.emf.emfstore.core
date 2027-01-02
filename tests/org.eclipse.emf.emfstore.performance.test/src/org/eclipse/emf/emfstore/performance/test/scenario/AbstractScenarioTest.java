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
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithServer;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.performance.test.scenario.LatencyProxy.Traffic;
import org.eclipse.emf.emfstore.server.ESConflict;
import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.junit.AfterClass;
import org.junit.BeforeClass;

/**
 * Measures client operations against a real server through a {@link LatencyProxy}, reports them as JSON and compares
 * them with limits. See {@link ScenarioPerformanceTest} for the settings. Like the tests that use it, this class runs
 * unchanged on EMFStore 1.9.0.
 */
abstract class AbstractScenarioTest extends ESTestWithServer {

	/** A limit whose name ends like this replaces the plain one when the workspace uses a transactional editing domain. */
	private static final String TRANSACTIONAL_LIMIT = ".ted"; //$NON-NLS-1$

	private static final String PREFIX = "emfstore.perf."; //$NON-NLS-1$

	static LatencyProxy proxy;

	private final Map<String, List<Measurement>> results = new LinkedHashMap<String, List<Measurement>>();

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

	protected static String setting(String name, String defaultValue) {
		return System.getProperty(PREFIX + name, defaultValue);
	}

	protected static int intSetting(String name, int defaultValue) {
		return Integer.parseInt(setting(name, String.valueOf(defaultValue)));
	}

	/** Resolves every conflict for the local side. */
	protected static final class KeepMine implements ESUpdateCallback {
		private int conflicts;

		int getConflicts() {
			return conflicts;
		}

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

	protected static Callable<Void> commit(final ESLocalProject project) {
		return new Callable<Void>() {
			public Void call() throws Exception {
				project.commit(new NullProgressMonitor());
				return null;
			}
		};
	}

	protected static Callable<Void> update(final ESLocalProject project) {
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
	protected static Callable<Void> sync(final ESLocalProject project) {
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

	protected void measure(String scenario, boolean record, Callable<Void> work) throws Exception {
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

	Measurement last(String scenario) {
		final List<Measurement> list = results.get(scenario);
		return list.get(list.size() - 1);
	}

	protected static long usedHeapAfterGc() {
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

	/** Records the sum of some measurements under a name of its own. */
	protected void recordTotal(String scenario, List<Measurement> parts) {
		long nanos = 0;
		long allocated = 0;
		long allocatedJvm = 0;
		long roundTrips = 0;
		long up = 0;
		long down = 0;
		long connections = 0;
		for (final Measurement part : parts) {
			nanos += part.nanos;
			allocated += part.allocatedBytes;
			allocatedJvm += part.allocatedBytesJvm;
			roundTrips += part.traffic.getRoundTrips();
			up += part.traffic.getBytesUp();
			down += part.traffic.getBytesDown();
			connections += part.traffic.getConnections();
		}
		List<Measurement> list = results.get(scenario);
		if (list == null) {
			list = new ArrayList<Measurement>();
			results.put(scenario, list);
		}
		list.add(new Measurement(nanos, new Traffic(roundTrips, up, down, connections), allocated,
			allocatedJvm));
	}

	protected Map<String, Summary> summarize() {
		final Map<String, Summary> summaries = new LinkedHashMap<String, Summary>();
		for (final Map.Entry<String, List<Measurement>> entry : results.entrySet()) {
			summaries.put(entry.getKey(), new Summary(entry.getValue()));
		}
		return summaries;
	}

	protected static String editingDomain() {
		return ESWorkspaceProviderImpl.getInstance().getEditingDomain().getClass().getName();
	}

	/** Whether the workspace's editing domain is EMF's transactional one, found by name to need no import. */
	protected static boolean isTransactional() {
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

	protected void report(Map<String, ? extends Number> settings, Map<String, Summary> summaries) throws IOException {
		final String label = setting("label", "unnamed"); //$NON-NLS-1$ //$NON-NLS-2$
		final String profile = setting("profile", "lan"); //$NON-NLS-1$ //$NON-NLS-2$
		final StringBuilder json = new StringBuilder();
		json.append("{\n  \"label\": \"").append(label).append("\",\n"); //$NON-NLS-1$ //$NON-NLS-2$
		json.append("  \"profile\": \"").append(profile).append("\",\n"); //$NON-NLS-1$ //$NON-NLS-2$
		for (final Map.Entry<String, ? extends Number> entry : settings.entrySet()) {
			json.append("  \"").append(entry.getKey()).append("\": ").append(entry.getValue()).append(",\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		}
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

	protected static void checkLimits(Map<String, Summary> summaries) throws IOException {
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
	static final class Measurement {
		private final long nanos;
		private final Traffic traffic;
		private final long allocatedBytes;
		private final long allocatedBytesJvm;
		long retainedBytes = -1;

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
	static final class Summary {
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
