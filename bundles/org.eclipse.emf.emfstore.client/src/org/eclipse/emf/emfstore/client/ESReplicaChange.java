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
package org.eclipse.emf.emfstore.client;

import java.util.Set;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * What an update of a {@link ESReplica} changed, so that a cache can drop only the results that depend on it.
 *
 * @since 2.7
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESReplicaChange {

	/**
	 * @return the version before the update
	 */
	ESPrimaryVersionSpec getPreviousVersion();

	/**
	 * @return the version after the update. It can be older than the one before, if the server was restored from a
	 *         backup.
	 */
	ESPrimaryVersionSpec getVersion();

	/**
	 * Tells whether the whole model was replaced, for example after the server was restored from a backup. Anything may
	 * have changed then, and the other methods return empty sets.
	 *
	 * @return whether the whole model was replaced
	 */
	boolean isReloaded();

	/**
	 * @return the ids of all elements that were created, changed, moved or deleted, and of the elements inside those that
	 *         were created or deleted
	 */
	Set<ESModelElementId> getChangedElements();

	/**
	 * @return the classes of the changed elements, without their super types
	 */
	Set<EClass> getChangedTypes();
}
