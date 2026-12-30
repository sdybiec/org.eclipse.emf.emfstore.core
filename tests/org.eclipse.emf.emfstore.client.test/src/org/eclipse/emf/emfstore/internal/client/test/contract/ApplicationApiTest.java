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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.emfstore.client.ESAttachments;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESSyncOptions;
import org.eclipse.emf.emfstore.client.ESWorkspace;
import org.eclipse.emf.emfstore.client.ESWorkspaceHandle;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.ESWorkspaceScope;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.exceptions.ESCertificateException;
import org.eclipse.emf.emfstore.client.exceptions.ESConflictException;
import org.eclipse.emf.emfstore.client.observer.ESUpdateObserver;
import org.eclipse.emf.emfstore.client.provider.ESKeyStoreManager;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.common.model.ESObjectContainer;
import org.eclipse.emf.emfstore.internal.client.test.UpdateCallbackAdapter;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SessionTimedOutException;
import org.eclipse.emf.emfstore.internal.server.exceptions.UnknownSessionException;
import org.eclipse.emf.emfstore.server.ESConflict;
import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.exceptions.ESAccessDeniedException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESFileTransferException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.server.model.ESElementChange;
import org.eclipse.emf.emfstore.server.model.ESElementChange.Kind;
import org.eclipse.emf.emfstore.server.model.ESHistoryInfo;
import org.eclipse.emf.emfstore.server.model.ESOperation;
import org.eclipse.emf.emfstore.server.model.query.ESHistoryQuery;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * What an application needs beyond editing and syncing works with the public API alone: showing and resolving conflicts,
 * telling what is not committed yet, attached files, observers and one workspace per user.
 */
public class ApplicationApiTest extends ESTestWithTwoClients {

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Test
	public void uncommittedChangesNameElementsAndFeatures() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		assertSame(a.eResource().getResourceSet(), project().getResourceSet());
		assertEquals(0, project().getUncommittedOperationCount());
		assertTrue(project().getUncommittedChanges().isEmpty());

		alice().rename(a, "A2"); //$NON-NLS-1$
		final TestElement b = alice().addElement("B"); //$NON-NLS-1$

