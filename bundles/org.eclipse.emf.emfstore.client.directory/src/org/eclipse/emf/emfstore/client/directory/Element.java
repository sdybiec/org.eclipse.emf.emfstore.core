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
 * A named entry that contains one top-level model element of the project, such as a document.
 */
public interface Element extends Node {

	/**
	 * @return the contained model element
	 */
	EObject getContent();

	/**
	 * Sets the contained model element, removing it from its previous container.
	 *
	 * @param value the model element
	 */
	void setContent(EObject value);
}
