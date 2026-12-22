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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESSyncOptions;
import org.eclipse.emf.emfstore.client.ESSyncResult;
import org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException;
import org.eclipse.emf.emfstore.client.observer.ESCommitObserver;
import org.eclipse.emf.emfstore.client.observer.ESMergeObserver;
import org.eclipse.emf.emfstore.client.observer.ESSyncObserver;
import org.eclipse.emf.emfstore.client.observer.ESUpdateObserver;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.MergeMode;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.exceptions.ChangeConflictException;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AttributeOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.ESConflict;
import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Characterization tests: they pin what update, commit and sync do today, as seen through the public API: return
 * values, callbacks, the order of observer calls, conflicts and the operations recorded for an edit. A redesign may
 * change any of this only by a deliberate decision, made by changing the expected values here.
 */
public class UpdateCommitSyncContractTest extends ESTestWithTwoClients {

	private static final String LOG = "log"; //$NON-NLS-1$

	private final Recorder recorder = new Recorder();

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Override
	@Before
	public void before() {
		super.before();
		ESWorkspaceProviderImpl.getObserverBus().register(recorder);
	}

	@Override
	@After
	public void after() {
		ESWorkspaceProviderImpl.getObserverBus().unregister(recorder);
		super.after();
	}

	/* ===== commit ===== */

	@Test
	public void commitReturnsTheNextVersionAndClearsTheLocalChanges() throws ESException {
		final int base = version(alice());
		alice().addElement("A"); //$NON-NLS-1$
		recorder.start();

		final ESPrimaryVersionSpec result = commit(alice());

		assertEquals(base + 1, result.getIdentifier());
		assertEquals(base + 1, version(alice()));
		assertFalse(alice().hasLocalChanges());
		// observers see the changes before the caller's callback does
		assertEquals(Arrays.asList(
			"alice commitObserver inspectChanges 1", //$NON-NLS-1$
			"alice commit callback inspectChanges 1", //$NON-NLS-1$
			"alice commitObserver commitCompleted " + (base + 1)), //$NON-NLS-1$
			recorder.events);
	}

	@Test
	public void commitWithoutLocalChangesCallsNoLocalChangesAndReturnsTheBaseVersion() throws ESException {
		final int base = version(alice());
		recorder.start();

		final ESPrimaryVersionSpec result = commit(alice());

		assertEquals(base, result.getIdentifier());
		assertEquals(Arrays.asList("alice commit callback noLocalChanges"), recorder.events); //$NON-NLS-1$
	}

	@Test
	public void commitWhenBehindAsksTheCallbackAndThrowsUpdateRequired() throws ESException {
		bob().addElement("B"); //$NON-NLS-1$
		bob().commit();
		alice().addElement("A"); //$NON-NLS-1$
		final int base = version(alice());
		recorder.start();

		try {
			commit(alice());
			fail("commit behind the server must fail"); //$NON-NLS-1$
		} catch (final ESUpdateRequiredException expected) {
			// the contract
		}

		assertEquals(base, version(alice()));
		assertTrue(alice().hasLocalChanges());
		assertEquals(Arrays.asList("alice commit callback baseVersionOutOfDate"), recorder.events); //$NON-NLS-1$
	}

	@Test
	public void aCommitCallbackThatRefusesStopsTheCommit() throws ESException {
		final int base = version(alice());
		alice().addElement("A"); //$NON-NLS-1$
		recorder.start();

		final ESPrimaryVersionSpec result = alice().getProject().commit(LOG, new CommitCallback(false),
			new NullProgressMonitor());

		assertEquals(base, result.getIdentifier());
		assertTrue(alice().hasLocalChanges());
		assertEquals(Arrays.asList(
			"alice commitObserver inspectChanges 1", //$NON-NLS-1$
			"alice commit callback inspectChanges 1"), //$NON-NLS-1$
			recorder.events);
	}

	/* ===== update ===== */

	/**
	 * {@code ESUpdateCallback.noChangesOnServer} is never called by an update, here or in 1.9.0: an update that finds
	 * nothing new returns before it reaches the callback. Only sync calls it.
	 */
	@Test
	public void updateWithoutChangesOnServerCallsNothing() throws ESException {
		final int base = version(alice());
		recorder.start();

		final ESPrimaryVersionSpec result = update(alice(), Resolution.FAIL);

		assertEquals(base, result.getIdentifier());
		assertEquals(Collections.emptyList(), recorder.events);
	}

