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

import org.eclipse.emf.ecore.EObject;

/**
 * A named entry in a project's folder tree: a {@link Directory} or an {@link Element}.
 */
public interface Node extends EObject {

	/**
	 * @return the name, unique among the entries of the containing directory
	 */
	String getName();

	/**
	 * Sets the name. Use {@link ProjectDirectories#rename} to have the name checked.
	 *
	 * @param value the new name
	 */
	void setName(String value);

	/**
	 * @return the directory that contains this entry, or {@code null} for the root or a detached entry
	 */
	Directory getParent();

	/**
	 * @return the absolute path of this entry, such as {@code /a/b}; the root's path is {@code /}
	 */
	String getPath();
}
