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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

import org.eclipse.emf.ecore.EPackage;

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
	private boolean twoCopies;
	private Predicate<? super EPackage> acceptedPackages;
	private final List<ESReplicaIndex<?, ?>> indexes = new ArrayList<ESReplicaIndex<?, ?>>();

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

	/**
	 * @return whether the replica keeps two copies of the model
	 * @since 2.8
	 */
	public boolean isTwoCopies() {
		return twoCopies;
	}

	/**
	 * With two copies of the model, readers never wait for an update: the changes are applied to the copy that nobody
	 * reads, new readers get that one, and the other copy follows when its last reader has returned. It costs twice the
	 * memory and applies each change twice.
	 *
	 * @param twoCopies whether to keep two copies; <code>false</code> by default
	 * @return these options
	 * @since 2.8
	 */
	public ESReplicaOptions setTwoCopies(boolean twoCopies) {
		this.twoCopies = twoCopies;
		return this;
	}

	/**
	 * @return what tells which packages the application can read, or <code>null</code> if it reads every model
	 * @since 2.8
	 */
	public Predicate<? super EPackage> getAcceptedPackages() {
		return acceptedPackages;
	}

	/**
	 * Tells which versions of its metamodel the application can read. When the project on the server is upgraded to
	 * another one, readers go on with the version they have, and {@link ESReplica#getProblem()} is an
	 * {@link org.eclipse.emf.emfstore.server.exceptions.ESPackageNotAcceptedException}. Without this option, readers get
	 * the upgraded model. {@link ESServer#openReplica} fails with the same exception, and doesn't use a saved model with
	 * such a package.
	 * <p>
	 * After it refused a model, the replica looks again every 15 minutes and at each {@link ESReplica#refresh()}, because
	 * it has to load the whole model for that.
	 * </p>
	 *
	 * @param acceptedPackages returns whether the application can read elements of a package. It is called with each
	 *            package that an element of the model belongs to, except Ecore, by any thread. <code>null</code>, the
	 *            default, to accept every package.
	 * @return these options
	 * @since 2.8
	 */
	public ESReplicaOptions setAcceptedPackages(Predicate<? super EPackage> acceptedPackages) {
		this.acceptedPackages = acceptedPackages;
		return this;
	}

	/**
	 * @return the indexes, which can't be changed here
	 * @since 2.8
	 */
	public List<ESReplicaIndex<?, ?>> getIndexes() {
		return Collections.unmodifiableList(indexes);
	}

	/**
	 * @param index an index to find elements with, see {@link ESReplicaModel#find(ESReplicaIndex, Object)}
	 * @return these options
	 * @since 2.8
	 */
	public ESReplicaOptions addIndex(ESReplicaIndex<?, ?> index) {
		indexes.add(Objects.requireNonNull(index));
		return this;
	}

	private static long notNegative(long value, String name) {
		if (value < 0) {
			throw new IllegalArgumentException(name + " < 0"); //$NON-NLS-1$
		}
		return value;
	}
}