	@Test
	public void updateAppliesIncomingChangesAndKeepsLocalOnes() throws ESException {
		bob().addElement("B"); //$NON-NLS-1$
		final int head = bob().commit().getIdentifier();
		alice().addElement("A"); //$NON-NLS-1$
		recorder.start();

		final ESPrimaryVersionSpec result = update(alice(), Resolution.FAIL);

		assertEquals(head, result.getIdentifier());
		assertEquals(head, version(alice()));
		assertEquals(1, localOperations(alice()));
		assertEquals(2, alice().getInternalProject().getModelElements().size());
		assertEquals(Arrays.asList(
			"alice update callback inspectChanges 1 package(s), 1 operation(s)", //$NON-NLS-1$
			"alice updateObserver inspectChanges 1", //$NON-NLS-1$
			"alice mergeObserver preRevertMyChanges 1", //$NON-NLS-1$
			"alice mergeObserver postRevertMyChanges", //$NON-NLS-1$
			"alice mergeObserver postApplyTheirChanges 1", //$NON-NLS-1$
			"alice mergeObserver postApplyMergedChanges 1", //$NON-NLS-1$
			"alice updateObserver updateCompleted"), //$NON-NLS-1$
			recorder.events);
	}

	@Test
	public void aConflictIsOfferedOnceAndMineWinsKeepsTheLocalValue() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		bob().rename(bob().find(a, alice()), "bob's"); //$NON-NLS-1$
		final int head = bob().commit().getIdentifier();
		alice().rename(a, "alice's"); //$NON-NLS-1$
		recorder.start();

		final ESPrimaryVersionSpec result = update(alice(), Resolution.MINE);

