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
package org.eclipse.emf.emfstore.internal.server.admin;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.admin.Secrets;
import org.eclipse.emf.emfstore.internal.server.EnvironmentSettings;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * Collects what is needed to find out why a server doesn't work as expected. It contains no passwords, sessions or models, but
 * names of users and projects.
 */
final class Diagnosis {

	private static final int MAX_LOG = 2 * 1024 * 1024;
	private static final int MAX_LOGS = 3;
	private static final int AUDIT = 200;
	private static final List<String> SYSTEM = List.of("java.version", "java.vendor", "java.vm.name", "os.name", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		"os.version", "os.arch", "user.timezone", "file.encoding", "native.encoding", "user.language"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

	private Diagnosis() {
	}

	/**
	 * Collects the information. What can't be read is replaced by the reason, because this is for servers with problems.
	 *
	 * @param operations reads what the command line shows
	 * @param accessControl the server's access control
	 * @param leases the leases
	 * @param backups the backups
	 * @param home the server's folder
	 * @return the contents of text files by their names
	 */
	static Map<String, Object> create(AdminOperations operations, AccessControl accessControl, ProjectLeaseManager leases,
		Backups backups, Path home) {
		final Map<String, Object> result = Json.object();
		for (final String name : List.of("status", "projects", "leases", "backups", "storage", "trash", "certificate", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
			"audit")) { //$NON-NLS-1$
			add(result, name + ".json", () -> Json.write(operations.get("/admin/" + name, AUDIT))); //$NON-NLS-1$ //$NON-NLS-2$
		}
		add(result, "metrics.txt", //$NON-NLS-1$
			() -> Metrics.write(operations.getUptime(), accessControl, leases, backups, home));
		add(result, "settings.txt", Diagnosis::getSettings); //$NON-NLS-1$
		add(result, "system.txt", Diagnosis::getSystem); //$NON-NLS-1$
		add(result, "bundles.txt", Diagnosis::getBundles); //$NON-NLS-1$
		add(result, "threads.txt", Diagnosis::getThreads); //$NON-NLS-1$
		add(result, "logs.txt", () -> { //$NON-NLS-1$
			final File log = Platform.getLogFileLocation().toFile();
			// Equinox renames full logs to .bak_0.log and so on
			final File[] files = log.getParentFile()
				.listFiles((folder, name) -> name.equals(log.getName()) || name.matches("\\.bak_\\d+\\.log")); //$NON-NLS-1$
			if (files == null || files.length == 0) {
				return "There is no log in " + log.getParent() + '\n'; //$NON-NLS-1$
			}
			Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
			for (int i = 0; i < Math.min(MAX_LOGS, files.length); i++) {
				final File file = files[i];
				add(result, "log/" + (i + 1) + ".log", () -> readEnd(file)); //$NON-NLS-1$ //$NON-NLS-2$
			}
			return "The end of the latest logs in " + log.getParent() + ", the latest first\n"; //$NON-NLS-1$ //$NON-NLS-2$
		});
		return result;
	}

	private static void add(Map<String, Object> result, String name, Content content) {
		// BEGIN SUPRESS CATCH EXCEPTION
		try {
			result.put(name, content.read());
		} catch (final Exception ex) {
			// END SUPRESS CATCH EXCEPTION
			result.put(name, "Could not be read: " + ex); //$NON-NLS-1$
		}
	}

	private static String getSettings() {
		final StringBuilder result = new StringBuilder(Secrets.describe(ServerConfiguration.getProperties()));
		for (final String name : new TreeSet<String>(ServerConfiguration.getProperties().stringPropertyNames())) {
			if (EnvironmentSettings.getVariable(name) != null) {
				result.append("# ").append(name).append(" comes from ").append(EnvironmentSettings.getVariable(name)) //$NON-NLS-1$ //$NON-NLS-2$
					.append('\n');
			}
		}
		for (final String name : new TreeSet<String>(System.getProperties().stringPropertyNames())) {
			if (name.startsWith("emfstore.")) { //$NON-NLS-1$
				result.append("# ").append(name).append(" is a system property, too\n"); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return result.toString();
	}

	private static String getSystem() {
		final StringBuilder result = new StringBuilder();
		for (final String name : SYSTEM) {
			result.append(name).append(" = ").append(System.getProperty(name)).append('\n'); //$NON-NLS-1$
		}
		final Runtime runtime = Runtime.getRuntime();
		return result.append("processors = ").append(runtime.availableProcessors()).append("\nmaximal memory = ") //$NON-NLS-1$ //$NON-NLS-2$
			.append(runtime.maxMemory()).append("\nused memory = ").append(runtime.totalMemory() - runtime.freeMemory()) //$NON-NLS-1$
			.append('\n').toString();
	}

	private static String getBundles() {
		final TreeSet<String> result = new TreeSet<String>();
		for (final Bundle bundle : FrameworkUtil.getBundle(Diagnosis.class).getBundleContext().getBundles()) {
			result.add(bundle.getSymbolicName() + ' ' + bundle.getVersion()
				+ (bundle.getState() == Bundle.INSTALLED ? " (not resolved)" : "")); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return String.join("\n", result) + '\n'; //$NON-NLS-1$
	}

	private static String getThreads() {
		final StringBuilder result = new StringBuilder();
		for (final ThreadInfo thread : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
			result.append('"').append(thread.getThreadName()).append("\" ").append(thread.getThreadState()); //$NON-NLS-1$ //$NON-NLS-2$
			if (thread.getLockName() != null) {
				result.append(" on ").append(thread.getLockName()); //$NON-NLS-1$
			}
			if (thread.getLockOwnerName() != null) {
				result.append(" held by \"").append(thread.getLockOwnerName()).append('"'); //$NON-NLS-1$
			}
			result.append('\n');
			for (final StackTraceElement element : thread.getStackTrace()) {
				result.append("	at ").append(element).append('\n'); //$NON-NLS-1$
			}
			for (final LockInfo lock : thread.getLockedMonitors()) {
				result.append("	holds ").append(lock).append('\n'); //$NON-NLS-1$
			}
			result.append('\n');
		}
		return result.toString();
	}

	private static String readEnd(File file) throws IOException {
		try (RandomAccessFile in = new RandomAccessFile(file, "r")) { //$NON-NLS-1$
			final long start = Math.max(0, in.length() - MAX_LOG);
			in.seek(start);
			final byte[] data = new byte[(int) (in.length() - start)];
			in.readFully(data);
			return new String(data, StandardCharsets.UTF_8);
		}
	}

	/** Reads one of the texts. */
	private interface Content {
		String read() throws Exception;
	}
}
