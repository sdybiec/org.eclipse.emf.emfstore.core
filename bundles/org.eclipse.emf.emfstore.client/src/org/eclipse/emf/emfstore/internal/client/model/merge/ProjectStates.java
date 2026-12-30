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
package org.eclipse.emf.emfstore.internal.client.model.merge;

import java.util.List;
import java.util.function.Supplier;

import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;

/**
 * Makes copies of a project in the states that its changes lead from and to.
 */
public final class ProjectStates {

	private ProjectStates() {
	}

	/**
	 * Copies a project as it was before its local changes.
	 *
	 * @param project the project
	 * @param localChanges its local changes, or <code>null</code> if it has none
	 * @return the copy
	 */
	public static Project copyBase(Project project, AbstractChangePackage localChanges) {
		final Project copy = ModelUtil.clone(project);
		if (localChanges != null) {
			undo(copy, localChanges);
		}
		return copy;
	}

	/**
	 * Undoes changes, last to first.
	 *
	 * @param project the project to change
	 * @param changes the changes
	 */
	static void undo(Project project, AbstractChangePackage changes) {
		final ESCloseableIterable<AbstractOperation> reversed = changes.reversedOperations();
		try {
			for (final AbstractOperation operation : reversed.iterable()) {
				operation.reverse().apply(project);
			}
		} finally {
			reversed.close();
		}
	}

	/**
	 * Provides a copy of a project with changes of others instead of the local changes. The copy is only made once.
	 *
	 * @param project the project
	 * @param localChanges its local changes
	 * @param incomingChanges the changes of others
	 * @return makes the copy when it is asked for it the first time
	 */
	public static Supplier<Project> remote(Project project, AbstractChangePackage localChanges,
		List<AbstractChangePackage> incomingChanges) {
		return remote(project, localChanges, incomingChanges, null);
	}

	/**
	 * Provides a copy of a project with changes of others instead of the local changes. The copy is only made once.
	 *
	 * @param project the project
	 * @param localChanges its local changes
	 * @param incomingChanges the changes of others
	 * @param known the copy if there is one already, or <code>null</code>
	 * @return makes the copy when it is asked for it the first time
	 */
	public static Supplier<Project> remote(final Project project, final AbstractChangePackage localChanges,
		final List<AbstractChangePackage> incomingChanges, final Project known) {
		return new Supplier<Project>() {
			private Project remote = known;

			public Project get() {
				if (remote == null) {
					final Project copy = copyBase(project, localChanges);
					for (final AbstractChangePackage changePackage : incomingChanges) {
						changePackage.apply(copy);
					}
					remote = copy;
				}
				return remote;
			}
		};
	}
}
