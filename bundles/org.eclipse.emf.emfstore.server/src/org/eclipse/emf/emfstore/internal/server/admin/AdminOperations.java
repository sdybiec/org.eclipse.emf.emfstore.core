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
import java.security.GeneralSecurityException;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.server.AdminEmfStore;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.LoginService;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.exceptions.ServerKeyStoreException;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.versioning.LogMessage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Version;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * What the administration interface can do.
 */
class AdminOperations {

	static final int BAD_REQUEST = 400;
	static final int NOT_FOUND = 404;
	static final int CONFLICT = 409;
	private static final long MAX_WAIT_SECONDS = 3600;
	private static final long DEFAULT_WAIT_SECONDS = 30;
	private static final int MAX_AUDIT = 1000;
	private static final long MAX_DAYS = 36500;

	private final EMFStoreController controller;
	private final AccessControl accessControl;
	private final ServerSpace serverSpace;
	private final AdminUsers users;
	private final CertificateUser certificateUser;
	private final ProjectLeaseManager leases;
	private final AuditLog audit;
	private final Backups backups;
	private final Path home;
	private final Trash trash;
	private final StoredProjects storedProjects;
	private final StorageConverter storageConverter;
	private final Instant started = Instant.now().truncatedTo(ChronoUnit.SECONDS);

	// BEGIN COMPLEX CODE
	AdminOperations(EMFStoreController controller, AdminEmfStore adminEmfStore, ProjectLeaseManager leases,
		AuditLog audit, Backups backups, Path home, CertificateUser certificateUser) {
		this.controller = controller;
		this.leases = leases;
		this.audit = audit;
		this.backups = backups;
		this.home = home;
		accessControl = controller.getAccessControl();
		serverSpace = controller.getServerSpace();
		this.certificateUser = certificateUser;
		users = new AdminUsers(accessControl, serverSpace, adminEmfStore);
		trash = new Trash(home, serverSpace);
		storedProjects = new StoredProjects(home, serverSpace, backups, trash, leases);
		storageConverter = new StorageConverter(home, serverSpace);
	}

	/**
	 * Reads something.
	 *
	 * @param path the path
	 * @param limit how many entries of the audit log
	 * @return the answer, or <code>null</code> if there is no such path
	 * @throws IOException if reading fails
	 */
	Object get(String path, int limit) throws IOException {
		switch (path) {
		case "/admin/status": //$NON-NLS-1$
			return getStatus();
		case "/admin/projects": //$NON-NLS-1$
			return getProjects();
		case "/admin/users": //$NON-NLS-1$
			return users.getUsers();
		case "/admin/groups": //$NON-NLS-1$
			return users.getGroups();
		case "/admin/certificate": //$NON-NLS-1$
			return getCertificate();
		case "/admin/sessions": //$NON-NLS-1$
			return getSessions();
		case "/admin/leases": //$NON-NLS-1$
			return getLeases();
		case "/admin/backups": //$NON-NLS-1$
			return backups.list();
		case "/admin/storage": //$NON-NLS-1$
			return new StorageReport(home, serverSpace, true).create(backups.getBytes());
		case "/admin/trash": //$NON-NLS-1$
			return trash.list();
		case "/admin/diagnosis": //$NON-NLS-1$
			return Diagnosis.create(this, accessControl, leases, backups, home);
		case "/admin/audit": //$NON-NLS-1$
			return audit.latest(Math.min(limit, MAX_AUDIT));
		default:
			return null;
		}
	}

