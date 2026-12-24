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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * What {@link ESLocalProject#sync(ESSyncOptions, org.eclipse.core.runtime.IProgressMonitor)} did.
 *
 * @since 2.0
 * @noextend This class is not intended to be subclassed by clients.
 */
public final class ESSyncResult {

	private final ESPrimaryVersionSpec baseVersion;
	private final int incomingOperations;
	private final int outgoingOperations;
	private final int attempts;
	private final List<ESDuplicateKey> duplicateKeys;

	/**
	 * @param baseVersion the project's base version after the sync
	 * @param incomingOperations how many operations the sync received
	 * @param outgoingOperations how many operations the sync committed
	 * @param attempts how many attempts the sync took
	 */
	public ESSyncResult(ESPrimaryVersionSpec baseVersion, int incomingOperations, int outgoingOperations,
		int attempts) {
		this(baseVersion, incomingOperations, outgoingOperations, attempts, Collections.<ESDuplicateKey> emptyList());
	}

	/**
	 * @param baseVersion the project's base version after the sync
	 * @param incomingOperations how many operations the sync received
	 * @param outgoingOperations how many operations the sync committed
	 * @param attempts how many attempts the sync took
	 * @param duplicateKeys the duplicate keys the sync reported
	 * @since 2.1
	 */
	public ESSyncResult(ESPrimaryVersionSpec baseVersion, int incomingOperations, int outgoingOperations,
		int attempts, List<ESDuplicateKey> duplicateKeys) {
		this.baseVersion = baseVersion;
		this.incomingOperations = incomingOperations;
		this.outgoingOperations = outgoingOperations;
		this.attempts = attempts;
		this.duplicateKeys = Collections.unmodifiableList(new ArrayList<ESDuplicateKey>(duplicateKeys));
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

	/**
	 * Elements of one list that have the same key, as the sync found them before its commit. Only those are included
	 * that the received or the committed changes have a part in; {@link ESLocalProject#findDuplicateKeys()} finds all.
	 * One that an {@link org.eclipse.emf.emfstore.client.observer.ESDuplicateKeyObserver} repaired is still included.
	 *
	 * @return the duplicates; empty if there are none
	 * @since 2.1
	 */
	public List<ESDuplicateKey> getDuplicateKeys() {
		return duplicateKeys;
	}

	@Override
	public String toString() {
		return "ESSyncResult[base=" + baseVersion + ", in=" + incomingOperations + ", out=" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			+ outgoingOperations + ", attempts=" + attempts + "]"; //$NON-NLS-1$ //$NON-NLS-2$
	}
}
