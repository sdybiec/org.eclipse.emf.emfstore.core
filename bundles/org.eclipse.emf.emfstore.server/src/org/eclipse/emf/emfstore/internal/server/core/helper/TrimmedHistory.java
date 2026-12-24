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
package org.eclipse.emf.emfstore.internal.server.core.helper;

import java.util.Iterator;

import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Version;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESHistoryTrimmedException;

/**
 * Tells which versions of a project are only an entry in the history. A version's number is its position in the list of
 * versions, so a version is never removed. Trimming deletes what changed in it, and its project state unless something
 * still needs the state.
 */
public final class TrimmedHistory {

	private TrimmedHistory() {
	}

	/**
	 * Returns whether what changed in a version is deleted.
	 *
	 * @param version the version
	 * @return whether its changes are deleted
	 */
	public static boolean hasNoChanges(Version version) {
		final int trimmedTo = getTrimmedTo(version);
		return trimmedTo > 0 && version.getPrimarySpec().getIdentifier() <= trimmedTo;
	}

	/**
	 * Returns the first version of a project that is still there completely.
	 *
	 * @param version any version of the project
	 * @return the number of the first version, 0 if nothing is deleted
	 */
	public static int getTrimmedTo(Version version) {
		return version.eContainer() instanceof ProjectHistory
			? ((ProjectHistory) version.eContainer()).getTrimmedTo() : 0;
	}

	/**
	 * Refuses a call that needs the changes of a version, if they are deleted or damaged.
	 *
	 * @param version the version
	 * @throws ESException an {@link ESHistoryTrimmedException} if the changes are deleted
	 */
	public static void checkHasChanges(Version version) throws ESException {
		if (hasNoChanges(version)) {
			throw new ESHistoryTrimmedException("The server no longer has the changes up to version " //$NON-NLS-1$
				+ getTrimmedTo(version) + " of this project. A local copy that is older has to be checked out again;" //$NON-NLS-1$
				+ " its unsent changes stay in the old copy."); //$NON-NLS-1$
		}
		if (version.getChanges() instanceof ChangePackage && isDamaged((ChangePackage) version.getChanges())) {
			throw new ESException("What changed in version " + version.getPrimarySpec().getIdentifier() //$NON-NLS-1$
				+ " is damaged on the server: EMFStore 2.0.0 stored links instead of the changes. The latest version" //$NON-NLS-1$
				+ " is complete, so check the project out again; unsent changes stay in the old copy."); //$NON-NLS-1$
		}
	}

	/* 2.0.0 stored operations as links to a resource that existed only in memory */
	private static boolean isDamaged(ChangePackage changes) {
		final Iterator<AbstractOperation> operations = ((InternalEList<AbstractOperation>) changes.getOperations())
			.basicIterator();
		while (operations.hasNext()) {
			if (operations.next().eIsProxy()) {
				return true;
			}
		}
		return false;
	}
}