	/**
	 * Changes something.
	 *
	 * @param path the path
	 * @param body the arguments
	 * @param user who asks
	 * @return the answer, or <code>null</code> if there is no such path
	 * @throws AdminException if the request is refused
	 * @throws ESException if the server refuses the change
	 * @throws IOException if reading or writing fails
	 * @throws InterruptedException if the server is stopped meanwhile
	 */
	Object post(String path, Map<String, Object> body, AdminUser user)
		throws AdminException, ESException, IOException, InterruptedException {
		switch (path) {
		case "/admin/maintenance": //$NON-NLS-1$
			return setMaintenance(body);
		case "/admin/backups": //$NON-NLS-1$
			return backups.create(number(body, "keep")); //$NON-NLS-1$
		case "/admin/sessions/end": //$NON-NLS-1$
			return endSession(text(body, "session")); //$NON-NLS-1$
		case "/admin/leases/release": //$NON-NLS-1$
			if (!leases.releaseProject(text(body, "project"))) { //$NON-NLS-1$
				throw new AdminException(NOT_FOUND, "Nobody holds the lease of this project."); //$NON-NLS-1$
			}
			return Json.object("released", body.get("project")); //$NON-NLS-1$ //$NON-NLS-2$
		case "/admin/history/trim": //$NON-NLS-1$
			return trimHistory(body);
		case "/admin/storage/convert": //$NON-NLS-1$
			return storageConverter.convert(flag(body, "all") ? null : text(body, "project")); //$NON-NLS-1$ //$NON-NLS-2$
		case "/admin/trash/restore": //$NON-NLS-1$
			final String entry = text(body, "entry"); //$NON-NLS-1$
			return StoredProjects.runAlone(() -> trash.restore(entry));
		case "/admin/trash/purge": //$NON-NLS-1$
			// everything has to be asked for on purpose
			return Json.object("deleted", trash.purge(flag(body, "all") ? null : text(body, "entry"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "/admin/projects/restore": //$NON-NLS-1$
			return storedProjects.restore(text(body, "backup"), text(body, "project"), flag(body, "copy"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				optional(body, "name"), flag(body, "force")); //$NON-NLS-1$ //$NON-NLS-2$
		case "/admin/check": //$NON-NLS-1$
			return storedProjects.check(optional(body, "project"), optional(body, "backup")); //$NON-NLS-1$ //$NON-NLS-2$
		case "/admin/shutdown": //$NON-NLS-1$
			return shutdown(waitSeconds(body));
		case "/admin/certificate/prepare": //$NON-NLS-1$
			return prepareCertificate(body);
		case "/admin/certificate/switch": //$NON-NLS-1$
			return switchCertificate(flag(body, "deleteOldKeys")); //$NON-NLS-1$
		default:
			return users.post(path, body, user);
		}
	}
	// END COMPLEX CODE

	// ---- arguments

	static String text(Map<String, Object> body, String name) throws AdminException {
		final Object value = body.get(name);
		if (!(value instanceof String) || ((String) value).isBlank()) {
			throw new AdminException(BAD_REQUEST, "The argument " + name + " is missing."); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return (String) value;
	}

	static String optional(Map<String, Object> body, String name) throws AdminException {
		return body.get(name) == null ? null : text(body, name);
	}

	private static Long number(Map<String, Object> body, String name) throws AdminException {
		final Object value = body.get(name);
		if (value != null && (!(value instanceof Long) || (Long) value < 0)) {
			throw new AdminException(BAD_REQUEST, "The argument " + name + " has to be a number."); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return (Long) value;
	}

	static boolean flag(Map<String, Object> body, String name) throws AdminException {
		final Object value = body.get(name);
		if (value != null && !(value instanceof Boolean)) {
			throw new AdminException(BAD_REQUEST, "The argument " + name + " has to be true or false."); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return Boolean.TRUE.equals(value);
	}

	private static long waitSeconds(Map<String, Object> body) throws AdminException {
		final Long wait = number(body, "wait"); //$NON-NLS-1$
		return wait == null ? DEFAULT_WAIT_SECONDS : Math.min(wait, MAX_WAIT_SECONDS);
	}

	// ---- the certificate

	/** Whatever presents the server's certificate. */
	interface CertificateUser {
		/** Uses the current certificate from now on. */
		void reload() throws IOException, ESException;
	}

	private static Map<String, Object> getCertificate() throws IOException {
		final ServerKeyStoreManager keys = ServerKeyStoreManager.getInstance();
		final Map<String, Object> result = Json.object();
		try {
			describe(result, keys.getServerCertificate(), "fingerprint", "expires"); //$NON-NLS-1$ //$NON-NLS-2$
			result.put("file", ServerKeyStoreManager.getCertificateFile().getPath()); //$NON-NLS-1$
			describe(result, keys.getNextCertificate(), "next", "nextExpires"); //$NON-NLS-1$ //$NON-NLS-2$
			result.put("nextFile", keys.getNextCertificate() == null ? null //$NON-NLS-1$
				: ServerKeyStoreManager.getNextCertificateFile().getPath());
			result.put("oldKeys", keys.getOldKeys().size()); //$NON-NLS-1$
		} catch (final GeneralSecurityException | ServerKeyStoreException ex) {
			throw new IOException(ex);
		}
		return result;
	}

	private static void describe(Map<String, Object> result, Certificate certificate, String fingerprint, String expires)
		throws GeneralSecurityException {
		result.put(fingerprint, certificate == null ? null : ServerKeyStoreManager.getFingerprint(certificate));
		result.put(expires, certificate instanceof X509Certificate
			? ((X509Certificate) certificate).getNotAfter().toInstant()
			: null);
	}

	private static Map<String, Object> prepareCertificate(Map<String, Object> body)
		throws AdminException, ESException, IOException {
		final String hosts = optional(body, "hosts"); //$NON-NLS-1$
		ServerKeyStoreManager.getInstance().prepareNextCertificate(
			hosts == null ? Collections.emptyList() : Arrays.asList(hosts.trim().split("\\s*,\\s*"))); //$NON-NLS-1$
		return getCertificate();
	}

	private Map<String, Object> switchCertificate(boolean deleteOldKeys) throws AdminException, ESException, IOException {
		final ServerKeyStoreManager keys = ServerKeyStoreManager.getInstance();
		if (keys.getNextCertificate() == null) {
			throw new AdminException(CONFLICT, "No certificate is prepared."); //$NON-NLS-1$
		}
		keys.useNextCertificate();
		certificateUser.reload();
		if (deleteOldKeys) {
			keys.deleteOldKeys();
		}
		return getCertificate();
	}

	// ---- the server

	private Map<String, Object> getStatus() throws IOException {
		final ServerCalls calls = ServerCalls.getInstance();
		final Runtime runtime = Runtime.getRuntime();
		final Map<String, Object> status = Json.object();
		status.put("version", ServerConfiguration.getServerVersion()); //$NON-NLS-1$
		status.put("home", home); //$NON-NLS-1$
		status.put("started", started); //$NON-NLS-1$
		status.put("uptimeSeconds", getUptime().toSeconds()); //$NON-NLS-1$
		status.put("acceptsChanges", calls.getMaintenance() == null && !calls.isDiskFull()); //$NON-NLS-1$
		status.put("maintenance", calls.getMaintenance()); //$NON-NLS-1$
		status.put("changesRunning", calls.getChanging()); //$NON-NLS-1$
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			status.put("projects", serverSpace.getProjects().size()); //$NON-NLS-1$
			status.put("users", serverSpace.getUsers().size()); //$NON-NLS-1$
		}
		status.put("sessions", accessControl.getLoginService().getActiveSessions().size()); //$NON-NLS-1$
		status.put("leases", leases.getActive().size()); //$NON-NLS-1$
		status.put("waitingForLeases", leases.getWaitingCount()); //$NON-NLS-1$
		status.put("memoryUsedBytes", runtime.totalMemory() - runtime.freeMemory()); //$NON-NLS-1$
		status.put("memoryMaxBytes", runtime.maxMemory()); //$NON-NLS-1$
		status.put("diskFreeBytes", Files.getFileStore(home).getUsableSpace()); //$NON-NLS-1$
		status.put("diskMinFreeBytes", DiskSpace.getMinimum()); //$NON-NLS-1$
		status.put("lastBackup", backups.getLatest()); //$NON-NLS-1$
		status.put("nextBackup", BackupSchedule.getNext()); //$NON-NLS-1$
		status.put("backupProblem", BackupSchedule.getProblem()); //$NON-NLS-1$
		status.put("passwords", getPolicy()); //$NON-NLS-1$
		status.put("certificateExpires", getCertificate().get("expires")); //$NON-NLS-1$ //$NON-NLS-2$
		return status;
	}

	Duration getUptime() {
		return Duration.between(started, Instant.now());
	}

	private Map<String, Object> setMaintenance(Map<String, Object> body) throws AdminException, InterruptedException {
		final ServerCalls calls = ServerCalls.getInstance();
		if (!(body.get("on") instanceof Boolean)) { //$NON-NLS-1$
			throw new AdminException(BAD_REQUEST, "The argument on has to be true or false."); //$NON-NLS-1$
		}
		final long wait = waitSeconds(body);
		if (!(Boolean) body.get("on")) { //$NON-NLS-1$
			calls.setMaintenance(null);
			return Json.object("maintenance", false); //$NON-NLS-1$
		}
		final Object message = body.get("message"); //$NON-NLS-1$
		calls.setMaintenance(message == null
			? "The server is in maintenance and accepts no changes. Your changes are kept; try again later." //$NON-NLS-1$
			: message.toString());
		final boolean quiet = calls.awaitQuiet(wait * 1000);
		return Json.object("maintenance", true, "quiet", quiet, "changesRunning", calls.getChanging(), "leases", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			leases.getActive().size());
	}

	private Map<String, Object> shutdown(final long seconds) {
		final Thread thread = new Thread(() -> {
			try {
				// time for the answer
				Thread.sleep(200);
			} catch (final InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			controller.stopGracefully(seconds * 1000);
		}, "emfstore-shutdown"); //$NON-NLS-1$
		thread.start();
		return Json.object("stopping", true, "waitSeconds", seconds); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private Map<String, Object> trimHistory(Map<String, Object> body) throws AdminException, ESException, IOException {
		final Long days = number(body, "keepDays"); //$NON-NLS-1$
		if (days != null && days > MAX_DAYS) {
			throw new AdminException(BAD_REQUEST, "The argument keepDays is too large."); //$NON-NLS-1$
		}
		final HistoryTrimmer.Limits limits = new HistoryTrimmer.Limits(days, number(body, "keepVersions"), //$NON-NLS-1$
			flag(body, "force")); //$NON-NLS-1$
		// the project has to be left out on purpose
		final String project = Boolean.TRUE.equals(body.get("all")) ? null : text(body, "project"); //$NON-NLS-1$ //$NON-NLS-2$
		final boolean run = flag(body, "run"); //$NON-NLS-1$
		return Json.object("deleted", run, "projects", //$NON-NLS-1$ //$NON-NLS-2$
			new HistoryTrimmer(serverSpace, new ClientPositions(home, serverSpace)).trim(project, limits, run));
	}

	private List<Object> getProjects() {
		final List<Object> result = new ArrayList<Object>();
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			for (final ProjectHistory project : serverSpace.getProjects()) {
				final Version last = project.getLastVersion();
				final LogMessage message = last == null ? null : last.getLogMessage();
				result.add(Json.object("name", project.getProjectName(), //$NON-NLS-1$
					"id", project.getProjectId().getId(), //$NON-NLS-1$
					"version", last == null ? null : last.getPrimarySpec().getIdentifier(), //$NON-NLS-1$
					"branches", project.getBranches().size(), //$NON-NLS-1$
					"changed", message == null || message.getDate() == null ? null //$NON-NLS-1$
						: message.getDate().toInstant().truncatedTo(ChronoUnit.SECONDS),
					"by", message == null ? null : message.getAuthor())); //$NON-NLS-1$
			}
		}
		return result;
	}

	private List<Object> getSessions() {
		final List<Object> result = new ArrayList<Object>();
		for (final LoginService.ActiveSession session : accessControl.getLoginService().getActiveSessions()) {
			result.add(Json.object("session", session.handle(), "user", session.user(), //$NON-NLS-1$ //$NON-NLS-2$
				"lastActive", session.lastActive().truncatedTo(ChronoUnit.SECONDS))); //$NON-NLS-1$
		}
		return result;
	}

	private Map<String, Object> endSession(String handle) throws AdminException {
		final String user = accessControl.getLoginService().endSession(handle);
		if (user == null) {
			throw new AdminException(NOT_FOUND, "There is no session " + handle + '.'); //$NON-NLS-1$
		}
		return Json.object("ended", handle, "user", user); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private List<Object> getLeases() {
		final List<Object> result = new ArrayList<Object>();
		for (final ProjectLeaseManager.ActiveLease lease : leases.getActive()) {
			result.add(Json.object("project", lease.projectId(), "name", getProjectName(serverSpace, lease.projectId()), //$NON-NLS-1$ //$NON-NLS-2$
				"user", accessControl.getLoginService().getUserName(lease.sessionId()), //$NON-NLS-1$
				"endsInMs", lease.endsInMs(), "waiting", lease.waiting())); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return result;
	}

	/** Returns the name of a project, or <code>null</code> if there is none with the id. */
	static String getProjectName(ServerSpace serverSpace, String id) {
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			for (final ProjectHistory project : serverSpace.getProjects()) {
				if (project.getProjectId().getId().equals(id)) {
					return project.getProjectName();
				}
			}
		}
		return null;
	}

	/** Returns where passwords are checked. */
	static String getPolicy() {
		return ServerConfiguration.getProperties().getProperty(ServerConfiguration.AUTHENTICATION_POLICY,
			ServerConfiguration.AUTHENTICATION_POLICY_DEFAULT.name()).trim();
	}
}
