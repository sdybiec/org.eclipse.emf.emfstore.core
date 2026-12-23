/*******************************************************************************
 * Copyright (c) 2014 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Edgar Mueller, Neil Mackenzie - initial API and implementation
 *
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Keeps the named workspaces of this process, each under the directory name derived from its id.
 * <p>
 * The registry is safe to use from many threads: concurrent first access to the same id creates one workspace,
 * and a workspace is initialized at most once. Two ids that differ only in case are different workspaces with
 * different directories, also on case-insensitive file systems.
 * </p>
 */
public final class WorkspaceLocator {

	private static final ConcurrentMap<String, ESWorkspaceProviderImpl> WORKSPACE_PROVIDER_MAP = new ConcurrentHashMap<String, ESWorkspaceProviderImpl>();

	private static final char ESCAPE = '~';

	private WorkspaceLocator() {
	}

	/**
	 * Returns the directory name used for the workspace with the given id.
	 * <p>
	 * Lower-case ASCII letters, digits, '-' and '_' are kept; every other character, upper-case letters included,
	 * is written as '~' followed by the two hex digits of each of its UTF-8 bytes. The result is never empty,
	 * contains no path separator or '.', and differs for any two different ids.
	 * </p>
	 *
	 * @param workspaceProviderId the workspace id, for example a user name
	 * @return the directory name
	 * @throws IllegalArgumentException if the id is <code>null</code> or empty
	 */
	public static String toDirectoryName(String workspaceProviderId) {
		if (workspaceProviderId == null || workspaceProviderId.length() == 0) {
			throw new IllegalArgumentException("A workspace id must not be null or empty."); //$NON-NLS-1$
		}
		final StringBuilder name = new StringBuilder();
		for (final byte b : workspaceProviderId.getBytes(StandardCharsets.UTF_8)) {
			final char c = (char) (b & 0xFF);
			if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '_') {
				name.append(c);
			} else {
				name.append(ESCAPE).append(Character.forDigit(c >> 4 & 0xF, 16))
					.append(Character.forDigit(c & 0xF, 16));
			}
		}
		return name.toString();
	}

	/**
	 * Returns the workspace with the given id, creating and initializing it on first use.
	 *
	 * @param workspaceProviderId the workspace id
	 * @return the initialized workspace
	 */
	public static ESWorkspaceProviderImpl getWorkspaceById(String workspaceProviderId) {
		final String directoryName = toDirectoryName(workspaceProviderId);
		for (;;) {
			ESWorkspaceProviderImpl provider = WORKSPACE_PROVIDER_MAP.get(directoryName);
			if (provider == null) {
				final ESWorkspaceProviderImpl created = new ESWorkspaceProviderImpl(workspaceProviderId,
					directoryName);
				provider = WORKSPACE_PROVIDER_MAP.putIfAbsent(directoryName, created);
				if (provider == null) {
					provider = created;
				}
			}
			if (provider.ensureInitialized()) {
				return provider;
			}
			// disposed between lookup and use: drop it and create a fresh one
			WORKSPACE_PROVIDER_MAP.remove(directoryName, provider);
		}
	}

	/**
	 * Same as {@link #getWorkspaceById(String)}.
	 *
	 * @param workspaceProviderId the workspace id
	 * @return the initialized workspace
	 */
	public static ESWorkspaceProviderImpl createWorkspaceProviderFor(String workspaceProviderId) {
		return getWorkspaceById(workspaceProviderId);
	}

	/**
	 * Returns the workspace with the given id if it is open, without creating it.
	 *
	 * @param workspaceProviderId the workspace id
	 * @return the workspace, or <code>null</code>
	 */
	public static ESWorkspaceProviderImpl find(String workspaceProviderId) {
		final ESWorkspaceProviderImpl provider = WORKSPACE_PROVIDER_MAP.get(toDirectoryName(workspaceProviderId));
		return provider == null || provider.isDisposed() ? null : provider;
	}

	/**
	 * Whether a workspace with the given id is open.
	 *
	 * @param workspaceProviderId the workspace id
	 * @return <code>true</code> if it is open
	 */
	public static boolean hasId(String workspaceProviderId) {
		return find(workspaceProviderId) != null;
	}

	/**
	 * Removes the workspace with the given id from the registry without disposing it.
	 *
	 * @param workspaceProviderId the workspace id
	 */
	public static void removeWorkspaceProviderFor(String workspaceProviderId) {
		WORKSPACE_PROVIDER_MAP.remove(toDirectoryName(workspaceProviderId));
	}

	/**
	 * Removes the given workspace from the registry, if it is still registered.
	 *
	 * @param provider the workspace
	 */
	static void remove(ESWorkspaceProviderImpl provider) {
		if (provider.getDirectoryName() != null) {
			WORKSPACE_PROVIDER_MAP.remove(provider.getDirectoryName(), provider);
		}
	}

	/**
	 * Returns the open named workspaces.
	 *
	 * @return a snapshot of the open workspaces
	 */
	public static Collection<ESWorkspaceProviderImpl> getWorkspaces() {
		return new ArrayList<ESWorkspaceProviderImpl>(WORKSPACE_PROVIDER_MAP.values());
	}

	/**
	 * Disposes every named workspace that no session holds and that has not been used for at least the given time.
	 * Meant to be called periodically, for example by a web application's session reaper.
	 *
	 * @param idleMillis how long a workspace must have been unused
	 * @return the number of workspaces disposed
	 */
	public static int disposeUnused(long idleMillis) {
		int disposed = 0;
		for (final ESWorkspaceProviderImpl provider : getWorkspaces()) {
			if (provider.disposeIfUnused(idleMillis)) {
				disposed++;
			}
		}
		return disposed;
	}
}
