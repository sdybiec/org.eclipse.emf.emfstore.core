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
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;

/**
 * Backs up the server every day at fixed times. A backup that was missed because the server didn't run is made up for soon
 * after the start, and one that failed is tried again every hour.
 */
public final class BackupSchedule {

	private static final Duration RETRY = Duration.ofHours(1);
	private static final int CHECK_SECONDS = 20;
	private static final int STOP_SECONDS = 30;
	private static final String KEEP_DEFAULT = "14"; //$NON-NLS-1$

	private static volatile BackupSchedule instance;

	private final List<LocalTime> times;
	private final long keep;
	private final Backups backups;
	private final AuditLog audit;
	private final ScheduledExecutorService executor;
	private Instant lastAttempt;
	private String problem;

	private BackupSchedule(List<LocalTime> times, long keep, Backups backups, AuditLog audit) {
		this.times = times;
		this.keep = keep;
		this.backups = backups;
		this.audit = audit;
		executor = Executors.newSingleThreadScheduledExecutor(task -> {
			final Thread thread = new Thread(task, "emfstore-backup"); //$NON-NLS-1$
			thread.setDaemon(true);
			return thread;
		});
	}

	/**
	 * Starts the schedule, if one is configured.
	 *
	 * @param backups the backups
	 * @param audit where backups are recorded
	 * @throws IOException if the configuration is wrong
	 */
	public static void start(Backups backups, AuditLog audit) throws IOException {
		final String configured = ServerConfiguration.getAdminSetting(ServerConfiguration.ADMIN_BACKUP_TIME, null);
		if (configured == null) {
			return;
		}
		final BackupSchedule result = new BackupSchedule(parse(configured),
			parseKeep(ServerConfiguration.getAdminSetting(ServerConfiguration.ADMIN_BACKUP_KEEP, KEEP_DEFAULT)), backups,
			audit);
		instance = result;
		result.executor.scheduleWithFixedDelay(result::runIfDue, CHECK_SECONDS / 4, CHECK_SECONDS, TimeUnit.SECONDS);
		ModelUtil.logInfo("Backups are made every day at " + configured + ", " + ZoneId.systemDefault() //$NON-NLS-1$ //$NON-NLS-2$
			+ " time. The latest " + result.keep + " are kept."); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/** Stops the schedule. */
	public static void stop() {
		final BackupSchedule stopped = instance;
		instance = null;
		if (stopped != null) {
			stopped.executor.shutdownNow();
			try {
				stopped.executor.awaitTermination(STOP_SECONDS, TimeUnit.SECONDS);
			} catch (final InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}
	}

	/**
	 * Returns when the next backup is planned.
	 *
	 * @return the time, or <code>null</code> without a schedule
	 */
	static Instant getNext() {
		final BackupSchedule schedule = instance;
		return schedule == null ? null : getNext(schedule.times, Instant.now(), ZoneId.systemDefault());
	}

	/**
	 * Returns why the last planned backup failed.
	 *
	 * @return the reason, or <code>null</code> if it didn't fail or a later one succeeded
	 */
	static String getProblem() {
		final BackupSchedule schedule = instance;
		return schedule == null ? null : schedule.findProblem();
	}

	private synchronized String findProblem() {
		if (problem != null) {
			try {
				final Instant latest = backups.getLatest();
				if (latest != null && latest.isAfter(lastAttempt)) {
					problem = null;
				}
			} catch (final IOException ex) {
				return ex.toString();
			}
		}
		return problem;
	}

	// BEGIN SUPRESS CATCH EXCEPTION
	private void runIfDue() {
		String target = null;
		String result = "ok"; //$NON-NLS-1$
		try {
			final Instant now = Instant.now();
			synchronized (this) {
				if (!isDue(times, now, ZoneId.systemDefault(), backups.getLatest(), lastAttempt)) {
					return;
				}
				lastAttempt = now;
			}
			final Map<String, Object> answer = backups.create(keep);
			target = Json.write(answer);
			setProblem(null);
			if (answer.get("warning") != null) { //$NON-NLS-1$
				ModelUtil.logWarning("The planned backup has a problem: " + answer.get("warning")); //$NON-NLS-1$ //$NON-NLS-2$
			}
		} catch (final Exception ex) {
			if (instance != this) {
				// the server stops
				return;
			}
			result = ex.getMessage() == null ? ex.toString() : ex.getMessage();
			setProblem(result);
			ModelUtil.logException("The planned backup failed. It is tried again in an hour.", ex); //$NON-NLS-1$
		}
		audit.record("schedule", "backups", target, result); //$NON-NLS-1$ //$NON-NLS-2$
	}
	// END SUPRESS CATCH EXCEPTION

	private synchronized void setProblem(String problem) {
		this.problem = problem;
	}

	/**
	 * Says whether a backup has to be made now.
	 *
	 * @param times the times of the day
	 * @param now the current time
	 * @param zone the time zone
	 * @param latest when the latest backup was made, or <code>null</code>
	 * @param lastAttempt when this server last tried, or <code>null</code>
	 * @return <code>true</code> if there was no backup since the last planned time, and no attempt within the last hour
	 */
	public static boolean isDue(List<LocalTime> times, Instant now, ZoneId zone, Instant latest, Instant lastAttempt) {
		Instant planned = Instant.MIN;
		final LocalDate today = LocalDate.ofInstant(now, zone);
		for (final LocalTime time : times) {
			for (int days = 0; days <= 1; days++) {
				final Instant candidate = today.minusDays(days).atTime(time).atZone(zone).toInstant();
				if (!candidate.isAfter(now) && candidate.isAfter(planned)) {
					planned = candidate;
				}
			}
		}
		if (latest != null && !latest.isBefore(planned)) {
			return false;
		}
		return lastAttempt == null || lastAttempt.isBefore(planned) || !lastAttempt.plus(RETRY).isAfter(now);
	}

	private static Instant getNext(List<LocalTime> times, Instant now, ZoneId zone) {
		Instant next = Instant.MAX;
		final LocalDate today = LocalDate.ofInstant(now, zone);
		for (final LocalTime time : times) {
			for (int days = 0; days <= 1; days++) {
				final Instant candidate = today.plusDays(days).atTime(time).atZone(zone).toInstant();
				if (candidate.isAfter(now) && candidate.isBefore(next)) {
					next = candidate;
				}
			}
		}
		return next;
	}

	/**
	 * Reads times of the day.
	 *
	 * @param text such as <code>02:15</code> or <code>02:15, 14:15</code>
	 * @return the times
	 * @throws IOException if they can't be read
	 */
	public static List<LocalTime> parse(String text) throws IOException {
		final List<LocalTime> result = new ArrayList<LocalTime>();
		for (final String time : text.split(",", -1)) { //$NON-NLS-1$
			try {
				result.add(LocalTime.parse(time.trim()));
			} catch (final DateTimeException ex) {
				throw new IOException(ServerConfiguration.ADMIN_BACKUP_TIME + " has to be a time such as 02:15, or several " //$NON-NLS-1$
					+ "separated by commas, not " + text + '.', ex); //$NON-NLS-1$
			}
		}
		return result;
	}

	private static long parseKeep(String text) throws IOException {
		if (!text.matches("\\d{1,6}") || Integer.parseInt(text) == 0) { //$NON-NLS-1$
			throw new IOException(
				ServerConfiguration.ADMIN_BACKUP_KEEP + " has to be a number of at least 1, not " + text + '.'); //$NON-NLS-1$
		}
		return Integer.parseInt(text);
	}
}