		assertTrue(project().getUncommittedOperationCount() > 1);
		final List<ESElementChange> changes = project().getUncommittedChanges();
		assertEquals(Kind.CHANGED, changes.get(0).getKind());
		assertEquals(id(a), changes.get(0).getElementId());
		assertEquals("name", changes.get(0).getFeatureName()); //$NON-NLS-1$
		assertNull(changes.get(0).getCause());
		final ESElementChange created = find(changes, Kind.CREATED, id(b));
		assertNull(created.getFeatureName());
		assertNull(created.getCause());
	}

	@Test
	public void changesCausedByADeletionNameTheDeletedElement() throws ESException {
		final TestElement parent = alice().addElement("parent"); //$NON-NLS-1$
		final TestElement child = alice().addElement("child"); //$NON-NLS-1$
		final TestElement referrer = alice().addElement("referrer"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				parent.getContainedElements().add(child);
				referrer.setReference(child);
			}
		});
		share();
		final ESModelElementId parentId = id(parent);
		final ESModelElementId childId = id(child);

		alice().delete(parent);

		final List<ESElementChange> changes = project().getUncommittedChanges();
		assertNull(find(changes, Kind.DELETED, parentId).getCause());
		assertEquals(parentId, find(changes, Kind.DELETED, childId).getCause());
		final ESElementChange changed = find(changes, Kind.CHANGED, id(referrer));
		assertEquals("reference", changed.getFeatureName()); //$NON-NLS-1$
		assertEquals(parentId, changed.getCause());
	}

	@Test
	public void committedStateLacksTheLocalChanges() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		final TestElement gone = shared("gone"); //$NON-NLS-1$
		final ESModelElementId goneId = id(gone);
		alice().rename(a, "A2"); //$NON-NLS-1$
		alice().delete(gone);
		final TestElement added = alice().addElement("added"); //$NON-NLS-1$

		final ESObjectContainer<ESModelElementId> committed = project().getCommittedState();

		final TestElement before = (TestElement) committed.getModelElement(id(a));
		assertEquals("A", before.getName()); //$NON-NLS-1$
		assertEquals(id(a), committed.getModelElementId(before));
		assertTrue(committed.contains(goneId));
		assertFalse(committed.contains(id(added)));
		assertEquals("A2", a.getName()); //$NON-NLS-1$
		assertFalse(project().contains(goneId));
	}

	@Test
	public void aConflictShowsBothSides() throws ESException {
		final TestElement a = conflict();

		final List<String> seen = new ArrayList<String>();
		project().update(ESVersionSpec.FACTORY.createHEAD(), new Resolver() {
			@Override
			void resolve(ESConflictSet conflicts, ESConflict conflict) {
				for (final ESOperation operation : conflict.getRemoteOperations()) {
					for (final ESElementChange change : operation.getElementChanges()) {
						assertEquals(id(a), change.getElementId());
						seen.add(change.getFeatureName());
					}
				}
				final TestElement theirs = (TestElement) conflicts.getRemoteState().getModelElement(id(a));
				seen.add(a.getName() + " or " + theirs.getName()); //$NON-NLS-1$
				assertSame(conflicts.getRemoteState(), conflicts.getRemoteState());
				conflict.keepLocal();
			}
		}, new NullProgressMonitor());

		assertEquals(Arrays.asList("name", "alice's or bob's"), seen); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("alice's", a.getName()); //$NON-NLS-1$
	}

	@Test
	public void aConflictGivesSingleRemoteValues() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		final TestElement b = shared("B"); //$NON-NLS-1$
		// enough elements for a partial copy
		for (int i = 0; i < 60; i++) {
			alice().addElement("other" + i); //$NON-NLS-1$
		}
		alice().commit();
		bob().update();
		final TestElement bobsA = bob().find(a, alice());
		final TestElement bobsB = bob().find(b, alice());
		bob().rename(bobsA, "bob's"); //$NON-NLS-1$
		bob().edit(new Callable<Void>() {
			public Void call() {
				bobsA.setReference(bobsB);
				bobsA.getReferences().add(bobsB);
				bobsA.getStrings().add("text"); //$NON-NLS-1$
				return null;
			}
		});
		bob().commit();
		alice().rename(a, "alice's"); //$NON-NLS-1$
		final ESModelElementId other = id(alice().addElement("new")); //$NON-NLS-1$

		final ESConflictSet conflicts = conflictsOnUpdate();

		final ESModelElementId id = id(a);
		final TestmodelPackage features = TestmodelPackage.eINSTANCE;
		assertEquals("bob's", conflicts.getRemoteValue(id, features.getTestElement_Name())); //$NON-NLS-1$
		assertEquals(id(b), conflicts.getRemoteValue(id, features.getTestElement_Reference()));
		assertEquals(Arrays.asList(id(b)), conflicts.getRemoteValue(id, features.getTestElement_References()));
		assertEquals(Arrays.asList("text"), conflicts.getRemoteValue(id, features.getTestElement_Strings())); //$NON-NLS-1$
		// not part of any change, so it takes a complete copy
		assertNull(conflicts.getRemoteValue(other, features.getTestElement_Name()));
		assertEquals("B", conflicts.getRemoteValue(id(b), features.getTestElement_Name())); //$NON-NLS-1$
		try {
			conflicts.getRemoteValue(id, features.getTestElement_FeatureMapEntries());
			fail("A feature map has no single value"); //$NON-NLS-1$
		} catch (final IllegalArgumentException ex) {
			assertNotNull(ex.getMessage());
		}
	}

	private ESConflictSet conflictsOnUpdate() throws ESException {
		try {
			project().update(new NullProgressMonitor());
		} catch (final ESConflictException ex) {
			return ex.getConflicts();
		}
		throw new AssertionError("The conflict was not reported"); //$NON-NLS-1$
	}

	@Test
	public void keepRemoteDropsTheLocalChange() throws ESException {
		final TestElement a = conflict();

		project().sync(new ESSyncOptions().setUpdateCallback(new Resolver() {
			@Override
			void resolve(ESConflictSet conflicts, ESConflict conflict) {
				conflict.keepRemote();
			}
		}), new NullProgressMonitor());

		assertEquals("bob's", a.getName()); //$NON-NLS-1$
		assertConverged();
	}

	@Test
	public void anUnresolvedConflictIsAPublicException() throws ESException {
		final TestElement a = conflict();
		try {
			project().update(new NullProgressMonitor());
			fail("The conflict was not reported"); //$NON-NLS-1$
		} catch (final ESConflictException ex) {
			assertEquals(1, ex.getConflicts().getConflicts().size());
			final TestElement theirs = (TestElement) ex.getConflicts().getRemoteState().getModelElement(id(a));
			assertEquals("bob's", theirs.getName()); //$NON-NLS-1$
		}
		assertEquals("alice's", a.getName()); //$NON-NLS-1$
	}

	@Test
	public void historyTellsWhenTheServerReceivedAVersion() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		alice().rename(a, "A2"); //$NON-NLS-1$
		final ESPrimaryVersionSpec version = alice().commit();

		final List<ESHistoryInfo> infos = project().getHistoryInfos(
			ESHistoryQuery.FACTORY.rangeQuery(version, 0, version.getIdentifier(), false, false, false, true),
			new NullProgressMonitor());

		boolean found = false;
		for (final ESHistoryInfo info : infos) {
			assertNotNull(info.getLogMessage().getDate());
			if (info.getPrimarySpec().getIdentifier() == 0) {
				assertNull(info.getPreviousSpec());
			}
			if (info.getPrimarySpec().equals(version)) {
				found = true;
				assertEquals(id(a),
					info.getChangePackage().operations().iterable().iterator().next().getElementChanges().get(0)
						.getElementId());
			}
		}
		assertTrue(found);
	}

	@Test
	public void attachedFilesReachTheOtherClient() throws ESException, IOException {
		shared("A"); //$NON-NLS-1$
		final ESAttachments mine = project().getAttachments();
		final File file = File.createTempFile("attached", null); //$NON-NLS-1$
		Files.write(file.toPath(), "content".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
		mine.add("id-1", file); //$NON-NLS-1$
		assertTrue(file.delete());
		assertTrue(mine.isLocal("id-1")); //$NON-NLS-1$
		assertEquals(Collections.singletonList("id-1"), mine.getPendingUploads()); //$NON-NLS-1$

		mine.upload(new NullProgressMonitor());

		assertTrue(mine.getPendingUploads().isEmpty());
		final ESAttachments his = bob().getProject().getAttachments();
		assertFalse(his.isLocal("id-1")); //$NON-NLS-1$
		final File received = his.getFile("id-1", null); //$NON-NLS-1$
		assertEquals("content", new String(Files.readAllBytes(received.toPath()), StandardCharsets.UTF_8)); //$NON-NLS-1$
		assertTrue(his.isLocal("id-1")); //$NON-NLS-1$
	}

	@Test
	public void aFileTheServerLacksIsReportedAndDoesNotCancelTheCaller() throws ESException {
		shared("A"); //$NON-NLS-1$
		final IProgressMonitor monitor = new NullProgressMonitor();
		try {
			project().getAttachments().getFile("unknown", monitor); //$NON-NLS-1$
			fail("A file came from nowhere"); //$NON-NLS-1$
		} catch (final ESFileTransferException expected) {
			assertFalse(monitor.isCanceled());
		}
	}

	@Test
	public void aCanceledUploadStaysPending() throws ESException, IOException {
		shared("A"); //$NON-NLS-1$
		final File file = File.createTempFile("attached", null); //$NON-NLS-1$
		project().getAttachments().add("id-1", file); //$NON-NLS-1$
		assertTrue(file.delete());
		final IProgressMonitor monitor = new NullProgressMonitor();
		monitor.setCanceled(true);
		try {
			project().getAttachments().upload(monitor);
			fail("The upload was not canceled"); //$NON-NLS-1$
		} catch (final OperationCanceledException expected) {
			assertEquals(Collections.singletonList("id-1"), project().getAttachments().getPendingUploads()); //$NON-NLS-1$
		}
	}

	@Test
	public void observersAreCalledUntilTheyAreRemoved() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		final AtomicInteger updates = new AtomicInteger();
		final ESUpdateObserver observer = new ESUpdateObserver() {
			public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changes,
				IProgressMonitor monitor) {
				return true;
			}

			public void updateCompleted(ESLocalProject project, IProgressMonitor monitor) {
				updates.incrementAndGet();
			}
		};
		ESWorkspaceProvider.INSTANCE.addObserver(observer);
		try {
			alice().rename(a, "A2"); //$NON-NLS-1$
			alice().commit();
			bob().update();
			assertEquals(1, updates.get());
		} finally {
			ESWorkspaceProvider.INSTANCE.removeObserver(observer);
		}
		alice().rename(a, "A3"); //$NON-NLS-1$
		alice().commit();
		bob().update();
		assertEquals(1, updates.get());
	}

	@Test
	public void aProjectUsesTheSessionItIsGiven() throws ESException {
		shared("A"); //$NON-NLS-1$

		project().setUsersession(null);
		assertNull(project().getUsersession());

		project().setUsersession(alice().getSession());
		assertEquals(alice().getSession(), project().getUsersession());
		assertTrue(project().isUpdated());
	}

	@Test
	public void anEndedSessionIsToldFromMissingRights() {
		final ESAccessDeniedException denied = new AccessControlException();
		assertFalse(denied.isSessionExpired());
		final ESAccessDeniedException timedOut = new SessionTimedOutException("timed out"); //$NON-NLS-1$
		assertTrue(timedOut.isSessionExpired());
		final ESAccessDeniedException unknown = new UnknownSessionException("unknown"); //$NON-NLS-1$
		assertTrue(unknown.isSessionExpired());
	}

	@Test
	public void certificatesCanBeLookedUp() throws ESCertificateException {
		assertFalse(ESKeyStoreManager.get().certificateExists("no such certificate")); //$NON-NLS-1$
	}

	@Test
	public void namedWorkspacesAreSharedAndDisposedWhenUnused() {
		final ESWorkspaceHandle first = ESWorkspaceProvider.open("api-user"); //$NON-NLS-1$
		final ESWorkspaceHandle second = ESWorkspaceProvider.open("api-user"); //$NON-NLS-1$
		final ESWorkspace before = ESWorkspaceProvider.INSTANCE.getWorkspace();
		final ESWorkspace named;
		try (ESWorkspaceScope scope = first.bind()) {
			named = ESWorkspaceProvider.INSTANCE.getWorkspace();
			assertTrue(named.getLocalProjects().isEmpty());
		}
		assertFalse(before.equals(named));
		assertEquals(before, ESWorkspaceProvider.INSTANCE.getWorkspace());
		try (ESWorkspaceScope scope = second.bind()) {
			assertEquals(named, ESWorkspaceProvider.INSTANCE.getWorkspace());
		}

		first.close();
		first.close();
		assertEquals(0, ESWorkspaceProvider.disposeUnused(0));
		second.close();
		assertEquals(1, ESWorkspaceProvider.disposeUnused(0));
		try {
			first.bind();
			fail("A closed handle was bound"); //$NON-NLS-1$
		} catch (final IllegalStateException expected) {
			// expected
		}
	}

	/** Bob has committed another name for an element that alice renamed, too. */
	private TestElement conflict() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		bob().rename(bob().find(a, alice()), "bob's"); //$NON-NLS-1$
		bob().commit();
		alice().rename(a, "alice's"); //$NON-NLS-1$
		return a;
	}

	private ESLocalProject project() {
		return alice().getProject();
	}

	private ESModelElementId id(TestElement element) {
		return project().getModelElementId(element);
	}

	private TestElement shared(String name) throws ESException {
		final TestElement element = alice().addElement(name);
		share();
		return element;
	}

	private void share() throws ESException {
		alice().commit();
		bob().update();
	}

	private static void change(TestClient client, final Runnable change) {
		client.edit(new Callable<Void>() {
			public Void call() {
				change.run();
				return null;
			}
		});
	}

	private static ESElementChange find(List<ESElementChange> changes, Kind kind, ESModelElementId id) {
		for (final ESElementChange change : changes) {
			if (change.getKind() == kind && change.getElementId().equals(id)) {
				return change;
			}
		}
		throw new AssertionError("No element " + id.getId() + " is " + kind + " in " + changes); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	/** Resolves each conflict. */
	private abstract static class Resolver extends UpdateCallbackAdapter implements ESUpdateCallback {

		abstract void resolve(ESConflictSet conflicts, ESConflict conflict);

		@Override
		public boolean conflictOccurred(ESConflictSet conflicts, IProgressMonitor monitor) {
			for (final ESConflict conflict : conflicts.getConflicts()) {
				resolve(conflicts, conflict);
			}
			return true;
		}
	}
}
