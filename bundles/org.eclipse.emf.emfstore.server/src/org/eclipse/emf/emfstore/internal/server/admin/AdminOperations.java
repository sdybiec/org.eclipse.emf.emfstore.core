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
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.AdminEmfStore;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.LoginService;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;
import org.eclipse.emf.emfstore.internal.server.model.AuthenticationInformation;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACGroup;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.Role;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.RolesPackage;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.ServerAdmin;
import org.eclipse.emf.emfstore.internal.server.model.versioning.LogMessage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Version;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * What the administration interface can do.
 */
class AdminOperations {

	private static final int BAD_REQUEST = 400;
	private static final int NOT_FOUND = 404;
	private static final int CONFLICT = 409;
	private static final long MAX_WAIT_SECONDS = 3600;
	private static final long DEFAULT_WAIT_SECONDS = 30;
	private static final int MAX_AUDIT = 1000;
	private static final long MAX_DAYS = 36500;

	private final EMFStoreController controller;
	private final AccessControl accessControl;
	private final ServerSpace serverSpace;
	private final AdminEmfStore adminEmfStore;
	private final ProjectLeaseManager leases;
	private final AuditLog audit;
	private final Backups backups;
	private final Path home;
	private final Trash trash;
	private final StoredProjects storedProjects;
	private final Instant started = Instant.now().truncatedTo(ChronoUnit.SECONDS);

