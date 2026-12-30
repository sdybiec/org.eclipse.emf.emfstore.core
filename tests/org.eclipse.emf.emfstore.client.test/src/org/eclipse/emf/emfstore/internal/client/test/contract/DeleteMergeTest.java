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
import static org.junit.Assume.assumeFalse;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.edit.command.ChangeCommand;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.MergeMode;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.ProjectInvariants;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.ESOperation;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/**
 * Deletions that meet another user's links and additions. Whoever syncs first and wins, both users end up with the same
 * project, which a new checkout also has, and can go on working.
 */
@RunWith(Parameterized.class)
public class DeleteMergeTest extends ESTestWithTwoClients {

	/** The four ends of the two-way links. */
	private enum Link {
		ONE_TO_MANY {
			@Override
			void set(TestElement from, TestElement to) {
				from.getNonContained_1ToN().add(to);
			}
		},
		MANY_TO_ONE {
			@Override
			void set(TestElement from, TestElement to) {
				from.setNonContained_NTo1(to);
			}
		},
		N_TO_M {
			@Override
			void set(TestElement from, TestElement to) {
				from.getNonContained_NToM().add(to);
			}
		},
		M_TO_N {
			@Override
			void set(TestElement from, TestElement to) {
				from.getNonContained_MToN().add(to);
			}
		};

		abstract void set(TestElement from, TestElement to);
	}

	private static final String VERIFY = "emfstore.merge.verify"; //$NON-NLS-1$

	private final MergeMode mode;
	private final ConflictPolicy policy;
	private final boolean deleterFirst;
	private final boolean sync;

	/** The ids of alice's elements, also of those she deleted. */
	private final Map<EObject, ModelElementId> ids = new HashMap<EObject, ModelElementId>();
	private String previousVerify;
	private TestElement holder;
	private TestElement a;
	private TestElement b;
	private TestElement c;

	public DeleteMergeTest(MergeMode mode, ConflictPolicy policy, boolean deleterFirst, boolean sync) {
		this.mode = mode;
		this.policy = policy;
		this.deleterFirst = deleterFirst;
		this.sync = sync;
	}

	@Parameters(name = "{0} {1} deleterFirst={2} sync={3}")
	public static Collection<Object[]> parameters() {
		final List<Object[]> parameters = new ArrayList<Object[]>();
		for (final MergeMode mode : MergeMode.values()) {
			for (final ConflictPolicy policy : Arrays.asList(ConflictPolicy.MINE_WINS, ConflictPolicy.THEIRS_WIN)) {
				for (final boolean first : new boolean[] { true, false }) {
					parameters.add(new Object[] { mode, policy, first, true });
					if (mode == MergeMode.SLOTS) {
						parameters.add(new Object[] { mode, policy, first, false });
					}
				}
			}
		}
		return parameters;
	}

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Before
	public void share() throws ESException {
		Configuration.getClientBehavior().setMergeMode(mode);
		previousVerify = System.setProperty(VERIFY, "fail"); //$NON-NLS-1$
		create();
	}

	@After
	public void mergeAsConfigured() {
		Configuration.getClientBehavior().setMergeMode(null);
		if (previousVerify == null) {
			System.clearProperty(VERIFY);
		} else {
			System.setProperty(VERIFY, previousVerify);
		}
	}

	/** Three elements in a holder, which both users have. */
	private void create() throws ESException {
		stack().flush();
		edit(() -> alice().getProject().getModelElements().clear());
		holder = alice().addElement("holder"); //$NON-NLS-1$
		a = element("a"); //$NON-NLS-1$
		b = element("b"); //$NON-NLS-1$
		c = element("c"); //$NON-NLS-1$
		edit(() -> holder.getContainedElements().addAll(Arrays.asList(a, b, c)));
		publish();
	}

	private void publish() throws ESException {
		for (final EObject element : alice().getInternalProject().getAllModelElements()) {
			ids.put(element, alice().idOf(element));
		}
		alice().commit();
		bob().update();
	}

	// --- 1. Deleting an element that others refer to by a two-way link ---

