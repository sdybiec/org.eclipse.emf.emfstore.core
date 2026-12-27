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

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.common.model.ESObjectContainer;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * The model of a {@link ESReplica}, as a reader sees it. Finding elements by id, by Java class or with an index doesn't
 * search the whole model.
 *
 * @since 2.7
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESReplicaModel extends ESObjectContainer<ESModelElementId> {

	/**
	 * @return the version that the reader sees, for example to store it with a cached result
	 */
	ESPrimaryVersionSpec getVersion();

	/**
	 * Finds elements with an index.
	 *
	 * @param <K> the type of the keys
	 * @param <E> the type of the elements
	 * @param index an index that the replica was opened with
	 * @param key the key
	 * @return the elements with this key, in no particular order
	 * @throws IllegalArgumentException if the replica was opened without this index
	 * @since 2.8
	 */
	<K, E extends EObject> List<E> find(ESReplicaIndex<K, E> index, K key);
}
