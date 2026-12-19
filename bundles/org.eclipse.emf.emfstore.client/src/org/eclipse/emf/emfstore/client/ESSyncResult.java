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

import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * What {@link ESLocalProject#sync(ESSyncOptions, org.eclipse.core.runtime.IProgressMonitor)} did.
 *
 * @since 1.10
 * @noextend This class is not intended to be subclassed by clients.
 */
public final class ESSyncResult {

	private final ESPrimaryVersionSpec baseVersion;
	private final int incomingOperations;
	private final int outgoingOperations;
	private final int attempts;

	/**
	 * @param baseVersion the project's base version after the sync
	 * @param incomingOperations how many operations the sync received
	 * @param outgoingOperations how many operations the sync committed
	 * @param attempts how many attempts the sync took
	 */
	public ESSyncResult(ESPrimaryVersionSpec baseVersion, int incomingOperations, int outgoingOperations,
		int attempts) {
		this.baseVersion = baseVersion;
		this.incomingOperations = incomingOperations;
		this.outgoingOperations = outgoingOperations;
		this.attempts = attempts;
	}

	/**
	 * @return the project's base version after the sync
	 */
	public ESPrimaryVersionSpec getBaseVersion() {
		return baseVersion;
	}

	/**
	 * @return how many operations the sync received from the server
	 */
	public int getIncomingOperations() {
		return incomingOperations;
	}

	/**
	 * @return how many operations the sync committed; 0 if there was nothing to commit
	 */
	public int getOutgoingOperations() {
		return outgoingOperations;
	}

	/**
	 * @return whether the sync made a new version on the server
	 */
	public boolean isCommitted() {
		return outgoingOperations > 0;
	}

	/**
	 * @return how many attempts the sync took, at least 1
	 */
	public int getAttempts() {
		return attempts;
	}

	@Override
	public String toString() {
		return "ESSyncResult[base=" + baseVersion + ", in=" + incomingOperations + ", out=" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			+ outgoingOperations + ", attempts=" + attempts + "]"; //$NON-NLS-1$ //$NON-NLS-2$
	}
}