	@Test
	public void deletesALinkedElement() throws ESException {
		linkAll();
		publish();
		delete(alice(), a);
		merge();
		assertNull(his(a));
	}

	@Test
	public void deletesALinkedElementWhoseReferrersChange() throws ESException {
		linkAll();
		publish();
		delete(alice(), a);
		edit(() -> {
			his(b).setName("renamed"); //$NON-NLS-1$
			his(b).getNonContained_NToM().move(0, his(b).getNonContained_NToM().size() - 1);
			his(c).getNonContained_1ToN().clear();
		});
		merge();
	}

	@Test
	public void deletesAnElementThatGetsALink() throws ESException {
		for (final Link link : Link.values()) {
			delete(alice(), a);
			edit(() -> link.set(his(b), his(a)));
			merge(link.name());
			create();
		}
	}

	@Test
	public void deletesALinkedElementThatGetsAnotherLink() throws ESException {
		for (final Link link : Link.values()) {
			linkAll();
			publish();
			delete(alice(), a);
			final TestElement added = element("added"); //$NON-NLS-1$
			edit(() -> {
				his(holder).getContainedElements().add(added);
				link.set(added, his(a));
			});
			merge(link.name());
			create();
		}
	}

	@Test
	public void deletesTheContainerOfALinkedElement() throws ESException {
		for (final Link link : Link.values()) {
			final TestElement outside = alice().addElement("outside"); //$NON-NLS-1$
			linkAll();
			edit(() -> link.set(outside, a));
			publish();
			delete(alice(), holder);
			edit(() -> link.set(his(outside), his(c)));
			merge(link.name());
			create();
		}
	}

	// --- 2. Deleting, adding back and deleting again ---

	@Test
	public void deletesUndoesAndDeletesAgainWhileLinked() throws ESException {
		for (final Link link : Link.values()) {
			linkAll();
			publish();
			execute(alice(), () -> EcoreUtil.delete(a, true));
			undo(alice());
			execute(alice(), () -> EcoreUtil.delete(a, true));
			edit(() -> link.set(his(c), his(a)));
			merge(link.name());
			create();
		}
	}

	/** Undoes the deletion alone, as undo per document does. */
	@Test
	public void deletesUndoesThatChangeAloneAndDeletesAgainWhileLinked() throws ESException {
		for (final Link link : Link.values()) {
			linkAll();
			publish();
			delete(alice(), a);
			final Set<String> deletion = new LinkedHashSet<String>();
			for (final ESOperation operation : alice().getProject().getUncommittedOperations(0)) {
				deletion.add(operation.getId());
			}
			alice().rename(b, "renamed"); //$NON-NLS-1$
			alice().getProject().undoOperations(deletion);
			final TestElement again = (TestElement) alice().find(ids.get(a));
			assertEquals("a", again.getName()); //$NON-NLS-1$
			delete(alice(), again);
			edit(() -> link.set(his(c), his(a)));
			merge(link.name());
			create();
		}
	}

	@Test
	public void deletesAndUndoesWhileLinked() throws ESException {
		for (final Link link : Link.values()) {
			execute(alice(), () -> EcoreUtil.delete(a, true));
			undo(alice());
			edit(() -> link.set(his(c), his(a)));
			merge(link.name());
			assertEquals("a", his(a).getName()); //$NON-NLS-1$
			create();
		}
	}

	@Test
	public void deletesAddsBackAndDeletesAgainWhileLinked() throws ESException {
		for (final Link link : Link.values()) {
			delete(alice(), a);
			edit(() -> holder.getContainedElements().add(a));
			delete(alice(), a);
			edit(() -> link.set(his(c), his(a)));
			merge(link.name());
			create();
		}
	}

	@Test
	public void sendsEachStepOfDeletingAddingBackAndDeletingAgain() throws ESException {
		for (final Link link : Link.values()) {
			edit(() -> link.set(his(c), his(a)));
			delete(alice(), a);
			alice().commit();
			edit(() -> holder.getContainedElements().add(a));
			alice().commit();
			delete(alice(), a);
			merge(link.name());
			create();
		}
	}

