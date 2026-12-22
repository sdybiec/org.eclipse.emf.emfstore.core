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
package org.eclipse.emf.emfstore.internal.client.test.contract;

import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.MergeMode;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.junit.After;
import org.junit.Before;

/**
 * The same contract with {@link MergeMode#OPERATIONS}, which updates still use for models that the merge by property
 * does not support.
 */
public class UpdateCommitSyncByOperationContractTest extends UpdateCommitSyncContractTest {

	@Before
	public void mergeByOperation() {
		Configuration.getClientBehavior().setMergeMode(MergeMode.OPERATIONS);
	}

	@After
	public void mergeByDefault() {
		Configuration.getClientBehavior().setMergeMode(null);
	}
}
