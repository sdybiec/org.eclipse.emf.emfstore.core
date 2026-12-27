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
package org.eclipse.emf.emfstore.server.model;

import org.eclipse.emf.emfstore.common.model.ESModelElementId;

/**
 * What an {@link ESOperation} does to one model element.
 *
 * @since 2.6
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESElementChange {

	/**
	 * The kinds of change.
	 */
	enum Kind {
		/** The element is created. */
		CREATED,
		/** The element is deleted. */
		DELETED,
		/** The value of one of the element's features changes. */
		CHANGED
	}

	/**
	 * Returns the kind of change. More kinds may be added, so treat one that you don't know like {@link Kind#CHANGED}.
	 *
	 * @return the kind of change
	 */
	Kind getKind();

	/**
	 * Returns the id of the element.
	 *
	 * @return the id of the element
	 */
	ESModelElementId getElementId();

	/**
	 * Returns the name of the feature that changes. If an element is moved, that is the containment feature of the
	 * element that it is moved to.
	 *
	 * @return the name of the feature, or <code>null</code> if the kind isn't {@link Kind#CHANGED}
	 */
	String getFeatureName();

	/**
	 * Returns the id of the element whose creation or deletion brings this change about. Creating or deleting an element
	 * does the same to the elements it contains, and changes the elements that refer to them.
	 *
	 * @return the id of that element, or <code>null</code> if this change was made for its own sake
	 */
	ESModelElementId getCause();
}