		assertEquals(head, result.getIdentifier());
		assertEquals("alice's", a.getName()); //$NON-NLS-1$
		// the rejected incoming change is undone by a local operation of its own, ahead of the kept local change
		assertEquals(Configuration.getClientBehavior().getMergeMode() == MergeMode.SLOTS
			// merging by property records only the difference to the incoming version
			? Arrays.asList("name: bob's -> alice's") //$NON-NLS-1$
			: Arrays.asList("name: bob's -> A", "name: A -> alice's"), attributeChanges(alice())); //$NON-NLS-1$ //$NON-NLS-2$
		assertTrue(recorder.events.toString(),
			recorder.events.contains("alice update callback conflictOccurred 1 conflict(s)")); //$NON-NLS-1$
	}

	@Test
	public void theirsWinsTakesTheIncomingValueAndDropsTheLocalChange() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		bob().rename(bob().find(a, alice()), "bob's"); //$NON-NLS-1$
		bob().commit();
		alice().rename(a, "alice's"); //$NON-NLS-1$

		update(alice(), Resolution.THEIRS);

		assertEquals("bob's", a.getName()); //$NON-NLS-1$
		assertEquals(0, localOperations(alice()));
	}

	@Test
	public void aCallbackThatDoesNotResolveTheConflictLeavesTheProjectUnchanged() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		bob().rename(bob().find(a, alice()), "bob's"); //$NON-NLS-1$
		bob().commit();
		alice().rename(a, "alice's"); //$NON-NLS-1$
		final int base = version(alice());
		recorder.start();

		try {
			update(alice(), Resolution.FAIL);
			fail("an unresolved conflict must fail the update"); //$NON-NLS-1$
		} catch (final ChangeConflictException expected) {
			// the contract
		}

		assertEquals(base, version(alice()));
		assertEquals("alice's", a.getName()); //$NON-NLS-1$
		assertEquals(1, localOperations(alice()));
		assertEquals(Arrays.asList(
			"alice update callback inspectChanges 1 package(s), 1 operation(s)", //$NON-NLS-1$
			"alice updateObserver inspectChanges 1", //$NON-NLS-1$
			"alice update callback conflictOccurred 1 conflict(s)"), //$NON-NLS-1$
			recorder.events);
	}

	@Test
	public void anUpdateCallbackThatRefusesTheChangesStopsTheUpdate() throws ESException {
		bob().addElement("B"); //$NON-NLS-1$
		bob().commit();
		final int base = version(alice());

		alice().getProject().update(ESVersionSpec.FACTORY.createHEAD(), new UpdateCallback(Resolution.REFUSE),
			new NullProgressMonitor());

		assertEquals(base, version(alice()));
		assertEquals(0, alice().getInternalProject().getModelElements().size());
	}

	/**
	 * Decided for the redesign: an element another user deleted stays deleted, unless this client changed that
	 * element itself. Here both users deleted the child: bob with its parent, alice on her own. Alice changed the
	 * parent, so "mine wins" may keep it, but must not bring back the child. This simple case holds today;
	 * {@code TortureTest.anElementBothClientsDeletedStaysDeleted} is a longer one that does not.
	 */
	@Test
	public void anElementBothUsersDeletedStaysDeletedWhenItsParentIsKept() throws ESException {
		final TestElement parent = alice().addElement("P"); //$NON-NLS-1$
		final TestElement child = TestmodelFactory.eINSTANCE.createTestElement();
		alice().edit(new Callable<Void>() {
			public Void call() {
				child.setName("C"); //$NON-NLS-1$
				parent.getContainedElements().add(child);
				return null;
			}
		});
		alice().commit();
		bob().update();
		final ModelElementId parentId = alice().idOf(parent);
		final ModelElementId childId = alice().idOf(child);
		alice().edit(new Callable<Void>() {
			public Void call() {
				EcoreUtil.delete(child, true);
				return null;
			}
		});
		bob().delete(bob().find(parent, alice()));
		bob().commit();
		alice().edit(new Callable<Void>() {
			public Void call() {
				parent.setNonContained_NTo1(parent);
				return null;
			}
		});

		update(alice(), Resolution.MINE);

		assertTrue("alice changed P, so mine wins keeps it", alice().getInternalProject().contains(parentId)); //$NON-NLS-1$
		assertFalse("the child both users deleted came back", //$NON-NLS-1$
			alice().getInternalProject().contains(childId));
	}

	/* ===== sync ===== */

	@Test
	public void syncUpdatesThenCommitsAndReportsBothSides() throws ESException {
		bob().addElement("B"); //$NON-NLS-1$
		final int head = bob().commit().getIdentifier();
		alice().addElement("A"); //$NON-NLS-1$
		alice().addElement("A2"); //$NON-NLS-1$
		recorder.start();

		final ESSyncResult result = alice().getProject().sync(
			new ESSyncOptions().setLogMessage(LOG).setUpdateCallback(new UpdateCallback(Resolution.MINE)),
			new NullProgressMonitor());

		assertTrue(result.isCommitted());
		assertEquals(head + 1, result.getBaseVersion().getIdentifier());
		assertEquals(1, result.getIncomingOperations());
		assertEquals(2, result.getOutgoingOperations());
		assertEquals(1, result.getAttempts());
		assertFalse(alice().hasLocalChanges());
		assertEquals(Arrays.asList(
			"alice update callback inspectChanges 1 package(s), 1 operation(s)", //$NON-NLS-1$
			"alice updateObserver inspectChanges 1", //$NON-NLS-1$
			"alice mergeObserver preRevertMyChanges 2", //$NON-NLS-1$
			"alice mergeObserver postRevertMyChanges", //$NON-NLS-1$
			"alice mergeObserver postApplyTheirChanges 1", //$NON-NLS-1$
			"alice mergeObserver postApplyMergedChanges 2", //$NON-NLS-1$
			"alice updateObserver updateCompleted", //$NON-NLS-1$
			"alice syncObserver beforeSyncCommit", //$NON-NLS-1$
			"alice commitObserver inspectChanges 2", //$NON-NLS-1$
			"alice commitObserver commitCompleted " + (head + 1)), //$NON-NLS-1$
			recorder.events);
	}

	@Test
	public void syncWithNothingToDoCommitsNothing() throws ESException {
		final int base = version(alice());

		final ESSyncResult result = alice().sync(TestClient.ConflictPolicy.MINE_WINS);

		assertFalse(result.isCommitted());
		assertEquals(base, result.getBaseVersion().getIdentifier());
		assertEquals(0, result.getIncomingOperations());
		assertEquals(0, result.getOutgoingOperations());
	}

	/* ===== recorded operations ===== */

	@Test
	public void editsAreRecordedAsTheseOperations() {
		final TestElement a = alice().addElement("A"); //$NON-NLS-1$
		final TestElement b = alice().addElement("B"); //$NON-NLS-1$
		final TestElement c = alice().addElement("C"); //$NON-NLS-1$
		alice().rename(a, "A2"); //$NON-NLS-1$
		alice().edit(new Callable<Void>() {
			public Void call() {
				a.getReferences().add(b);
				a.setReference(b);
				a.getContainedElements().add(b);
				a.getStrings().add("s"); //$NON-NLS-1$
				return null;
			}
		});
		alice().delete(c);

		assertEquals(Arrays.asList(
			"CreateDeleteOperation", //$NON-NLS-1$
			"CreateDeleteOperation", //$NON-NLS-1$
			"CreateDeleteOperation", //$NON-NLS-1$
			"AttributeOperation", //$NON-NLS-1$
			"MultiReferenceOperation", //$NON-NLS-1$
			"SingleReferenceOperation", //$NON-NLS-1$
			"CompositeOperation", //$NON-NLS-1$
			"MultiAttributeOperation", //$NON-NLS-1$
			"CreateDeleteOperation"), //$NON-NLS-1$
			operationKinds(alice()));
	}

	@Test
	public void operationsOfOneCommandAreRecordedInOrderOfTheChanges() {
		final TestElement a = alice().addElement("A"); //$NON-NLS-1$
		alice().edit(new Callable<Void>() {
			public Void call() {
				a.setName("1"); //$NON-NLS-1$
				a.setDescription("2"); //$NON-NLS-1$
				a.setName("3"); //$NON-NLS-1$
				return null;
			}
		});

		assertEquals(Arrays.asList("CreateDeleteOperation", "AttributeOperation", "AttributeOperation", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			"AttributeOperation"), operationKinds(alice())); //$NON-NLS-1$
	}

	@Test
	public void anUnsharedProjectCannotCommit() throws Exception {
		final ESLocalProject local = ESWorkspaceProviderImpl.getInstance().getWorkspace()
			.createLocalProject("unshared"); //$NON-NLS-1$
		try {
			local.commit(new NullProgressMonitor());
			fail("an unshared project must not commit"); //$NON-NLS-1$
		} catch (final ESProjectNotSharedException expected) {
			// the contract
		} finally {
			local.delete(new NullProgressMonitor());
		}
	}

	/* ===== helpers ===== */

	private TestElement shared(String name) throws ESException {
		final TestElement element = alice().addElement(name);
		alice().commit();
		bob().update();
		return element;
	}

	private static int version(TestClient client) {
		return client.getProject().getBaseVersion().getIdentifier();
	}

	private static int localOperations(TestClient client) {
		return client.getProjectSpace().getLocalChangePackage().size();
	}

	private ESPrimaryVersionSpec commit(TestClient client) throws ESException {
		return client.getProject().commit(LOG, new CommitCallback(true), new NullProgressMonitor());
	}

	private ESPrimaryVersionSpec update(TestClient client, Resolution resolution) throws ESException {
		return client.getProject().update(ESVersionSpec.FACTORY.createHEAD(), new UpdateCallback(resolution),
			new NullProgressMonitor());
	}

	private static List<String> operationKinds(TestClient client) {
		final List<String> kinds = new ArrayList<String>();
		final ESCloseableIterable<AbstractOperation> operations = client.getProjectSpace().getLocalChangePackage()
			.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				kinds.add(operation.eClass().getName());
			}
		} finally {
			operations.close();
		}
		return kinds;
	}

	private static List<String> attributeChanges(TestClient client) {
		final List<String> changes = new ArrayList<String>();
		final ESCloseableIterable<AbstractOperation> operations = client.getProjectSpace().getLocalChangePackage()
			.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				final AttributeOperation attribute = (AttributeOperation) operation;
				changes.add(attribute.getFeatureName() + ": " + attribute.getOldValue() + " -> " //$NON-NLS-1$ //$NON-NLS-2$
					+ attribute.getNewValue());
			}
		} finally {
			operations.close();
		}
		return changes;
	}

	private String who(ESLocalProject project) {
		if (project == alice().getProject()) {
			return "alice"; //$NON-NLS-1$
		}
		return project == bob().getProject() ? "bob" : "another"; //$NON-NLS-1$ //$NON-NLS-2$
	}

	private static int count(List<ESChangePackage> packages) {
		int operations = 0;
		for (final ESChangePackage changePackage : packages) {
			operations += changePackage.size();
		}
		return operations;
	}

	/** How an update callback answers. */
	private enum Resolution {
		/** Leaves conflicts unresolved, so the update fails. */
		FAIL,
		/** Keeps local changes. */
		MINE,
		/** Takes incoming changes. */
		THEIRS,
		/** Refuses the incoming changes before any conflict. */
		REFUSE
	}

	private final class CommitCallback implements ESCommitCallback {
		private final boolean accept;

		CommitCallback(boolean accept) {
			this.accept = accept;
		}

		public boolean baseVersionOutOfDate(ESLocalProject project, IProgressMonitor monitor) {
			recorder.add(who(project) + " commit callback baseVersionOutOfDate"); //$NON-NLS-1$
			return false;
		}

		public boolean inspectChanges(ESLocalProject project, ESChangePackage changePackage,
			ESModelElementIdToEObjectMapping idToEObjectMapping) {
			recorder.add(who(project) + " commit callback inspectChanges " + changePackage.size()); //$NON-NLS-1$
			return accept;
		}

		public void noLocalChanges(ESLocalProject project) {
			recorder.add(who(project) + " commit callback noLocalChanges"); //$NON-NLS-1$
		}
	}

	private final class UpdateCallback implements ESUpdateCallback {
		private final Resolution resolution;

		UpdateCallback(Resolution resolution) {
			this.resolution = resolution;
		}

		public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changes,
			ESModelElementIdToEObjectMapping idToEObjectMapping) {
			recorder.add(who(project) + " update callback inspectChanges " + changes.size() + " package(s), " //$NON-NLS-1$ //$NON-NLS-2$
				+ count(changes) + " operation(s)"); //$NON-NLS-1$
			return resolution != Resolution.REFUSE;
		}

		public void noChangesOnServer() {
			recorder.add("alice update callback noChangesOnServer"); //$NON-NLS-1$
		}

		public boolean conflictOccurred(ESConflictSet conflicts, IProgressMonitor monitor) {
			recorder.add("alice update callback conflictOccurred " + conflicts.getConflicts().size() //$NON-NLS-1$
				+ " conflict(s)"); //$NON-NLS-1$
			if (resolution == Resolution.FAIL) {
				return false;
			}
			for (final ESConflict conflict : conflicts.getConflicts()) {
				if (resolution == Resolution.MINE) {
					conflict.resolveConflict(conflict.getLocalOperations(), conflict.getRemoteOperations());
				} else {
					conflict.resolveConflict(Collections.emptySet(), Collections.emptySet());
				}
			}
			return true;
		}
	}

	/** Records observer calls, after {@link #start()}. */
	private final class Recorder implements ESCommitObserver, ESUpdateObserver, ESMergeObserver, ESSyncObserver {
		private final List<String> events = new ArrayList<String>();
		private boolean recording;

		void start() {
			events.clear();
			recording = true;
		}

		void add(String event) {
			if (recording) {
				events.add(event);
			}
		}

		public boolean inspectChanges(ESLocalProject project, ESChangePackage changePackage,
			IProgressMonitor monitor) {
			add(who(project) + " commitObserver inspectChanges " + changePackage.size()); //$NON-NLS-1$
			return true;
		}

		public void commitCompleted(ESLocalProject project, ESPrimaryVersionSpec newRevision,
			IProgressMonitor monitor) {
			add(who(project) + " commitObserver commitCompleted " + newRevision.getIdentifier()); //$NON-NLS-1$
		}

		public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changePackages,
			IProgressMonitor monitor) {
			add(who(project) + " updateObserver inspectChanges " + count(changePackages)); //$NON-NLS-1$
			return true;
		}

		public void updateCompleted(ESLocalProject project, IProgressMonitor monitor) {
			add(who(project) + " updateObserver updateCompleted"); //$NON-NLS-1$
		}

		public void preRevertMyChanges(ESLocalProject project, ESChangePackage changePackage) {
			add(who(project) + " mergeObserver preRevertMyChanges " + changePackage.size()); //$NON-NLS-1$
		}

		public void postRevertMyChanges(ESLocalProject project) {
			add(who(project) + " mergeObserver postRevertMyChanges"); //$NON-NLS-1$
		}

		public void postApplyTheirChanges(ESLocalProject project, List<ESChangePackage> theirChangePackages) {
			add(who(project) + " mergeObserver postApplyTheirChanges " + count(theirChangePackages)); //$NON-NLS-1$
		}

		public void postApplyMergedChanges(ESLocalProject project, ESChangePackage changePackage) {
			add(who(project) + " mergeObserver postApplyMergedChanges " + changePackage.size()); //$NON-NLS-1$
		}

		public void beforeSyncCommit(ESLocalProject project, IProgressMonitor monitor) {
			add(who(project) + " syncObserver beforeSyncCommit"); //$NON-NLS-1$
		}
	}
}
