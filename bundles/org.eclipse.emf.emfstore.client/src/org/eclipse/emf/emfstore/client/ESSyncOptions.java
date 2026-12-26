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

import org.eclipse.emf.emfstore.client.callbacks.ESCommitCheck;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;

/**
 * Options for {@link ESLocalProject#sync(ESSyncOptions, org.eclipse.core.runtime.IProgressMonitor)}.
 * Every option has a default, so {@code new ESSyncOptions()} is a valid argument.
 *
 * @since 2.0
 * @noextend This class is not intended to be subclassed by clients.
 */
public final class ESSyncOptions {

	/** Default for {@link #setMaxLeaseWaitMs(long)}: two minutes. */
	public static final long DEFAULT_MAX_LEASE_WAIT_MS = 120000L;

	/** Default for {@link #setMaxAttempts(int)}. */
	public static final int DEFAULT_MAX_ATTEMPTS = 3;

	/** Default for {@link #setRetryBackoffMs(long)}. */
	public static final long DEFAULT_RETRY_BACKOFF_MS = 500L;

	private String logMessage;
	private long maxLeaseWaitMs = DEFAULT_MAX_LEASE_WAIT_MS;
	private int maxAttempts = DEFAULT_MAX_ATTEMPTS;
	private long retryBackoffMs = DEFAULT_RETRY_BACKOFF_MS;
	private ESUpdateCallback updateCallback = ESUpdateCallback.NOCALLBACK;
	private ESCommitCheck commitCheck;

	/**
	 * @return the log message of the commit a sync makes, or {@code null} for the default message
	 */
	public String getLogMessage() {
		return logMessage;
	}

	/**
	 * @param logMessage the log message of the commit a sync makes; {@code null} for the default
	 * @return these options
	 */
	public ESSyncOptions setLogMessage(String logMessage) {
		this.logMessage = logMessage;
		return this;
	}

	/**
	 * @return how long one attempt waits in line for the project lease
	 */
	public long getMaxLeaseWaitMs() {
		return maxLeaseWaitMs;
	}

	/**
	 * @param maxLeaseWaitMs how long one attempt waits in line for the project lease, at least 0
	 * @return these options
	 */
	public ESSyncOptions setMaxLeaseWaitMs(long maxLeaseWaitMs) {
		if (maxLeaseWaitMs < 0) {
			throw new IllegalArgumentException("maxLeaseWaitMs < 0"); //$NON-NLS-1$
		}
		this.maxLeaseWaitMs = maxLeaseWaitMs;
		return this;
	}

	/**
	 * @return how many times a sync is attempted before it gives up
	 */
	public int getMaxAttempts() {
		return maxAttempts;
	}

	/**
	 * A sync starts again from taking the lease when the lease could not be taken in time or was lost.
	 *
	 * @param maxAttempts how many times a sync is attempted, at least 1
	 * @return these options
	 */
	public ESSyncOptions setMaxAttempts(int maxAttempts) {
		if (maxAttempts < 1) {
			throw new IllegalArgumentException("maxAttempts < 1"); //$NON-NLS-1$
		}
		this.maxAttempts = maxAttempts;
		return this;
	}

	/**
	 * @return the pause before the second attempt; it doubles for each further attempt
	 */
	public long getRetryBackoffMs() {
		return retryBackoffMs;
	}

	/**
	 * @param retryBackoffMs the pause before the second attempt, at least 0; it doubles for each further
	 *            attempt
	 * @return these options
	 */
	public ESSyncOptions setRetryBackoffMs(long retryBackoffMs) {
		if (retryBackoffMs < 0) {
			throw new IllegalArgumentException("retryBackoffMs < 0"); //$NON-NLS-1$
		}
		this.retryBackoffMs = retryBackoffMs;
		return this;
	}

	/**
	 * @return the callback of the update a sync makes; it resolves conflicts
	 */
	public ESUpdateCallback getUpdateCallback() {
		return updateCallback;
	}

	/**
	 * Sets the callback of the update a sync makes. Its
	 * {@link ESUpdateCallback#conflictOccurred(org.eclipse.emf.emfstore.server.ESConflictSet, org.eclipse.core.runtime.IProgressMonitor)
	 * conflictOccurred} is the merge policy: it runs while the sync holds the lease, so it must decide
	 * without asking a person, and decide the same way on every client.
	 *
	 * @param updateCallback the callback; {@code null} for {@link ESUpdateCallback#NOCALLBACK}
	 * @return these options
	 */
	public ESSyncOptions setUpdateCallback(ESUpdateCallback updateCallback) {
		this.updateCallback = updateCallback == null ? ESUpdateCallback.NOCALLBACK : updateCallback;
		return this;
	}

	/**
	 * @return what decides whether the sync may commit, or {@code null} if it always may
	 * @since 2.4
	 */
	public ESCommitCheck getCommitCheck() {
		return commitCheck;
	}

	/**
	 * Sets a check that can stop the commit a sync makes, after the update. The sync then throws the check's exception.
	 *
	 * @param commitCheck the check; {@code null} for none
	 * @return these options
	 * @since 2.4
	 */
	public ESSyncOptions setCommitCheck(ESCommitCheck commitCheck) {
		this.commitCheck = commitCheck;
		return this;
	}
}
