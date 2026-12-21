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
package org.eclipse.emf.emfstore.internal.client.model.util;

import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;

/**
 * Runs EMFStore's own bookkeeping changes, such as appending recorded operations to an in-memory
 * change package, so that undoing the user's command does not undo them too.
 * <p>
 * Under a transactional editing domain the change package is an ordinary EMF object in the same
 * resource set as the model. Without this, undoing a command would also take its operations out of
 * the change package, and the operation recorder would then record the undo itself as well, which
 * leaves operations that do not describe the model's history.
 */
public interface UndoExemptWriter {

	/**
	 * Runs changes that are kept out of the current command's undo information.
	 *
	 * @param changes the changes
	 */
	void runWithoutUndo(Runnable changes);

	/** Finds the right writer for an object. */
	final class Lookup {

		private Lookup() {
		}

		/**
		 * Runs changes to EMFStore's bookkeeping for an object without undo information, if its
		 * editing domain supports that, and directly otherwise.
		 *
		 * @param object an object whose editing domain is used
		 * @param changes the changes
		 */
		public static void run(EObject object, Runnable changes) {
			EditingDomain domain = object == null ? null : AdapterFactoryEditingDomain.getEditingDomainFor(object);
			if (domain == null) {
				domain = ESWorkspaceProviderImpl.getInstance().getEditingDomain();
			}
			final CommandStack stack = domain == null ? null : domain.getCommandStack();
			if (stack instanceof UndoExemptWriter) {
				((UndoExemptWriter) stack).runWithoutUndo(changes);
			} else {
				changes.run();
			}
		}
	}
}
