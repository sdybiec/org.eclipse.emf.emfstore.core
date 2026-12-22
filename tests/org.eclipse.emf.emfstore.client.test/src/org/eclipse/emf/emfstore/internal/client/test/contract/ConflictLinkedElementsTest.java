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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.notify.Notifier;
import org.eclipse.emf.edit.command.ChangeCommand;
import org.eclipse.emf.emfstore.client.ESAtomicCommand;
import org.eclipse.emf.emfstore.client.ESCompositeOperationHandle;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.MergeMode;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.server.ESConflict;
import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.server.model.ESOperation;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Pins {@link ESConflict#getLinkedElements()}: the elements a conflict decides together, which applications such as
 * Bindery present and resolve as one choice.
 */
public class ConflictLinkedElementsTest extends ESTestWithTwoClients {

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Test
	public void aConflictOnOneAttributeLinksOnlyThatElement() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		bob().rename(bob().find(a, alice()), "bob's"); //$NON-NLS-1$
		bob().commit();
		alice().rename(a, "alice's"); //$NON-NLS-1$

		assertEquals(Arrays.asList(ids(a)), linkedElementsOnUpdate());
	}

	@Test
	public void separateChangesInOneCommandAreNotLinked() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		final TestElement b = shared("B"); //$NON-NLS-1$
		bob().rename(bob().find(a, alice()), "bob's"); //$NON-NLS-1$
		bob().commit();
		alice().edit(new Callable<Void>() {
			public Void call() {
				a.setName("alice's"); //$NON-NLS-1$
				b.setName("alice's too"); //$NON-NLS-1$
				return null;
			}
		});

		// a command is not recorded as a composite: its changes are separate operations
		assertEquals(Arrays.asList(ids(a)), linkedElementsOnUpdate());
	}

	@Test
	public void aCompositeOperationLinksEveryElementItChanges() throws Exception {
		final TestElement a = shared("A"); //$NON-NLS-1$
		final TestElement b = shared("B"); //$NON-NLS-1$
		bob().rename(bob().find(a, alice()), "bob's"); //$NON-NLS-1$
		bob().commit();
		final ESCompositeOperationHandle handle = alice().edit(new Callable<ESCompositeOperationHandle>() {
			public ESCompositeOperationHandle call() {
				return alice().getProject().beginCompositeOperation();
			}
		});
		alice().rename(a, "alice's"); //$NON-NLS-1$
		alice().rename(b, "alice's too"); //$NON-NLS-1$
		alice().edit(new Callable<Void>() {
			public Void call() throws Exception {
				handle.end("rename both", "", alice().getProject().getModelElementId(a)); //$NON-NLS-1$ //$NON-NLS-2$
				return null;
			}
		});

		assertEquals(Arrays.asList(ids(a, b)), linkedElementsOnUpdate());
	}

	@Test
	public void anAtomicCommandLinksEveryElementItChanges() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		final TestElement b = shared("B"); //$NON-NLS-1$
		bob().rename(bob().find(a, alice()), "bob's"); //$NON-NLS-1$
		bob().commit();
		renameBothAtomically(a, b);

		assertEquals(Arrays.asList(ids(a, b)), linkedElementsOnUpdate(true));
		assertEquals("alice's", a.getName()); //$NON-NLS-1$
		assertEquals("alice's too", b.getName()); //$NON-NLS-1$
	}

	@Test
	public void theirsWinsForAnAtomicCommandDropsAllOfItsChanges() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		final TestElement b = shared("B"); //$NON-NLS-1$
		bob().rename(bob().find(a, alice()), "bob's"); //$NON-NLS-1$
		bob().commit();
		renameBothAtomically(a, b);

		linkedElementsOnUpdate(false);

		assertEquals("bob's", a.getName()); //$NON-NLS-1$
		// B conflicted with nothing, but it was changed by the same atomic command
		assertEquals("B", b.getName()); //$NON-NLS-1$
	}

	@Test
	public void aDeletionLinksEveryElementItDeletes() throws ESException {
		final TestElement parent = alice().edit(new Callable<TestElement>() {
			public TestElement call() {
				final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
				element.setName("parent"); //$NON-NLS-1$
				final TestElement child = TestmodelFactory.eINSTANCE.createTestElement();
				child.setName("child"); //$NON-NLS-1$
				element.getContainedElements().add(child);
				alice().getProject().getModelElements().add(element);
				return element;
			}
		});
		final TestElement child = parent.getContainedElements().get(0);
		alice().commit();
		bob().update();
		bob().delete(bob().find(parent, alice()));
		bob().commit();
		alice().rename(parent, "renamed"); //$NON-NLS-1$

		// merging by property keeps only the changed element and its containers, so the child is no part of the choice
		assertEquals(Arrays.asList(Configuration.getClientBehavior().getMergeMode() == MergeMode.SLOTS ? ids(parent)
			: ids(parent, child)), linkedElementsOnUpdate());
	}

	private TestElement shared(String name) throws ESException {
		final TestElement element = alice().addElement(name);
		alice().commit();
		bob().update();
		return element;
	}

	private Set<String> ids(TestElement... elements) {
		final Set<String> result = new LinkedHashSet<String>();
		for (final TestElement element : elements) {
			result.add(alice().idOf(element).getId());
		}
		return result;
	}

	private void renameBothAtomically(final TestElement a, final TestElement b) {
		ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack()
			.execute(new AtomicChange(alice().getInternalProject()) {
				@Override
				protected void doExecute() {
					a.setName("alice's"); //$NON-NLS-1$
					b.setName("alice's too"); //$NON-NLS-1$
				}
			});
	}

	/** A change command whose changes win or lose together. */
	private abstract static class AtomicChange extends ChangeCommand implements ESAtomicCommand {
		AtomicChange(Notifier notifier) {
			super(notifier);
		}
	}

	private List<Set<String>> linkedElementsOnUpdate() throws ESException {
		return linkedElementsOnUpdate(true);
	}

	/** Updates alice, keeping her changes or theirs, and returns the linked elements of each conflict. */
	private List<Set<String>> linkedElementsOnUpdate(final boolean keepMine) throws ESException {
		final List<Set<String>> linked = new ArrayList<Set<String>>();
		alice().getProject().update(ESVersionSpec.FACTORY.createHEAD(), new ESUpdateCallback() {
			public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changes,
				ESModelElementIdToEObjectMapping idToEObjectMapping) {
				return true;
			}

			public void noChangesOnServer() {
			}

			public boolean conflictOccurred(ESConflictSet conflicts, IProgressMonitor monitor) {
				for (final ESConflict conflict : conflicts.getConflicts()) {
					final Set<String> ids = new LinkedHashSet<String>();
					for (final ESModelElementId id : conflict.getLinkedElements()) {
						ids.add(id.getId());
					}
					linked.add(ids);
					if (keepMine) {
						conflict.resolveConflict(conflict.getLocalOperations(), conflict.getRemoteOperations());
					} else {
						conflict.resolveConflict(Collections.<ESOperation> emptySet(),
							Collections.<ESOperation> emptySet());
					}
				}
				return true;
			}
		}, new NullProgressMonitor());
		return linked;
	}
}
