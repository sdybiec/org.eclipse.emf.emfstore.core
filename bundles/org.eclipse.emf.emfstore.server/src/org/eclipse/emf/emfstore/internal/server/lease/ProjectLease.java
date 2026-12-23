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
package org.eclipse.emf.emfstore.internal.server.lease;

/**
 * A grant of a project's lease: the right to update and then commit without another client committing
 * in between. It travels as a plain string, so any transport can carry it.
 */
public final class ProjectLease {

	private static final String SEPARATOR = ";"; //$NON-NLS-1$

	private final String token;
	private final long fence;
	private final long durationMs;

	/**
	 * @param token the token that names this grant
	 * @param fence a number that increases with every grant for the project
	 * @param durationMs how long the lease lasts unless renewed
	 */
	public ProjectLease(String token, long fence, long durationMs) {
		if (token == null || token.contains(SEPARATOR)) {
			throw new IllegalArgumentException("invalid lease token: " + token); //$NON-NLS-1$
		}
		this.token = token;
		this.fence = fence;
		this.durationMs = durationMs;
	}

	/**
	 * @return the token that names this grant
	 */
	public String getToken() {
		return token;
	}

	/**
	 * @return a number that increases with every grant for the project
	 */
	public long getFence() {
		return fence;
	}

	/**
	 * @return how long the lease lasts unless renewed, in milliseconds
	 */
	public long getDurationMs() {
		return durationMs;
	}

	/**
	 * @return the lease as a string for the wire
	 */
	public String toWire() {
		return token + SEPARATOR + fence + SEPARATOR + durationMs;
	}

	/**
	 * @param wire a string made by {@link #toWire()}
	 * @return the lease
	 */
	public static ProjectLease fromWire(String wire) {
		final String[] parts = wire == null ? new String[0] : wire.split(SEPARATOR);
		if (parts.length != 3) {
			throw new IllegalArgumentException("invalid lease: " + wire); //$NON-NLS-1$
		}
		return new ProjectLease(parts[0], Long.parseLong(parts[1]), Long.parseLong(parts[2]));
	}

	@Override
	public String toString() {
		return "ProjectLease[" + fence + "]"; //$NON-NLS-1$ //$NON-NLS-2$
	}
}
