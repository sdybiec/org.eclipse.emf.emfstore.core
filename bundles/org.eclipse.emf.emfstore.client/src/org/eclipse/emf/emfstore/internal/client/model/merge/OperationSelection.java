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

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.emfstore.client.exceptions.ESDependentOperationsException;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;

/**
 * Some of a project's local operations, to be handled without the others. Everything is tried on copies of the project,
 * so finding out that operations can't be separated changes nothing.
 */
public final class OperationSelection {

	private static final String DEPENDENT = "The chosen changes depend on other local changes, or the others on them."; //$NON-NLS-1$

	private final Project project;
	private final AbstractChangePackage localChanges;
	private final List<AbstractOperation> chosen = new ArrayList<AbstractOperation>();
	private final List<AbstractOperation> others = new ArrayList<AbstractOperation>();

	/**
	 * Constructor.
	 *
	 * @param project the project with all its local changes
	 * @param localChanges the local changes
	 * @param identifiers the identifiers of the chosen operations
	 * @throws IllegalArgumentException if one of them isn't a local operation
	 */
	public OperationSelection(Project project, AbstractChangePackage localChanges, Collection<String> identifiers) {
		this.project = project;
		this.localChanges = localChanges;
		final Set<String> missing = new HashSet<String>(identifiers);
		final ESCloseableIterable<AbstractOperation> operations = localChanges.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				if (missing.remove(operation.getIdentifier())) {
					chosen.add(operation);
				} else {
					others.add(operation);
				}
			}
		} finally {
			operations.close();
		}
		if (!missing.isEmpty()) {
			throw new IllegalArgumentException("Not among the local operations: " + missing); //$NON-NLS-1$
		}
	}

	/** @return the chosen operations, in the order they were made */
	public List<AbstractOperation> getChosen() {
		return chosen;
	}

	/** @return the other operations, in the order they were made */
	public List<AbstractOperation> getOthers() {
		return others;
	}

	/**
	 * Makes the project as it would be with only the chosen operations.
	 *
	 * @return a copy
	 */
	public Project copyWithChosen() {
		return copyWith(chosen);
	}

	/**
	 * Checks that making the chosen operations first and the others after them leads to the same project.
	 *
	 * @throws ESDependentOperationsException if it doesn't
	 */
	public void checkChosenFirst() throws ESDependentOperationsException {
		checkSeparable(chosen, others);
	}

	/**
	 * Checks that the chosen operations can be undone, and how.
	 *
	 * @return whether reversing them, last to first, is enough. If not, all operations have to be reversed and the
	 *         others made again.
	 * @throws ESDependentOperationsException if the others need the chosen ones
	 */
	public boolean checkUndoChosen() throws ESDependentOperationsException {
		final long expected = checkSeparable(others, chosen);
		final Project copy = ModelUtil.clone(project);
		try {
			apply(copy, reverse(chosen));
			return checksum(copy) == expected;
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			return false;
		}
	}

	/* returns the checksum after the first operations */
	private long checkSeparable(List<AbstractOperation> first, List<AbstractOperation> second)
		throws ESDependentOperationsException {
		final long between;
		final boolean same;
		try {
			final Project copy = copyWith(first);
			between = checksum(copy);
			apply(copy, second);
			same = checksum(copy) == checksum(project);
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			throw new ESDependentOperationsException(DEPENDENT, e);
		}
		if (!same) {
			throw new ESDependentOperationsException(DEPENDENT);
		}
		return between;
	}

	private Project copyWith(List<AbstractOperation> operations) {
		final Project copy = ProjectStates.copyBase(project, localChanges);
		apply(copy, operations);
		return copy;
	}

	private static void apply(Project project, List<AbstractOperation> operations) {
		for (final AbstractOperation operation : operations) {
			operation.apply(project);
		}
	}

	/**
	 * Reverses operations.
	 *
	 * @param operations the operations
	 * @return operations that undo them, in the order to apply
	 */
	public static List<AbstractOperation> reverse(List<AbstractOperation> operations) {
		final List<AbstractOperation> reversed = new ArrayList<AbstractOperation>(operations.size());
		for (int i = operations.size() - 1; i >= 0; i--) {
			reversed.add(operations.get(i).reverse());
		}
		return reversed;
	}

	private static long checksum(Project project) {
		try {
			return ModelUtil.computeChecksum(project);
		} catch (final SerializationException e) {
			throw new IllegalStateException(e);
		}
	}
}
