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

/**
 * Hears when a {@link ESReplica} has changed, see {@link ESReplicaOptions#setListener(ESReplicaListener)}.
 * <p>
 * The methods are called one at a time, normally on a thread of EMFStore. The next update waits until they return.
 * They can read the replica.
 * </p>
 *
 * @since 2.7
 */
public interface ESReplicaListener {

	/**
	 * The replica has another version now.
	 *
	 * @param replica the replica
	 * @param change what changed
	 */
	void changed(ESReplica replica, ESReplicaChange change);

	/**
	 * The project was deleted on the server. The replica keeps the model it has, and no longer follows the server.
	 *
	 * @param replica the replica
	 */
	default void projectDeleted(ESReplica replica) {
		// the last copy can still be shown
	}
}
