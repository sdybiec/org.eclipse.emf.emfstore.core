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

import java.time.Instant;

import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * A read-only copy of a project that follows the newest version on the server, for applications that only read. It is
 * opened with {@link ESServer#openReplica}.
 * <p>
 * It is not part of the workspace, and has no local changes, no undo and no history. Many threads can read at the same
 * time. Changes that arrive are applied to a model in memory while no thread reads it.
 * </p>
 *
 * @since 2.7
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESReplica extends AutoCloseable {

	/**
	 * Reads the model.
	 *
	 * @param <T> the type of the result
	 * @param <E> the type of exception that the reader throws
	 */
	@FunctionalInterface
	interface Reader<T, E extends Exception> {

		/**
		 * Reads the model. The model doesn't change until this method returns.
		 *
		 * @param model the model
		 * @return the result
		 * @throws E if reading fails
		 */
		T read(ESReplicaModel model) throws E;
	}

	/**
	 * Reads the model. All that the reader sees belongs to one version.
	 * <p>
	 * An update waits until the reader returns, and later readers wait for the update unless there are
	 * {@link ESReplicaOptions#setTwoCopies(boolean) two copies}, so the reader must be quick and must not wait for the
	 * network. It returns values or copies: elements of the model must not be used after it returned, and never be
	 * changed.
	 * </p>
	 * <p>
	 * A reader can call this method again, and sees the same version there.
	 * </p>
	 *
	 * @param <T> the type of the result
	 * @param <E> the type of exception that the reader throws
	 * @param reader the reader, which can run at the same time as others
	 * @return what the reader returned
	 * @throws E if the reader throws it
	 * @throws IllegalStateException if applying changes failed and neither the server nor the folder of this replica has
	 *             a usable copy
	 */
	<T, E extends Exception> T read(Reader<T, E> reader) throws E;

	/**
	 * @return the version that this replica has
	 */
	ESPrimaryVersionSpec getVersion();

	/**
	 * Tells how old the data may be: the replica had the newest version at this time. While news arrive at once, that is
	 * a few seconds ago at most.
	 *
	 * @return the time, or <code>null</code> if the replica was opened from its folder and hasn't reached the server yet
	 */
	Instant getLastCurrent();

	/**
	 * @return whether the server reports new versions at once. If not, the replica asks for them now and then.
	 */
	boolean isConnected();

	/**
	 * Tells why the replica may be out of date. It keeps trying by itself, unless the project was deleted.
	 *
	 * @return the last failure to reach the server, to sign in or to update, or <code>null</code> if the last attempt
	 *         succeeded
	 */
	ESException getProblem();

	/**
	 * Brings the replica up to date now. This is not needed normally. Must not be called by a reader.
	 *
	 * @throws ESException if that fails; the replica keeps the version it has
	 */
	void refresh() throws ESException;

	/**
	 * Creates a cache for results that are computed from the model, such as pages of a web application. A replica can have
	 * several.
	 *
	 * @param maxBytes how much memory the results may take, in bytes, approximately
	 * @return an empty cache
	 * @since 2.8
	 */
	ESReplicaViewCache createViewCache(long maxBytes);

	/**
	 * Creates a cache like {@link #createViewCache(long)}, with a choice of which results it drops, and when.
	 *
	 * @param options what the cache drops, and when. Later changes of the options have no effect on it.
	 * @return an empty cache
	 * @throws IllegalArgumentException if the options set nothing, or both a limit in bytes and one in entries
	 * @since 2.11
	 */
	ESReplicaViewCache createViewCache(ESReplicaViewCacheOptions options);

	/**
	 * Stops following the server, and saves the model if the replica has a folder. The model can still be read. Must not
	 * be called by a reader.
	 */
	void close();
}
