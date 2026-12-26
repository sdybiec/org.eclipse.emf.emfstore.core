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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.AdminEmfStore;
import org.eclipse.emf.emfstore.internal.server.EnvironmentSettings;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.DisabledUsers;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.authentication.verifiers.SimplePropertyFileUserVerifier;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.model.AuthenticationInformation;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACGroup;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnit;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.Role;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.RolesPackage;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.ServerAdmin;
import org.eclipse.emf.emfstore.server.auth.ESAuthenticationControlType;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/** What administrators do with users and groups. */
final class AdminUsers {

	private static final int BAD_REQUEST = AdminOperations.BAD_REQUEST;
	private static final int NOT_FOUND = AdminOperations.NOT_FOUND;
	private static final int CONFLICT = AdminOperations.CONFLICT;

	private final AccessControl accessControl;
	private final ServerSpace serverSpace;
	private final AdminEmfStore adminEmfStore;

	AdminUsers(AccessControl accessControl, ServerSpace serverSpace, AdminEmfStore adminEmfStore) {
		this.accessControl = accessControl;
		this.serverSpace = serverSpace;
		this.adminEmfStore = adminEmfStore;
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
	 */
	// BEGIN COMPLEX CODE
	Object post(String path, Map<String, Object> body, AdminUser user)
		throws AdminException, ESException, IOException {
		switch (path) {
		case "/admin/users/create": //$NON-NLS-1$
			return createUser(body, user);
		case "/admin/users/password": //$NON-NLS-1$
			return setPassword(body, user);
		case "/admin/users/delete": //$NON-NLS-1$
			return deleteUser(body, user);
		case "/admin/users/role": //$NON-NLS-1$
			return setRole(body, false, user);
		case "/admin/users/disable": //$NON-NLS-1$
			return setDisabled(AdminOperations.text(body, "name"), true, user); //$NON-NLS-1$
		case "/admin/users/enable": //$NON-NLS-1$
			return setDisabled(AdminOperations.text(body, "name"), false, user); //$NON-NLS-1$
		case "/admin/users/import-passwords": //$NON-NLS-1$
			return importPasswords();
		case "/admin/groups/create": //$NON-NLS-1$
			return createGroup(AdminOperations.text(body, "name"), user); //$NON-NLS-1$
		case "/admin/groups/delete": //$NON-NLS-1$
			return deleteGroup(AdminOperations.text(body, "name"), user); //$NON-NLS-1$
		case "/admin/groups/add": //$NON-NLS-1$
			return changeMember(body, true, user);
		case "/admin/groups/remove": //$NON-NLS-1$
			return changeMember(body, false, user);
		case "/admin/groups/role": //$NON-NLS-1$
			return setRole(body, true, user);
		default:
			return null;
		}
	}
	// END COMPLEX CODE

	private static boolean isSuperUser(String name) {
		return name.equals(ServerConfiguration.getProperties().getProperty(ServerConfiguration.SUPER_USER,
			ServerConfiguration.SUPER_USER_DEFAULT));
	}

	/** Lists the users. */
	List<Object> getUsers() {
		final List<Object> result = new ArrayList<Object>();
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			for (final ACUser user : serverSpace.getUsers()) {
				final List<Object> groups = new ArrayList<Object>();
				for (final ACGroup group : serverSpace.getGroups()) {
					if (group.getMembers().contains(user)) {
						groups.add(group.getName());
					}
				}
				result.add(Json.object("name", user.getName(), "roles", getRoles(user), "groups", groups, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					"disabled", DisabledUsers.isDisabled(user))); //$NON-NLS-1$
			}
		}
		return result;
	}

	/** Lists the groups. */
	List<Object> getGroups() {
		final List<Object> result = new ArrayList<Object>();
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			for (final ACGroup group : serverSpace.getGroups()) {
				final List<Object> members = new ArrayList<Object>();
				for (final ACOrgUnit<?> member : group.getMembers()) {
					members.add(member instanceof ACGroup ? "group " + member.getName() : member.getName()); //$NON-NLS-1$
				}
				result.add(Json.object("name", group.getName(), "roles", getRoles(group), "members", members)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			}
		}
		return result;
	}