	// BEGIN COMPLEX CODE
	AdminOperations(EMFStoreController controller, AdminEmfStore adminEmfStore, ProjectLeaseManager leases,
		AuditLog audit, Backups backups, Path home) {
		this.controller = controller;
		this.adminEmfStore = adminEmfStore;
		this.leases = leases;
		this.audit = audit;
		this.backups = backups;
		this.home = home;
		accessControl = controller.getAccessControl();
		serverSpace = controller.getServerSpace();
		trash = new Trash(home, serverSpace);
		storedProjects = new StoredProjects(home, serverSpace, backups, trash, leases);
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
			return getUsers();
		case "/admin/sessions": //$NON-NLS-1$
			return getSessions();
		case "/admin/leases": //$NON-NLS-1$
			return getLeases();
		case "/admin/backups": //$NON-NLS-1$
			return backups.list();
		case "/admin/storage": //$NON-NLS-1$
			return new StorageReport(home, serverSpace).create(backups.getBytes());
		case "/admin/trash": //$NON-NLS-1$
			return trash.list();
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
		case "/admin/users/create": //$NON-NLS-1$
			return createUser(body, user);
		case "/admin/users/password": //$NON-NLS-1$
			return setPassword(body, user);
		case "/admin/users/delete": //$NON-NLS-1$
			return deleteUser(body, user);
		case "/admin/users/role": //$NON-NLS-1$
			return setRole(body, user);
		default:
			return null;
		}
	}
	// END COMPLEX CODE

	// ---- arguments

	private static String text(Map<String, Object> body, String name) throws AdminException {
		final Object value = body.get(name);
		if (!(value instanceof String) || ((String) value).isBlank()) {
			throw new AdminException(BAD_REQUEST, "The argument " + name + " is missing."); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return (String) value;
	}

	private static String optional(Map<String, Object> body, String name) throws AdminException {
		return body.get(name) == null ? null : text(body, name);
	}

	private static Long number(Map<String, Object> body, String name) throws AdminException {
		final Object value = body.get(name);
		if (value != null && (!(value instanceof Long) || (Long) value < 0)) {
			throw new AdminException(BAD_REQUEST, "The argument " + name + " has to be a number."); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return (Long) value;
	}

	private static boolean flag(Map<String, Object> body, String name) throws AdminException {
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
		status.put("passwords", getPolicy()); //$NON-NLS-1$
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
			result.add(Json.object("project", lease.projectId(), "name", getProjectName(lease.projectId()), //$NON-NLS-1$ //$NON-NLS-2$
				"user", accessControl.getLoginService().getUserName(lease.sessionId()), //$NON-NLS-1$
				"endsInMs", lease.endsInMs(), "waiting", lease.waiting())); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return result;
	}

	private String getProjectName(String id) {
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			for (final ProjectHistory project : serverSpace.getProjects()) {
				if (project.getProjectId().getId().equals(id)) {
					return project.getProjectName();
				}
			}
		}
		return null;
	}

	// ---- users

	private static String getPolicy() {
		return ServerConfiguration.getProperties().getProperty(ServerConfiguration.AUTHENTICATION_POLICY,
			ServerConfiguration.AUTHENTICATION_POLICY_DEFAULT.name()).trim();
	}

	private static boolean isSuperUser(String name) {
		return name.equals(ServerConfiguration.getProperties().getProperty(ServerConfiguration.SUPER_USER,
			ServerConfiguration.SUPER_USER_DEFAULT));
	}

	private List<Object> getUsers() {
		final List<Object> result = new ArrayList<Object>();
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			for (final ACUser user : serverSpace.getUsers()) {
				final List<Object> groups = new ArrayList<Object>();
				for (final ACGroup group : serverSpace.getGroups()) {
					if (group.getMembers().contains(user)) {
						groups.add(group.getName());
					}
				}
				result.add(Json.object("name", user.getName(), "roles", getRoles(user), "groups", groups)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			}
		}
		return result;
	}

	private List<Object> getRoles(ACUser user) {
		final List<Object> result = new ArrayList<Object>();
		for (final Role role : user.getRoles()) {
			if (role instanceof ServerAdmin) {
				result.add("server-admin"); //$NON-NLS-1$
				continue;
			}
			for (final ProjectId project : role.getProjects()) {
				final String name = getProjectName(project.getId());
				// roles of deleted projects have no effect
				if (name != null) {
					result.add(getRoleName(role.eClass()) + ": " + name); //$NON-NLS-1$
				}
			}
		}
		return result;
	}

	private static String getRoleName(EClass role) {
		if (role == RolesPackage.Literals.READER_ROLE) {
			return "reader"; //$NON-NLS-1$
		} else if (role == RolesPackage.Literals.WRITER_ROLE) {
			return "writer"; //$NON-NLS-1$
		} else if (role == RolesPackage.Literals.PROJECT_ADMIN_ROLE) {
			return "project-admin"; //$NON-NLS-1$
		}
		return role.getName();
	}

	private ACUser findUser(String name) throws AdminException {
		for (final ACUser user : serverSpace.getUsers()) {
			if (user.getName().equals(name)) {
				return user;
			}
		}
		throw new AdminException(NOT_FOUND, "There is no user " + name + '.'); //$NON-NLS-1$
	}

	private static void checkServerKeepsPasswords(String name) throws AdminException {
		if (isSuperUser(name)) {
			throw new AdminException(CONFLICT, "The super user's password is set in es.properties, as " //$NON-NLS-1$
				+ ServerConfiguration.SUPER_USER_PASSWORD + ". Restart the server afterwards."); //$NON-NLS-1$
		}
		if (!"model".equals(getPolicy())) { //$NON-NLS-1$
			throw new AdminException(CONFLICT, "This server doesn't keep the users' passwords itself: " //$NON-NLS-1$
				+ ServerConfiguration.AUTHENTICATION_POLICY + " is " + getPolicy() //$NON-NLS-1$
				+ ". Change the password file or the directory instead."); //$NON-NLS-1$
		}
	}

	private Map<String, Object> createUser(Map<String, Object> body, AdminUser user)
		throws AdminException, ESException {
		final String name = text(body, "name"); //$NON-NLS-1$
		final String password = body.get("password") == null ? null : text(body, "password"); //$NON-NLS-1$ //$NON-NLS-2$
		if (password != null) {
			checkServerKeepsPasswords(name);
		}
		runAs(user, session -> {
			final ACOrgUnitId id = adminEmfStore.createUser(session, name);
			if (password != null) {
				adminEmfStore.changeUser(session, id, name, password);
			}
		});
		return Json.object("created", name, "canLogIn", password != null || !"model".equals(getPolicy())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	private Map<String, Object> setPassword(Map<String, Object> body, AdminUser user)
		throws AdminException, ESException {
		final String name = text(body, "name"); //$NON-NLS-1$
		final String password = text(body, "password"); //$NON-NLS-1$
		checkServerKeepsPasswords(name);
		runAs(user, session -> adminEmfStore.changeUser(session, ModelUtil.clone(findUser(name).getId()), name,
			password));
		return Json.object("changed", name); //$NON-NLS-1$
	}

	private Map<String, Object> deleteUser(Map<String, Object> body, AdminUser user)
		throws AdminException, ESException {
		final String name = text(body, "name"); //$NON-NLS-1$
		if (isSuperUser(name)) {
			throw new AdminException(CONFLICT, "The super user can't be deleted."); //$NON-NLS-1$
		}
		runAs(user, session -> adminEmfStore.deleteUser(session, ModelUtil.clone(findUser(name).getId())));
		return Json.object("deleted", name); //$NON-NLS-1$
	}

	private Map<String, Object> setRole(Map<String, Object> body, AdminUser user)
		throws AdminException, ESException {
		final String name = text(body, "name"); //$NON-NLS-1$
		final String role = text(body, "role"); //$NON-NLS-1$
		final Object project = body.get("project"); //$NON-NLS-1$
		if (isSuperUser(name)) {
			throw new AdminException(CONFLICT, "The super user is always a server administrator."); //$NON-NLS-1$
		}
		if (project == null) {
			runAs(user, session -> setServerAdmin(session, findUser(name), role));
		} else {
			final ProjectId projectId = ModelFactory.eINSTANCE.createProjectId();
			projectId.setId(project.toString());
			if (getProjectName(projectId.getId()) == null) {
				throw new AdminException(NOT_FOUND, "There is no project with the id " + project + '.'); //$NON-NLS-1$
			}
			runAs(user, session -> setProjectRole(session, projectId, findUser(name), role));
		}
		return Json.object("name", name, "role", role, "project", project); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	private void setServerAdmin(SessionId session, ACUser user, String role) throws AdminException, ESException {
		if ("server-admin".equals(role)) { //$NON-NLS-1$
			adminEmfStore.assignRole(session, ModelUtil.clone(user.getId()), RolesPackage.Literals.SERVER_ADMIN);
			return;
		} else if (!"none".equals(role)) { //$NON-NLS-1$
			throw new AdminException(BAD_REQUEST, "Without a project the role is server-admin or none."); //$NON-NLS-1$
		}
		if (user.getRoles().removeIf(ServerAdmin.class::isInstance)) {
			try {
				accessControl.getOrgUnitProviderService().save();
			} catch (final IOException ex) {
				throw new ESException("Could not save the change", ex); //$NON-NLS-1$
			}
			accessControl.getLoginService().endSessions(user.getId());
		}
	}

	private void setProjectRole(SessionId session, ProjectId project, ACUser user, String role)
		throws AdminException, ESException {
		final EClass type;
		switch (role) {
		case "reader": //$NON-NLS-1$
			type = RolesPackage.Literals.READER_ROLE;
			break;
		case "writer": //$NON-NLS-1$
			type = RolesPackage.Literals.WRITER_ROLE;
			break;
		case "project-admin": //$NON-NLS-1$
			type = RolesPackage.Literals.PROJECT_ADMIN_ROLE;
			break;
		case "none": //$NON-NLS-1$
			type = null;
			break;
		default:
			throw new AdminException(BAD_REQUEST,
				"For a project the role is reader, writer, project-admin or none."); //$NON-NLS-1$
		}
		if (user.getRoles().stream().anyMatch(ServerAdmin.class::isInstance)) {
			// the implementation would silently replace that role
			throw new AdminException(CONFLICT, user.getName() //$NON-NLS-1$
				+ " is a server administrator and has every right. Set the role none without a project first."); //$NON-NLS-1$
		}
		final ACOrgUnitId id = ModelUtil.clone(user.getId());
		if (type == null) {
			adminEmfStore.removeParticipant(session, project, id);
		} else {
			adminEmfStore.changeRole(session, project, id, type);
		}
	}

	/** An administrative call. */
	private interface Call {
		void run(SessionId session) throws AdminException, ESException;
	}

	/* The calls need a session. No login may find it, so logins wait until it is gone. */
	private void runAs(AdminUser user, Call call) throws AdminException, ESException {
		final AuthenticationInformation information = ModelFactory.eINSTANCE.createAuthenticationInformation();
		final SessionId session = ModelFactory.eINSTANCE.createSessionId();
		session.setId(UUID.randomUUID().toString());
		information.setSessionId(session);
		information.setResolvedACUser(ModelUtil.clone(user.account()));
		synchronized (MonitorProvider.getInstance().getMonitor("authentication")) { //$NON-NLS-1$
			synchronized (MonitorProvider.getInstance().getMonitor()) {
				accessControl.getSessions().add(information.toAPI());
				try {
					call.run(session);
				} finally {
					accessControl.getSessions().remove(session.toAPI());
				}
			}
		}
	}
}
