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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.connection.http.ProjectEvents;
import org.eclipse.emf.emfstore.internal.server.exceptions.ServerKeyStoreException;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;

/**
 * What monitoring reads, in the text format of Prometheus. Anybody who reaches the port can read it, so it contains
 * numbers and the names of calls, but no names of users or projects.
 */
final class Metrics {

	private static final double NANOS = 1e9;

	private final StringBuilder out = new StringBuilder();

	private Metrics() {
	}

	static String write(Duration uptime, AccessControl accessControl, ProjectLeaseManager leases, Backups backups,
		Path home) throws IOException {
		final Metrics metrics = new Metrics();
		final ServerCalls calls = ServerCalls.getInstance();
		final Runtime runtime = Runtime.getRuntime();
		metrics.gauge("uptime_seconds", "Time since the server started", uptime.toSeconds()); //$NON-NLS-1$ //$NON-NLS-2$
		metrics.gauge("maintenance", "1 while the server refuses changes", calls.getMaintenance() == null ? 0 : 1); //$NON-NLS-1$ //$NON-NLS-2$
		metrics.gauge("changes_running", "Calls that change something", calls.getChanging()); //$NON-NLS-1$ //$NON-NLS-2$
		metrics.gauge("sessions", "Open sessions", accessControl.getLoginService().getActiveSessions().size()); //$NON-NLS-1$ //$NON-NLS-2$
		metrics.gauge("event_streams", "Clients that wait for news about a project", //$NON-NLS-1$ //$NON-NLS-2$
			ProjectEvents.getInstance().getCount());
		metrics.gauge("leases", "Projects a client is syncing", leases.getActive().size()); //$NON-NLS-1$ //$NON-NLS-2$
		metrics.gauge("leases_waiting", "Clients waiting for a project", leases.getWaitingCount()); //$NON-NLS-1$ //$NON-NLS-2$
		metrics.gauge("memory_used_bytes", "Used heap", runtime.totalMemory() - runtime.freeMemory()); //$NON-NLS-1$ //$NON-NLS-2$
		metrics.gauge("memory_max_bytes", "Largest heap", runtime.maxMemory()); //$NON-NLS-1$ //$NON-NLS-2$
		metrics.gauge("disk_free_bytes", "Free space for the server's data", //$NON-NLS-1$ //$NON-NLS-2$
			Files.getFileStore(home).getUsableSpace());
		metrics.gauge("disk_min_free_bytes", "With less free space the server refuses changes", //$NON-NLS-1$ //$NON-NLS-2$
			DiskSpace.getMinimum());
		final Instant latest = backups.getLatest();
		if (latest != null) {
			metrics.gauge("last_backup_timestamp_seconds", "When the latest backup was made", //$NON-NLS-1$ //$NON-NLS-2$
				latest.getEpochSecond());
		}
		if (BackupSchedule.getNext() != null) {
			metrics.gauge("backup_failed", "1 if the last planned backup failed", //$NON-NLS-1$ //$NON-NLS-2$
				BackupSchedule.getProblem() == null ? 0 : 1);
		}
		try {
			if (ServerKeyStoreManager.getInstance().getServerCertificate() instanceof X509Certificate certificate) {
				metrics.gauge("certificate_expiry_timestamp_seconds", "When the server's certificate expires", //$NON-NLS-1$ //$NON-NLS-2$
					certificate.getNotAfter().toInstant().getEpochSecond());
			}
		} catch (final ServerKeyStoreException ex) {
			throw new IOException(ex);
		}
		final Map<String, long[]> counters = calls.getCounters();
		metrics.head("calls_total", "Finished calls of clients", "counter"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		for (final Map.Entry<String, long[]> entry : counters.entrySet()) {
			metrics.line("calls_total", entry.getKey(), String.valueOf(entry.getValue()[0])); //$NON-NLS-1$
		}
		metrics.head("calls_failed_total", "Calls that ended with an error", "counter"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		for (final Map.Entry<String, long[]> entry : counters.entrySet()) {
			metrics.line("calls_failed_total", entry.getKey(), String.valueOf(entry.getValue()[1])); //$NON-NLS-1$
		}
		metrics.head("calls_seconds_total", "Time spent in calls", "counter"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		for (final Map.Entry<String, long[]> entry : counters.entrySet()) {
			metrics.line("calls_seconds_total", entry.getKey(), //$NON-NLS-1$
				String.format(Locale.ROOT, "%.6f", entry.getValue()[2] / NANOS)); //$NON-NLS-1$
		}
		return metrics.out.toString();
	}

	private void head(String name, String help, String type) {
		out.append("# HELP emfstore_").append(name).append(' ').append(help).append('\n'); //$NON-NLS-1$
		out.append("# TYPE emfstore_").append(name).append(' ').append(type).append('\n'); //$NON-NLS-1$
	}

	private void line(String name, String call, String value) {
		out.append("emfstore_").append(name).append("{call=\"").append(call).append("\"} ").append(value) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			.append('\n');
	}

	private void gauge(String name, String help, long value) {
		head(name, help, "gauge"); //$NON-NLS-1$
		out.append("emfstore_").append(name).append(' ').append(value).append('\n'); //$NON-NLS-1$
	}
}
