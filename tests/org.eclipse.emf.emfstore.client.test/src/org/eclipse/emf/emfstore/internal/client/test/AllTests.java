/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * koegel
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.test;

import org.eclipse.emf.emfstore.internal.client.test.caching.AllCachingTests;
import org.eclipse.emf.emfstore.internal.client.test.common.AllCommonTests;
import org.eclipse.emf.emfstore.internal.client.test.connectionmanager.SessionManagerTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.ApplicationApiTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.ConflictLinkedElementsTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.DeleteMergeTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.DuplicateKeyTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.FeatureMapSyncTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.SlotMergeUpdateTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.TwoWayReferenceOrderTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.UndoDeleteTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.UpdateCommitSyncByOperationContractTest;
import org.eclipse.emf.emfstore.internal.client.test.contract.UpdateCommitSyncContractTest;
import org.eclipse.emf.emfstore.internal.client.test.persistence.AllPersistenceTests;
import org.eclipse.emf.emfstore.internal.client.test.sync.ChecksumTimeZoneTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.CommitWhileEditingTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.ForeignChangeGuardTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.RecordingFailureTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.MultipleWorkspacesTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.UndoAcrossSyncTest;
import org.eclipse.emf.emfstore.internal.client.test.torture.SlotMergeRandomTest;
import org.eclipse.emf.emfstore.internal.client.test.torture.TortureTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.ServerCallsWithoutWriteLockTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.ProjectWatchTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.ReadOnlyProxyTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.ReplicaTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.ReplicaViewCacheTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.SyncLeaseTest;
import org.eclipse.emf.emfstore.internal.client.test.sync.TwoClientsTest;
import org.eclipse.emf.emfstore.internal.client.test.workspace.AllWorkspaceTests;
import org.eclipse.emf.emfstore.internal.client.test.migration.Emfstore1DataTest;
import org.junit.runner.RunWith;
import org.junit.runners.Suite;

/**
 * Runs all tests.
 *
 * @author koegel
 */
@RunWith(Suite.class)
@Suite.SuiteClasses({
	AllCachingTests.class,
	AllCommonTests.class,
	AllPersistenceTests.class,
	AllWorkspaceTests.class,
	SessionManagerTest.class,
	TwoClientsTest.class,
	Emfstore1DataTest.class,
	CommitWhileEditingTest.class,
	ServerCallsWithoutWriteLockTest.class,
	ForeignChangeGuardTest.class,
	RecordingFailureTest.class,
	ProjectWatchTest.class,
	ReadOnlyProxyTest.class,
	ReplicaTest.class,
	ChecksumTimeZoneTest.class,
	ReplicaViewCacheTest.class,
	SyncLeaseTest.class,
	ApplicationApiTest.class,
	MultipleWorkspacesTest.class,
	UndoAcrossSyncTest.class,
	UpdateCommitSyncContractTest.class,
	UpdateCommitSyncByOperationContractTest.class,
	ConflictLinkedElementsTest.class,
	SlotMergeUpdateTest.class,
	DuplicateKeyTest.class,
	FeatureMapSyncTest.class,
	TwoWayReferenceOrderTest.class,
	UndoDeleteTest.class,
	DeleteMergeTest.class,
	SlotMergeRandomTest.class,
	TortureTest.class
})
public class AllTests {

}
