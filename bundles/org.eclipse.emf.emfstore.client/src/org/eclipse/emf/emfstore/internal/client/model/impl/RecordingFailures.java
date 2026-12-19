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
package org.eclipse.emf.emfstore.internal.client.model.impl;

import org.eclipse.emf.emfstore.client.exceptions.ESRecordingFailedException;

/**
 * Hands a recording failure from the {@link OperationRecorder} to the command stack that ran the command.
 * <p>
 * The recorder is notified through the observer bus and the collection's observer list, which both swallow
 * exceptions, so it cannot throw to the stack itself. It reports the failure here instead, on the thread that made
 * the change, and the stack takes it once the outermost command has completed.
 */
public final class RecordingFailures {

	private static final ThreadLocal<RecordingFailure> PENDING = new ThreadLocal<RecordingFailure>();

	private RecordingFailures() {
	}

	/**
	 * A failure of one recorder during the current command.
	 */
	public static final class RecordingFailure {

		private final OperationRecorder recorder;
		private final RuntimeException cause;

		RecordingFailure(OperationRecorder recorder, RuntimeException cause) {
			this.recorder = recorder;
			this.cause = cause;
		}

		/**
		 * @return the exception the recorder failed with
		 */
		public RuntimeException getCause() {
			return cause;
		}

		/**
		 * The command's changes have been rolled back: the recorder may record again.
		 *
		 * @return the exception to throw to the command's caller
		 */
		public ESRecordingFailedException rolledBack() {
			recorder.resumeAfterFailure();
			return new ESRecordingFailedException(
				"EMFStore could not record a change; the command was rolled back: " + cause, //$NON-NLS-1$
				true, cause);
		}

		/**
		 * The command's changes could not be rolled back: the project is marked as holding unrecorded changes,
		 * and the recorder may record again.
		 *
		 * @return the exception to throw to the command's caller
		 */
		public ESRecordingFailedException notRolledBack() {
			recorder.getProjectSpaceBase().markUnrecordedChanges(cause);
			recorder.resumeAfterFailure();
			return new ESRecordingFailedException(
				"EMFStore could not record a change, and the command's changes could not be rolled back. " //$NON-NLS-1$
					+ "Commit, update and sync of the project are refused until it is checked out again: " //$NON-NLS-1$
					+ cause,
				false, cause);
		}
	}

	static void report(OperationRecorder recorder, RuntimeException cause) {
		if (PENDING.get() == null) {
			PENDING.set(new RecordingFailure(recorder, cause));
		}
	}

	/**
	 * Takes the failure reported on this thread since the last call, if any.
	 *
	 * @return the failure, or {@code null}
	 */
	public static RecordingFailure take() {
		final RecordingFailure failure = PENDING.get();
		PENDING.remove();
		return failure;
	}
}
