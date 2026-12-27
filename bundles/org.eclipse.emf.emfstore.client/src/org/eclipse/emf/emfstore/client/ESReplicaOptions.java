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

import java.io.File;

/**
 * Options for {@link ESServer#openReplica}. Every option has a default, so {@code new ESReplicaOptions()} is a valid
 * argument.
 *
 * @since 2.7
 * @noextend This class is not intended to be subclassed by clients.
 */
public final class ESReplicaOptions {

	/** Default for {@link #setCollectMs(long)}: one second. */
	public static final long DEFAULT_COLLECT_MS = 1000L;

	/** Default for {@link #setSaveIntervalMs(long)}: five minutes. */
	public static final long DEFAULT_SAVE_INTERVAL_MS = 300000L;

	/** Default for {@link #setVerifyIntervalMs(long)}: ten minutes. */
	public static final long DEFAULT_VERIFY_INTERVAL_MS = 600000L;

	private File folder;
	private long collectMs = DEFAULT_COLLECT_MS;
	private long saveIntervalMs = DEFAULT_SAVE_INTERVAL_MS;
	private long verifyIntervalMs = DEFAULT_VERIFY_INTERVAL_MS;
	private ESReplicaListener listener;

	/**
	 * @return the folder that the replica saves the model in, or <code>null</code>
	 */
	public File getFolder() {
		return folder;
	}

	/**
	 * With a folder, a replica that is opened again starts with the model it saved. It then opens even if the server
	 * can't be reached, and receives only what changed since.
	 *
	 * @param folder a folder that only this replica uses, which is created if needed; <code>null</code>, the default,
	 *            to keep the model in memory only
	 * @return these options
	 */
	public ESReplicaOptions setFolder(File folder) {
		this.folder = folder;
		return this;
	}

	/**
	 * @return how long the replica waits after it heard of a new version
	 */
	public long getCollectMs() {
		return collectMs;
	}

	/**
	 * @param collectMs how long to wait after hearing of a new version, at least 0, so that several commits in quick
	 *            succession cause one update
	 * @return these options
	 */
	public ESReplicaOptions setCollectMs(long collectMs) {
		this.collectMs = notNegative(collectMs, "collectMs"); //$NON-NLS-1$
		return this;
	}

	/**
	 * @return how often a changed model is saved
	 */
	public long getSaveIntervalMs() {
		return saveIntervalMs;
	}

	/**
	 * @param saveIntervalMs how often to save a changed model in the folder, at least 0. It is also saved when the
	 *            replica is closed.
	 * @return these options
	 */
	public ESReplicaOptions setSaveIntervalMs(long saveIntervalMs) {
		this.saveIntervalMs = notNegative(saveIntervalMs, "saveIntervalMs"); //$NON-NLS-1$
		return this;
	}

	/**
	 * @return how often a changed model is compared with the checksum of the server
	 */
	public long getVerifyIntervalMs() {
		return verifyIntervalMs;
	}

	/**
	 * Computing the checksum takes time in proportion to the size of the model, so it isn't done for each update. If the
	 * checksum is wrong, the replica loads the whole model again. Readers don't wait for it.
	 *
	 * @param verifyIntervalMs how often to compare a changed model with the checksum of the server; 0 after each update
	 * @return these options
	 */
	public ESReplicaOptions setVerifyIntervalMs(long verifyIntervalMs) {
		this.verifyIntervalMs = notNegative(verifyIntervalMs, "verifyIntervalMs"); //$NON-NLS-1$
		return this;
	}

	/**
	 * @return the listener, or <code>null</code>
	 */
	public ESReplicaListener getListener() {
		return listener;
	}

	/**
	 * @param listener what to call when the model has changed, or <code>null</code>
	 * @return these options
	 */
	public ESReplicaOptions setListener(ESReplicaListener listener) {
		this.listener = listener;
		return this;
	}

	private static long notNegative(long value, String name) {
		if (value < 0) {
			throw new IllegalArgumentException(name + " < 0"); //$NON-NLS-1$
		}
		return value;
	}
}
