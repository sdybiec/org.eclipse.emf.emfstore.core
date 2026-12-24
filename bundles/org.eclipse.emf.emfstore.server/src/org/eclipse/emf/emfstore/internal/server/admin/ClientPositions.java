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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.ProjectInfo;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;

/**
 * Remembers which version of a project each user got last. A client that is offline keeps its version, so the server
 * must not delete the changes after it. The server can't tell two clients of one user apart: the one that synced last
 * counts.
 */
final class ClientPositions {

	private static final String FILE = "clients.json"; //$NON-NLS-1$
	private static final String USERS = "users"; //$NON-NLS-1$
	private static final String VERSION = "version"; //$NON-NLS-1$

	private final Path home;
	private final ServerSpace serverSpace;

	/** What one user got. */
	record Position(String user, long version, String at) {
	}

	ClientPositions(Path home, ServerSpace serverSpace) {
		this.home = home;
		this.serverSpace = serverSpace;
	}

	/**
	 * Remembers what a call gave to its client.
	 *
	 * @param user who called
	 * @param method the call
	 * @param arguments its arguments
	 * @param answer its answer
	 */
	void record(String user, String method, List<Object> arguments, Object answer) {
		if (user == null) {
			return;
		}
		if (answer instanceof ProjectInfo) {
			// whoever shares a project has it
			record(user, ((ProjectInfo) answer).getProjectId(), ((ProjectInfo) answer).getVersion(), true);
		} else if (arguments.isEmpty() || !(arguments.get(0) instanceof ProjectId)) {
			return;
		} else if ("getProject".equals(method)) { //$NON-NLS-1$
			record(user, (ProjectId) arguments.get(0), arguments.get(1), true);
		} else if ("getChanges".equals(method)) { //$NON-NLS-1$
			record(user, (ProjectId) arguments.get(0), arguments.get(2), false);
		} else if (method.startsWith("createVersion")) { //$NON-NLS-1$
			record(user, (ProjectId) arguments.get(0), answer, false);
		}
	}

	/* looking at old changes doesn't move a client back, but a checkout is a new start */
	private void record(String user, ProjectId projectId, Object spec, boolean checkout) {
		// a backup and the deletion of the project take the same monitor
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			final ProjectHistory project = find(projectId.getId());
			if (project == null) {
				return;
			}
			final long version = spec instanceof PrimaryVersionSpec ? ((PrimaryVersionSpec) spec).getIdentifier()
				: project.getLastVersion().getPrimarySpec().getIdentifier();
			try {
				final Map<String, Object> state = read(projectId.getId());
				final Map<String, Object> users = users(state);
				final Object old = users.get(user);
				final long before = old == null ? -1 : (Long) ((Map<?, ?>) old).get(VERSION);
				if (version == before || version < before && !checkout) {
					return;
				}
				final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
				users.put(user, Json.object(VERSION, version, "at", now)); //$NON-NLS-1$
				state.putIfAbsent("since", now); //$NON-NLS-1$
				state.put(USERS, users);
				final Path file = file(projectId.getId());
				Files.createDirectories(file.getParent());
				final Path written = file.resolveSibling(FILE + ".new"); //$NON-NLS-1$
				Files.writeString(written, Json.write(state));
				Files.move(written, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			} catch (final IOException | IllegalArgumentException ex) {
				// the client has its answer, so the call must not fail
				ModelUtil.logException("Could not store which version " + user + " has", ex); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
	}

	private ProjectHistory find(String projectId) {
		for (final ProjectHistory project : serverSpace.getProjects()) {
			if (project.getProjectId().getId().equals(projectId)) {
				return project;
			}
		}
		return null;
	}

	private Path file(String projectId) {
		return home.resolve(XMIServerURIConverter.FILE_PREFIX_PROJECTFOLDER + projectId).resolve(FILE);
	}

	private Map<String, Object> read(String projectId) throws IOException {
		final Path file = file(projectId);
		return Files.exists(file) ? Json.parseObject(Files.readString(file)) : Json.object();
	}

	private static Map<String, Object> users(Map<String, Object> state) {
		final Map<String, Object> result = new TreeMap<String, Object>();
		if (state.get(USERS) instanceof Map) {
			for (final Map.Entry<?, ?> entry : ((Map<?, ?>) state.get(USERS)).entrySet()) {
				result.put((String) entry.getKey(), entry.getValue());
			}
		}
		return result;
	}

	/**
	 * Returns what the users got last.
	 *
	 * @param projectId the project
	 * @return the positions
	 * @throws IOException if they can't be read
	 */
	List<Position> get(String projectId) throws IOException {
		return users(read(projectId)).entrySet().stream().map(entry -> {
			final Map<?, ?> position = (Map<?, ?>) entry.getValue();
			return new Position(entry.getKey(), (Long) position.get(VERSION), String.valueOf(position.get("at"))); //$NON-NLS-1$
		}).toList();
	}

	/**
	 * Returns since when positions are remembered. A client that was offline all the time since then is unknown.
	 *
	 * @param projectId the project
	 * @return the time, or <code>null</code> if nothing is remembered
	 * @throws IOException if it can't be read
	 */
	Object getSince(String projectId) throws IOException {
		return read(projectId).get("since"); //$NON-NLS-1$
	}
}