	@Test
	public void addsBackWhatTheOtherLearnedWasDeleted() throws ESException {
		for (final Link link : Link.values()) {
			linkAll();
			publish();
			delete(alice(), a);
			publish();
			edit(() -> holder.getContainedElements().add(a));
			publish();
			delete(alice(), a);
			edit(() -> link.set(his(c), his(a)));
			merge(link.name());
			create();
		}
	}

	// --- 3. Both delete the same element, and one had added something inside ---

	@Test
	public void bothDeleteAfterOneAddedInside() throws ESException {
		delete(alice(), a);
		edit(() -> his(a).getContainedElements().add(element("inside"))); //$NON-NLS-1$
		delete(bob(), his(a));
		merge();
		assertNull(alice().find(ids.get(a)));
	}

	@Test
	public void bothDeleteAfterOneAddedALinkedElementInside() throws ESException {
		for (final Link link : Link.values()) {
			linkAll();
			publish();
			delete(alice(), a);
			final TestElement inside = element("inside"); //$NON-NLS-1$
			edit(() -> {
				his(a).getContainedElements().add(inside);
				link.set(inside, his(b));
			});
			delete(bob(), his(a));
			merge(link.name());
			create();
		}
	}

	@Test
	public void bothDeleteAfterOneMovedAnElementInside() throws ESException {
		linkAll();
		publish();
		delete(alice(), a);
		edit(() -> his(a).getContainedElements().add(his(b)));
		delete(bob(), his(a));
		merge();
	}

	/**
	 * The merge by operation leaves the element that was added inside without an id here, and the server refuses the
	 * commit.
	 */
	@Test
	public void bothDeleteAfterOneAddedInsideAndUndid() throws ESException {
		assumeFalse("Known failure of the merge by operation", //$NON-NLS-1$
			mode == MergeMode.OPERATIONS && policy == ConflictPolicy.THEIRS_WIN && deleterFirst);
		delete(alice(), a);
		execute(bob(), () -> his(a).getContainedElements().add(element("inside"))); //$NON-NLS-1$
		execute(bob(), () -> EcoreUtil.delete(his(a), true));
		undo(bob());
		execute(bob(), () -> EcoreUtil.delete(his(a), true));
		merge();
	}

	@Test
	public void oneDeletesTheContainerAndTheOtherTheElementItAddedTo() throws ESException {
		linkAll();
		publish();
		delete(alice(), holder);
		edit(() -> his(a).getContainedElements().add(element("inside"))); //$NON-NLS-1$
		delete(bob(), his(a));
		merge();
	}

	// --- All of it, at random ---

	@Test
	public void randomDeletesLinksAndAdditions() throws ESException {
		final int rounds = Integer.getInteger("emfstore.deletemerge.rounds", 5); //$NON-NLS-1$
		final long firstSeed = Long.getLong("emfstore.deletemerge.seed", 1); //$NON-NLS-1$
		final int setting = mode.ordinal() * 8 + policy.ordinal() * 4 + (deleterFirst ? 2 : 0) + (sync ? 1 : 0);
		for (int round = 0; round < rounds; round++) {
			final long seed = (firstSeed * 100 + setting) * 10000 + round;
			final Random random = new Random(seed);
			linkAll();
			publish();
			final List<String> steps = new ArrayList<String>();
			for (final TestClient client : Arrays.asList(alice(), bob())) {
				final List<TestElement> all = new ArrayList<TestElement>();
				for (final TestElement element : Arrays.asList(a, b, c)) {
					all.add((TestElement) client.find(ids.get(element)));
				}
				final TestElement parent = (TestElement) client.find(ids.get(holder));
				for (int i = 0; i < 5; i++) {
					steps.add(client + " " + step(client, parent, all, random)); //$NON-NLS-1$
				}
			}
			merge("seed " + seed + " " + steps); //$NON-NLS-1$ //$NON-NLS-2$
			create();
		}
	}

