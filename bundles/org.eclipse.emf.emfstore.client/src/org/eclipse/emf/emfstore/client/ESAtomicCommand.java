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
 * Marks an EMF command whose changes must win or lose together in a conflict.
 * <p>
 * EMFStore records each change a command makes as a separate operation, and a conflict decides only the operations
 * that clash. A command that implements this interface is recorded as one composite operation instead: if any of
 * its changes conflicts, the policy or the application decides for all of them, and
 * {@link org.eclipse.emf.emfstore.server.ESConflict#getLinkedElements()} lists every element it changed.
 * </p>
 * <p>
 * Use it for commands whose changes depend on each other, such as renaming an element and updating what refers to
 * it. A command that wraps another, or a compound command, is atomic if any command inside it is.
 * </p>
 *
 * @since 1.10
 */
public interface ESAtomicCommand {
}
