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
package org.eclipse.emf.emfstore.internal.client.model.changeTracking.commands;

import org.eclipse.emf.emfstore.client.exceptions.ESRecordingFailedException;
import org.eclipse.emf.emfstore.internal.client.model.impl.RecordingFailures;
import org.eclipse.emf.emfstore.internal.client.model.impl.RecordingFailures.RecordingFailure;

/**
 * Thrown inside a transaction to make the transactional command stack roll back a command whose changes EMFStore
 * could not record. The stack catches it once the rollback is done and throws {@link #rolledBack()} instead.
 */
public final class RecordingRollback extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final transient RecordingFailure failure;

	private RecordingRollback(RecordingFailure failure) {
		super(failure.getCause());
		this.failure = failure;
	}

	/**
	 * Takes the recording failure reported on this thread, if any, for a stack that will roll the command back.
	 *
	 * @return the exception to throw inside the transaction, or {@code null} if recording did not fail
	 */
	public static RecordingRollback take() {
		final RecordingFailure failure = RecordingFailures.take();
		return failure == null ? null : new RecordingRollback(failure);
	}

	/**
	 * Takes the recording failure reported on this thread, if any, for a stack that cannot roll the command back,
	 * and throws it: the project is then marked as holding unrecorded changes.
	 *
	 * @throws ESRecordingFailedException if recording failed
	 */
	public static void throwIfFailed() throws ESRecordingFailedException {
		final RecordingFailure failure = RecordingFailures.take();
		if (failure != null) {
			throw failure.notRolledBack();
		}
	}

	/**
	 * Drops a failure left over on this thread by a command that ended some other way. The recorder marks its
	 * project when the next command starts.
	 */
	public static void discardStale() {
		RecordingFailures.take();
	}

	/**
	 * To be called once the transaction has been rolled back.
	 *
	 * @return the exception to throw to the command's caller
	 */
	public ESRecordingFailedException rolledBack() {
		return failure.rolledBack();
	}

	/**
	 * To be called if the transaction could not be rolled back after all.
	 *
	 * @return the exception to throw to the command's caller
	 */
	public ESRecordingFailedException notRolledBack() {
		return failure.notRolledBack();
	}
}