	private String step(TestClient client, TestElement parent, List<TestElement> all, Random random) {
		final TestElement one = all.get(random.nextInt(all.size()));
		final TestElement other = all.get(random.nextInt(all.size()));
		final boolean present = client.getProject().contains(one);
		switch (random.nextInt(6)) {
		case 0:
		case 1:
			if (present) {
				execute(client, () -> EcoreUtil.delete(one, true));
				return "delete " + one.getName(); //$NON-NLS-1$
			}
			execute(client, () -> parent.getContainedElements().add(one));
			return "add back " + one.getName(); //$NON-NLS-1$
		case 2:
			undo(client);
			return "undo"; //$NON-NLS-1$
		case 3:
			if (!present) {
				return "-"; //$NON-NLS-1$
			}
			execute(client, () -> one.getContainedElements().add(element("inside"))); //$NON-NLS-1$
			return "add inside " + one.getName(); //$NON-NLS-1$
		default:
			if (!present || !client.getProject().contains(other)) {
				return "-"; //$NON-NLS-1$
			}
			final Link link = Link.values()[random.nextInt(4)];
			execute(client, () -> link.set(one, other));
			return "link " + one.getName() + " " + link + " " + other.getName(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		}
	}

	// --- Helpers ---

	/** Links a with b and c, both ways. */
	private void linkAll() {
		edit(() -> {
			b.getNonContained_NToM().addAll(Arrays.asList(a, c));
			c.getNonContained_1ToN().addAll(Arrays.asList(a, b));
			a.getNonContained_NToM().add(c);
			a.getNonContained_1ToN().add(c);
		});
	}

	private void merge() throws ESException {
		merge(""); //$NON-NLS-1$
	}

	/** Both send their changes, and each ends up with the same project as a new checkout. */
	private void merge(String what) throws ESException {
		final TestClient first = deleterFirst ? alice() : bob();
		final TestClient second = deleterFirst ? bob() : alice();
		String step = "first send"; //$NON-NLS-1$
		try {
			send(first);
			step = "second send"; //$NON-NLS-1$
			send(second);
			step = "first update"; //$NON-NLS-1$
			first.update();
			step = "comparison"; //$NON-NLS-1$
			assertConverged();
			check(first);
			check(second);
			step = "new checkout"; //$NON-NLS-1$
			final ESLocalProject fresh = first.getProject().getRemoteProject().checkout("fresh", first.getSession(), //$NON-NLS-1$
				new NullProgressMonitor());
			assertSameModel(first, new TestClient("fresh", first.getSession(), fresh)); //$NON-NLS-1$
			fresh.delete(new NullProgressMonitor());
			step = "going on"; //$NON-NLS-1$
			second.addElement("next"); //$NON-NLS-1$
			second.commit();
			first.update();
			assertConverged();
		} catch (final ESException | IOException | RuntimeException | AssertionError ex) {
			throw new AssertionError(step + " " + what + ": " + ex, ex); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	private void send(TestClient client) throws ESException {
		if (sync) {
			client.sync(policy);
			return;
		}
		client.update(policy);
		if (client.hasLocalChanges()) {
			client.commit();
		}
	}

	private static void check(TestClient client) {
		assertEquals(Collections.emptyList(), ProjectInvariants.check(client.getProjectSpace(), true));
	}

	private TestElement his(TestElement element) {
		return (TestElement) bob().find(ids.get(element));
	}

	private static void delete(TestClient client, TestElement element) {
		edit(() -> {
			final EList<TestElement> siblings = element.getContainer() == null ? null
				: element.getContainer().getContainedElements();
			if (siblings == null) {
				client.getProject().getModelElements().remove(element);
			} else {
				siblings.remove(element);
			}
		});
	}

	private static TestElement element(String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(name);
		return element;
	}

	private static void edit(Runnable change) {
		RunESCommand.run(() -> {
			change.run();
			return null;
		});
	}

	private static void execute(TestClient client, Runnable change) {
		stack().execute(new ChangeCommand(client.getInternalProject()) {
			@Override
			protected void doExecute() {
				change.run();
			}
		});
	}

	private static void undo(TestClient client) {
		edit(() -> {
			if (stack().canUndo()) {
				stack().undo();
			}
		});
	}

	private static CommandStack stack() {
		return ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack();
	}
}
