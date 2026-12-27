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
package org.eclipse.emf.emfstore.internal.client.model.impl;

import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;

/**
 * What a {@link ProjectWatch} watches for, and tells its news to.
 */
interface WatchedProject {

	/** @return the connection manager of the project's workspace */
	ConnectionManager getConnectionManager();

	/** @return the project's id */
	ProjectId getProjectId();

	/** @return the version that the client has, or <code>null</code> */
	PrimaryVersionSpec getBaseVersion();

	/** @return a session that can be used now, or <code>null</code> */
	SessionId getSession();

	/**
	 * The server doesn't know a session any more.
	 *
	 * @param lost the session
	 */
	void signInAgain(SessionId lost);

	/** @return whether a commit or update runs, so that news have to wait */
	default boolean isServerActionRunning() {
		return false;
	}

	/**
	 * @param head the newest version on the server
	 * @param base the version that the client has
	 * @return whether both are the same
	 */
	default boolean isSame(PrimaryVersionSpec head, PrimaryVersionSpec base) {
		return head.equals(base);
	}

	/**
	 * The server has a version that the client doesn't have. This can be called several times for one version.
	 *
	 * @param version the version
	 * @param author who made it, or <code>null</code> if that isn't known
	 */
	void newVersion(PrimaryVersionSpec version, String author);

	/** The server answered or sent something, and all news it brought were told. */
	default void contact() {
		// only a replica tells how old it is
	}

	/** The project was deleted on the server. The watch has ended. */
	void deleted();

	/**
	 * @param watch a watch that was closed
	 */
	default void closed(ProjectWatch watch) {
		// nothing refers to it
	}
}
