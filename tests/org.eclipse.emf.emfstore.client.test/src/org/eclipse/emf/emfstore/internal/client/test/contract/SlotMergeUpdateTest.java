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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.emf.common.notify.Notifier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.edit.command.ChangeCommand;
import org.eclipse.emf.emfstore.client.ESAtomicCommand;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.MergeMode;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge.OrderMode;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Updates that merge by property ({@link MergeMode#SLOTS}): what the merge rules mean for two clients and a server.
 */
public class SlotMergeUpdateTest extends ESTestWithTwoClients {

	private static final String VERIFY = "emfstore.merge.verify"; //$NON-NLS-1$

	private String previousVerify;

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Before
	public void mergeSlots() {
		Configuration.getClientBehavior().setMergeMode(MergeMode.SLOTS);
		previousVerify = System.setProperty(VERIFY, "fail"); //$NON-NLS-1$
	}

	@After
	public void mergeAsConfigured() {
		Configuration.getClientBehavior().setMergeMode(null);
		Configuration.getClientBehavior().setMergeOrder(null);
		if (previousVerify == null) {
			System.clearProperty(VERIFY);
		} else {
			System.setProperty(VERIFY, previousVerify);
		}
	}

	@Test
	public void differentPropertiesOfAnElementMerge() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		change(bob(), new Runnable() {
			public void run() {
				his(a).setDescription("bob's"); //$NON-NLS-1$
			}
		});
		bob().commit();
		alice().rename(a, "alice's"); //$NON-NLS-1$

		alice().update(ConflictPolicy.THEIRS_WIN);

		assertEquals("alice's", a.getName()); //$NON-NLS-1$
		assertEquals("bob's", a.getDescription()); //$NON-NLS-1$
		converge();
	}

	@Test
	public void theirsWinsTakesOnlyTheConflictingProperty() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		bob().rename(his(a), "bob's"); //$NON-NLS-1$
		bob().commit();
		change(alice(), new Runnable() {
			public void run() {
				a.setName("alice's"); //$NON-NLS-1$
				a.setDescription("alice's"); //$NON-NLS-1$
			}
		});

		alice().update(ConflictPolicy.THEIRS_WIN);

		assertEquals("bob's", a.getName()); //$NON-NLS-1$
		assertEquals("alice's", a.getDescription()); //$NON-NLS-1$
		converge();
	}

	@Test
	public void anAtomicCommandIsStillOneChangeAfterAMerge() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		final TestElement b = shared("B"); //$NON-NLS-1$
		final TestElement c = shared("C"); //$NON-NLS-1$
		bob().rename(his(a), "bob's"); //$NON-NLS-1$
		bob().commit();
		atomically(new Runnable() {
			public void run() {
				a.setName("alice's"); //$NON-NLS-1$
				b.setName("alice's too"); //$NON-NLS-1$
			}
		});
		alice().rename(c, "separate"); //$NON-NLS-1$

		alice().update(ConflictPolicy.MINE_WINS);

		final List<AbstractOperation> operations = localOperations(alice());
		int composites = 0;
		for (final AbstractOperation operation : operations) {
			composites += operation instanceof CompositeOperation ? 1 : 0;
		}
		assertEquals(operations.toString(), 2, operations.size());
		assertEquals(operations.toString(), 1, composites);

		// a later conflict on the other half still decides both
		bob().rename(his(b), "bob's too"); //$NON-NLS-1$
		bob().commit();
		alice().update(ConflictPolicy.THEIRS_WIN);

		assertEquals("bob's", a.getName()); //$NON-NLS-1$
		assertEquals("bob's too", b.getName()); //$NON-NLS-1$
		assertEquals("separate", c.getName()); //$NON-NLS-1$
		converge();
	}

	@Test
	public void anEditedElementKeepsItsDeletedContainerButNotTheRest() throws ESException {
		final TestElement chapter = shared("chapter"); //$NON-NLS-1$
		final TestElement section = child(chapter, "section"); //$NON-NLS-1$
		final TestElement edited = child(section, "edited"); //$NON-NLS-1$
		child(section, "other"); //$NON-NLS-1$
		share();
		bob().delete(his(chapter));
		bob().commit();
		final String id = alice().idOf(edited).getId();
		alice().rename(edited, "alice's"); //$NON-NLS-1$

		alice().update(ConflictPolicy.MINE_WINS);

		final List<String> names = new ArrayList<String>();
		TestElement kept = null;
		for (final EObject element : alice().getInternalProject().getAllModelElements()) {
			names.add(((TestElement) element).getName());
			if (id.equals(alice().idOf(element).getId())) {
				kept = (TestElement) element;
			}
		}
		assertEquals(3, names.size());
		assertTrue(names.toString(), names.containsAll(Arrays.asList("chapter", "section", "alice's"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		assertEquals("section", ((TestElement) kept.eContainer()).getName()); //$NON-NLS-1$
		converge();
	}

	@Test
	public void bothReorderAListAsConfigured() throws ESException {
		for (final OrderMode mode : new OrderMode[] { OrderMode.THEIRS_FIRST, OrderMode.MINE_FIRST }) {
			Configuration.getClientBehavior().setMergeOrder(mode);
			final TestElement list = shared("list"); //$NON-NLS-1$
			child(list, "1"); //$NON-NLS-1$
			child(list, "2"); //$NON-NLS-1$
			child(list, "3"); //$NON-NLS-1$
			share();
			change(bob(), new Runnable() {
				public void run() {
					his(list).getContainedElements().move(0, 2);
				}
			});
			bob().commit();
			change(alice(), new Runnable() {
				public void run() {
					list.getContainedElements().move(2, 0);
				}
			});

			alice().update(ConflictPolicy.MINE_WINS);

			assertEquals(mode == OrderMode.THEIRS_FIRST ? Arrays.asList("3", "1", "2") : Arrays.asList("2", "3", "1"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
				names(list.getContainedElements()));
			converge();
		}
	}

	@Test
	public void anElementAndItsContainerChangePlaces() throws ESException {
		final TestElement outer = shared("outer"); //$NON-NLS-1$
		final TestElement inner = single(outer, "inner"); //$NON-NLS-1$
		final TestElement leaf = single(inner, "leaf"); //$NON-NLS-1$
		share();
		bob().rename(his(leaf), "bob's"); //$NON-NLS-1$
		bob().commit();
		change(alice(), new Runnable() {
			public void run() {
				alice().getInternalProject().getModelElements().add(inner);
				alice().getInternalProject().getModelElements().add(leaf);
				inner.setContainedElement(outer);
				outer.setContainedElement(leaf);
			}
		});

		alice().update(ConflictPolicy.MINE_WINS);

		assertSame(inner, outer.eContainer());
		assertSame(outer, leaf.eContainer());
		assertEquals("bob's", leaf.getName()); //$NON-NLS-1$
		converge();
	}

	@Test
	public void aNewElementKeepsItsContentsReferencesAndId() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		bob().rename(his(a), "bob's"); //$NON-NLS-1$
		bob().commit();
		final TestElement created = child(a, "created"); //$NON-NLS-1$
		final TestElement inside = child(created, "inside"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				created.getStrings().add("text"); //$NON-NLS-1$
				created.setReference(inside);
				inside.getReferences().add(a);
				a.setReference(created);
			}
		});
		final String id = alice().idOf(created).getId();

		alice().update(ConflictPolicy.MINE_WINS);

		assertEquals(id, alice().idOf(a.getReference()).getId());
		assertEquals(Arrays.asList("text"), a.getReference().getStrings()); //$NON-NLS-1$
		assertEquals("inside", a.getReference().getReference().getName()); //$NON-NLS-1$
		assertSame(a, a.getReference().getReference().getReferences().get(0));
		converge();
	}

	@Test
	public void aChangeThatWasTakenBackIsNoChange() throws ESException {
		final TestElement a = shared("A"); //$NON-NLS-1$
		bob().rename(his(a), "bob's"); //$NON-NLS-1$
		bob().commit();
		alice().rename(a, "alice's"); //$NON-NLS-1$
		alice().rename(a, "A"); //$NON-NLS-1$

		alice().update(ConflictPolicy.MINE_WINS);

		assertEquals("bob's", a.getName()); //$NON-NLS-1$
		assertTrue(localOperations(alice()).isEmpty());
		converge();
	}

	@Test
	public void aFeatureMapWithEntriesMergesByOperation() throws ESException {
		System.clearProperty(VERIFY);
		// EMFStore cannot record a change to a feature map, only an element that comes with one
		final TestElement a = TestmodelFactory.eINSTANCE.createTestElement();
		a.getFeatureMapEntries().add(FeatureMapUtil.createEntry(
			TestmodelPackage.Literals.TEST_ELEMENT__FEATURE_MAP_REFERENCES1,
			TestmodelFactory.eINSTANCE.createTestElement()));
		change(alice(), new Runnable() {
			public void run() {
				alice().getInternalProject().getModelElements().add(a);
			}
		});
		share();
		bob().rename(his(a), "bob's"); //$NON-NLS-1$
		bob().commit();
		alice().rename(a, "alice's"); //$NON-NLS-1$

		alice().update(ConflictPolicy.MINE_WINS);

		assertEquals("alice's", a.getName()); //$NON-NLS-1$
		assertNull(a.getDescription());
		assertEquals(1, a.getFeatureMapEntries().size());
		converge();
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

	private void converge() throws ESException {
		if (alice().hasLocalChanges()) {
			alice().commit();
		}
		bob().update();
		assertConverged();
	}

	private TestElement his(TestElement element) {
		return bob().find(element, alice());
	}

	private TestElement child(final TestElement parent, final String name) {
		return add(parent, name, true);
	}

	private TestElement single(final TestElement parent, final String name) {
		return add(parent, name, false);
	}

	private TestElement add(final TestElement parent, final String name, final boolean many) {
		return alice().edit(new Callable<TestElement>() {
			public TestElement call() {
				final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
				element.setName(name);
				if (many) {
					parent.getContainedElements().add(element);
				} else {
					parent.setContainedElement(element);
				}
				return element;
			}
		});
	}

	private static void change(TestClient client, final Runnable change) {
		client.edit(new Callable<Void>() {
			public Void call() {
				change.run();
				return null;
			}
		});
	}

	private void atomically(final Runnable change) {
		ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack()
			.execute(new AtomicChange(alice().getInternalProject()) {
				@Override
				protected void doExecute() {
					change.run();
				}
			});
	}

	/** A change command whose changes win or lose together. */
	private abstract static class AtomicChange extends ChangeCommand implements ESAtomicCommand {
		AtomicChange(Notifier notifier) {
			super(notifier);
		}
	}

	private static List<String> names(List<TestElement> elements) {
		final List<String> names = new ArrayList<String>();
		for (final TestElement element : elements) {
			names.add(element.getName());
		}
		return names;
	}

	private static List<AbstractOperation> localOperations(TestClient client) {
		final List<AbstractOperation> result = new ArrayList<AbstractOperation>();
		final ESCloseableIterable<AbstractOperation> operations = client.getProjectSpace().getLocalChangePackage()
			.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				result.add(operation);
			}
		} finally {
			operations.close();
		}
		return result;
	}
}
