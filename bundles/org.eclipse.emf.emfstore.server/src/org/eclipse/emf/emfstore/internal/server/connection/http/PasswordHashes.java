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
package org.eclipse.emf.emfstore.internal.server.connection.http;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;

/**
 * Keeps password hashes on the server. A client has no use for them, and whoever gets one can try passwords against it
 * without the server noticing.
 */
final class PasswordHashes {

	private PasswordHashes() {
	}

	/**
	 * Removes the hashes of all users in an answer.
	 *
	 * @param <T>
	 *            the type of the answer
	 * @param answer
	 *            the answer, which may be an object of the server's own model
	 * @return the answer itself if it contains no hash, else a copy without them
	 */
	static <T extends EObject> T remove(T answer) {
		if (answer == null || !containsHash(answer)) {
			return answer;
		}
		final T copy = ModelUtil.clone(answer);
		final TreeIterator<EObject> contents = EcoreUtil.getAllContents(java.util.Collections.singleton(copy));
		while (contents.hasNext()) {
			final EObject next = contents.next();
			if (next instanceof ACUser) {
				((ACUser) next).setPassword(null);
			}
		}
		return copy;
	}

	/**
	 * Removes the hashes of all users in a list.
	 *
	 * @param <T>
	 *            the type of the elements
	 * @param answers
	 *            the answers
	 * @return a new list
	 */
	static <T extends EObject> List<T> remove(List<T> answers) {
		if (answers == null) {
			return null;
		}
		final List<T> result = new ArrayList<T>(answers.size());
		for (final T answer : answers) {
			result.add(remove(answer));
		}
		return result;
	}

	private static boolean containsHash(EObject answer) {
		final TreeIterator<EObject> contents = EcoreUtil.getAllContents(java.util.Collections.singleton(answer));
		while (contents.hasNext()) {
			final EObject next = contents.next();
			if (next instanceof ACUser && ((ACUser) next).getPassword() != null) {
				return true;
			}
		}
		return false;
	}
}
