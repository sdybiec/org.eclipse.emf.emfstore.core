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
package org.eclipse.emf.emfstore.client.directory;

import org.eclipse.emf.common.util.EList;

/**
 * A folder: contains subdirectories and elements, in order.
 */
public interface Directory extends Node {

	/**
	 * @return the directory's entries; the list contains them
	 */
	EList<Node> getChildren();

	/**
	 * @param name the entry's name
	 * @return the entry with that name, or {@code null}
	 */
	Node getChild(String name);
}
