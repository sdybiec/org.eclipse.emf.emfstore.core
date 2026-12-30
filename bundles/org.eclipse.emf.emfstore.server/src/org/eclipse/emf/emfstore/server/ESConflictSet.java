/*******************************************************************************
 * Copyright (c) 2012-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk, Edgar Mueller - initial API and implementation
 * Edgar Mueller - API annotations
 ******************************************************************************/
package org.eclipse.emf.emfstore.server;

import java.util.Set;

import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.common.model.ESObjectContainer;

/**
 * <p>
 * Represents conflicting changes on models.
 * </p>
 * <p>
 * Currently no further information is provided.
 * </p>
 *
 * @author emueller
 * @author wesendon
 *
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESConflictSet {

	/**
	 * Get the conflicts of the conflict set.
	 *
	 * @return a set of conflicts
	 */
	Set<ESConflict> getConflicts();

	/**
	 * Returns a copy of the project as it is on the server, without the local changes. Use it to show the remote value
	 * of a feature that is in conflict: find the element by its id, which is the same as in the local project.
	 * <p>
	 * The copy is made by the first call, which takes time and memory for a large project. Make that call while the
	 * conflicts are being resolved, or before the project changes again.
	 * </p>
	 *
	 * @return the remote state of the project
	 * @since 2.6
	 */
	ESObjectContainer<ESModelElementId> getRemoteState();

	/**
	 * Returns the value of one feature as it is on the server, without the local changes. In a large project this is much
	 * faster than {@link #getRemoteState()}, because it normally needs no copy of the project.
	 * <p>
	 * An element of the project is given as its {@link ESModelElementId}: find it in the local project or, if the other
	 * user added it, in {@link #getRemoteState()}. A referenced object outside the project is given as itself. Like
	 * {@link #getRemoteState()}, call this before the project changes again.
	 * </p>
	 *
	 * @param element an element that is in conflict
	 * @param feature one of its features, but not a feature map
	 * @return the value, a new list for a feature with many values, or {@code null} if the server does not have the
	 *         element
	 * @since 2.13
	 */
	Object getRemoteValue(ESModelElementId element, EStructuralFeature feature);
}