	private List<Object> getRoles(ACOrgUnit<?> user) {
		final List<Object> result = new ArrayList<Object>();
		for (final Role role : user.getRoles()) {
			if (role instanceof ServerAdmin) {
				result.add("server-admin"); //$NON-NLS-1$
				continue;
			}
			for (final ProjectId project : role.getProjects()) {
				final String name = AdminOperations.getProjectName(serverSpace, project.getId());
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

	private ACGroup findGroup(String name) throws AdminException {
		for (final ACGroup group : serverSpace.getGroups()) {
			if (group.getName().equals(name)) {
				return group;
			}
		}
		throw new AdminException(NOT_FOUND, "There is no group " + name + '.'); //$NON-NLS-1$
	}

	private static void checkServerKeepsPasswords(String name) throws AdminException {
		if (isSuperUser(name)) {
			throw new AdminException(CONFLICT, "The super user's password is set in es.properties, as " //$NON-NLS-1$
				+ ServerConfiguration.SUPER_USER_PASSWORD + ". Restart the server afterwards."); //$NON-NLS-1$
		}
		if (!"model".equals(AdminOperations.getPolicy())) { //$NON-NLS-1$
			throw new AdminException(CONFLICT, "This server doesn't keep the users' passwords itself: " //$NON-NLS-1$
				+ ServerConfiguration.AUTHENTICATION_POLICY + " is " + AdminOperations.getPolicy() //$NON-NLS-1$
				+ (ESAuthenticationControlType.spfv.name().equals(AdminOperations.getPolicy())
					? ". Change the password file instead, or let the server take over the passwords with the" //$NON-NLS-1$
						+ " command passwords-import." //$NON-NLS-1$
					: ". Change the directory instead.")); //$NON-NLS-1$
		}
	}

	private Map<String, Object> createUser(Map<String, Object> body, AdminUser user)
		throws AdminException, ESException {
		final String name = AdminOperations.text(body, "name"); //$NON-NLS-1$
		final String password = body.get("password") == null ? null : AdminOperations.text(body, "password"); //$NON-NLS-1$ //$NON-NLS-2$
		if (password != null) {
			checkServerKeepsPasswords(name);
		}
		runAs(user, session -> {
			final ACOrgUnitId id = adminEmfStore.createUser(session, name);
			if (password != null) {
				adminEmfStore.changeUser(session, id, name, password);
			}
		});
		return Json.object("created", name, "canLogIn", password != null || !"model".equals(AdminOperations.getPolicy())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	private Map<String, Object> setPassword(Map<String, Object> body, AdminUser user)
		throws AdminException, ESException {
		final String name = AdminOperations.text(body, "name"); //$NON-NLS-1$
		final String password = AdminOperations.text(body, "password"); //$NON-NLS-1$
		checkServerKeepsPasswords(name);
		runAs(user, session -> adminEmfStore.changeUser(session, ModelUtil.clone(findUser(name).getId()), name,
			password));
		return Json.object("changed", name); //$NON-NLS-1$
	}

	private Map<String, Object> deleteUser(Map<String, Object> body, AdminUser user)
		throws AdminException, ESException {
		final String name = AdminOperations.text(body, "name"); //$NON-NLS-1$
		if (isSuperUser(name)) {
			throw new AdminException(CONFLICT, "The super user can't be deleted."); //$NON-NLS-1$
		}
		runAs(user, session -> adminEmfStore.deleteUser(session, ModelUtil.clone(findUser(name).getId())));
		return Json.object("deleted", name); //$NON-NLS-1$
	}

	/* The super user's password is in the configuration, so somebody can always log in. */
	private Map<String, Object> setDisabled(String name, boolean disabled, AdminUser user)
		throws AdminException, ESException {
		if (isSuperUser(name)) {
			throw new AdminException(CONFLICT, "The super user can't be disabled."); //$NON-NLS-1$
		} else if (disabled && name.equals(user.name())) {
			throw new AdminException(CONFLICT, "You can't disable your own account."); //$NON-NLS-1$
		}
		synchronized (MonitorProvider.getInstance().getMonitor("authentication")) { //$NON-NLS-1$
			synchronized (MonitorProvider.getInstance().getMonitor()) {
				final ACUser account = findUser(name);
				DisabledUsers.setDisabled(account, disabled);
				save();
				if (disabled) {
					accessControl.getLoginService().endSessions(account.getId());
				}
			}
		}
		return Json.object("name", name, "disabled", disabled); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private void save() throws ESException {
		try {
			accessControl.getOrgUnitProviderService().save();
		} catch (final IOException ex) {
			throw new ESException("Could not save the change", ex); //$NON-NLS-1$
		}
	}

	/* Both places have the same hashes, so nobody needs a new password. */
	private Map<String, Object> importPasswords() throws AdminException, ESException, IOException {
		if (!ESAuthenticationControlType.spfv.name().equals(AdminOperations.getPolicy())) {
			throw new AdminException(CONFLICT, "This server doesn't read passwords from a file: " //$NON-NLS-1$
				+ ServerConfiguration.AUTHENTICATION_POLICY + " is " + AdminOperations.getPolicy() + '.'); //$NON-NLS-1$
		}
		final String variable = EnvironmentSettings.getVariable(ServerConfiguration.AUTHENTICATION_POLICY);
		if (variable != null) {
			throw new AdminException(CONFLICT, "The environment variable " + variable //$NON-NLS-1$
				+ " says where passwords are. Put this setting into es.properties instead, restart the server, and try" //$NON-NLS-1$
				+ " again."); //$NON-NLS-1$
		}
		final String file = ServerConfiguration.getProperties().getProperty(
			ServerConfiguration.AUTHENTICATION_SPFV_FILEPATH, ServerConfiguration.getDefaultSPFVFilePath());
		final List<Object> imported = new ArrayList<Object>();
		final List<Object> without = new ArrayList<Object>();
		synchronized (MonitorProvider.getInstance().getMonitor("authentication")) { //$NON-NLS-1$
			synchronized (MonitorProvider.getInstance().getMonitor()) {
				final Map<String, String> hashes = new SimplePropertyFileUserVerifier(
					accessControl.getOrgUnitProviderService(), file).getHashes();
				if (hashes.isEmpty() && serverSpace.getUsers().size() > 1) {
					throw new AdminException(CONFLICT, "There are no passwords in " + file //$NON-NLS-1$
						+ ", so no user could log in afterwards."); //$NON-NLS-1$
				}
				for (final ACUser account : serverSpace.getUsers()) {
					final String hash = hashes.remove(account.getName());
					if (isSuperUser(account.getName())) {
						continue;
					} else if (hash == null) {
						without.add(account.getName());
						continue;
					}
					account.setPassword(hash);
					imported.add(account.getName());
				}
				hashes.keySet().removeIf(AdminUsers::isSuperUser);
				// first the passwords: after a crash in between the server still reads the file
				save();
				ServerConfiguration.store(Collections.singletonMap(ServerConfiguration.AUTHENTICATION_POLICY,
					ESAuthenticationControlType.model.name()));
				accessControl.getLoginService().setAuthenticationControlType(ESAuthenticationControlType.model);
				return Json.object("imported", imported, "usersWithoutPassword", without, //$NON-NLS-1$ //$NON-NLS-2$
					"passwordsWithoutUser", new ArrayList<Object>(hashes.keySet()), "unusedFile", file); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
	}

	// ---- groups

	private Map<String, Object> createGroup(String name, AdminUser user) throws AdminException, ESException {
		runAs(user, session -> adminEmfStore.createGroup(session, name));
		return Json.object("created", name); //$NON-NLS-1$
	}

	private Map<String, Object> deleteGroup(String name, AdminUser user) throws AdminException, ESException {
		runAs(user, session -> adminEmfStore.deleteGroup(session, ModelUtil.clone(findGroup(name).getId())));
		return Json.object("deleted", name); //$NON-NLS-1$
	}

	private Map<String, Object> changeMember(Map<String, Object> body, boolean add, AdminUser user)
		throws AdminException, ESException {
		final String name = AdminOperations.text(body, "group"); //$NON-NLS-1$
		final String member = AdminOperations.text(body, "member"); //$NON-NLS-1$
		final boolean isGroup = AdminOperations.flag(body, "memberIsGroup"); //$NON-NLS-1$
		runAs(user, session -> {
			final ACGroup group = findGroup(name);
			final ACOrgUnit<?> unit = isGroup ? findGroup(member) : findUser(member);
			final ACOrgUnitId groupId = ModelUtil.clone(group.getId());
			final ACOrgUnitId memberId = ModelUtil.clone(unit.getId());
			if (add) {
				adminEmfStore.addMember(session, groupId, memberId);
			} else if (group.getMembers().contains(unit)) {
				adminEmfStore.removeMember(session, groupId, memberId);
			} else {
				throw new AdminException(NOT_FOUND, member + " is no member of the group " + name + '.'); //$NON-NLS-1$
			}
		});
		return Json.object("group", name, add ? "added" : "removed", member); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	// ---- roles

	private Map<String, Object> setRole(Map<String, Object> body, boolean group, AdminUser user)
		throws AdminException, ESException {
		final String name = AdminOperations.text(body, "name"); //$NON-NLS-1$
		final String role = AdminOperations.text(body, "role"); //$NON-NLS-1$
		final Object project = body.get("project"); //$NON-NLS-1$
		if (!group && isSuperUser(name)) {
			throw new AdminException(CONFLICT, "The super user is always a server administrator."); //$NON-NLS-1$
		}
		if (project == null) {
			runAs(user, session -> setServerAdmin(session, find(name, group), role));
		} else {
			final ProjectId projectId = ModelFactory.eINSTANCE.createProjectId();
			projectId.setId(project.toString());
			if (AdminOperations.getProjectName(serverSpace, projectId.getId()) == null) {
				throw new AdminException(NOT_FOUND, "There is no project with the id " + project + '.'); //$NON-NLS-1$
			}
			runAs(user, session -> setProjectRole(session, projectId, find(name, group), role));
		}
		return Json.object("name", name, "role", role, "project", project); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	private ACOrgUnit<?> find(String name, boolean group) throws AdminException {
		return group ? findGroup(name) : findUser(name);
	}

	private void setServerAdmin(SessionId session, ACOrgUnit<?> user, String role) throws AdminException, ESException {
		if ("server-admin".equals(role)) { //$NON-NLS-1$
			adminEmfStore.assignRole(session, ModelUtil.clone(user.getId()), RolesPackage.Literals.SERVER_ADMIN);
			return;
		} else if (!"none".equals(role)) { //$NON-NLS-1$
			throw new AdminException(BAD_REQUEST, "Without a project the role is server-admin or none."); //$NON-NLS-1$
		}
		if (user.getRoles().removeIf(ServerAdmin.class::isInstance)) {
			save();
			// has no effect for a group, whose roles are looked up with every call
			accessControl.getLoginService().endSessions(user.getId());
		}
	}

	private void setProjectRole(SessionId session, ProjectId project, ACOrgUnit<?> user, String role)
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
