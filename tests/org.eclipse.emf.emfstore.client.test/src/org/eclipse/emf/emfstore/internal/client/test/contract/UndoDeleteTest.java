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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.command.CompoundCommand;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.edit.command.ChangeCommand;
import org.eclipse.emf.edit.command.RemoveCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * After a command has deleted an element, EMFStore cuts the references between the element or its contents and the
 * rest of the project. Undoing the command restores them, each in its place, and redoing it cuts them again.
 */
public class UndoDeleteTest extends ESTestWithTwoClients {

	private static final int ROUNDS = Integer.getInteger("emfstore.undodelete.rounds", 30); //$NON-NLS-1$
	private static final long SEED = Long.getLong("emfstore.undodelete.seed", 1); //$NON-NLS-1$

	private int created;

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Test
	public void referencesOfTheContentsComeBack() throws ESException {
		final TestElement a = alice().addElement("A"); //$NON-NLS-1$
		final TestElement target = alice().addElement("target"); //$NON-NLS-1$
		final TestElement inside = element("inside"); //$NON-NLS-1$
		change(new Runnable() {
			public void run() {
				a.getContainedElements().add(inside);
				inside.setReference(target);
				inside.getReferences().addAll(Arrays.asList(target, inside, a));
				inside.getElementMap().put(target, a);
			}
		});
		share();
		undoAndRedo(new Change() {
			@Override
			protected void doExecute() {
				EcoreUtil.delete(a, true);
			}
		});
		assertSame(target, inside.getReference());
		assertEquals(Arrays.asList(target, inside, a), inside.getReferences());
		assertSame(a, inside.getElementMap().get(target));
		share();
		assertConverged();
	}

	@Test
	public void referencesToTheElementComeBackInOrder() throws ESException {
		final TestElement a = alice().addElement("A"); //$NON-NLS-1$
		final TestElement b = alice().addElement("B"); //$NON-NLS-1$
		final TestElement c = alice().addElement("C"); //$NON-NLS-1$
		change(new Runnable() {
			public void run() {
				c.getReferences().addAll(Arrays.asList(b, a, c));
				c.setOtherReference(a);
				b.getNonContained_NToM().addAll(Arrays.asList(a, c));
				c.getNonContained_NToM().addAll(Arrays.asList(b, a));
				a.getNonContained_1ToN().addAll(Arrays.asList(c, b));
			}
		});
		share();
		undoAndRedo(remove(a));
		assertEquals(Arrays.asList(b, a, c), c.getReferences());
		assertSame(a, c.getOtherReference());
		assertEquals(Arrays.asList(b, c), a.getNonContained_MToN());
		assertEquals(Arrays.asList(c, b), a.getNonContained_1ToN());
		share();
		assertConverged();
	}

	@Test
	public void redoingAnAddKeepsTheReferences() throws ESException {
		final TestElement a = alice().addElement("A"); //$NON-NLS-1$
		share();
		final TestElement added = element("added"); //$NON-NLS-1$
		undoAndRedo(new Change() {
			@Override
			protected void doExecute() {
				a.getContainedElements().add(added);
				added.setReference(a);
				a.getReferences().addAll(Arrays.asList(added, a));
			}
		});
		stack().redo();
		assertSame(a, added.getReference());
		assertEquals(Arrays.asList(added, a), a.getReferences());
		share();
		assertConverged();
	}

	@Test
	public void elementsMovedIntoANewElementKeepTheirReferences() throws ESException {
		final TestElement a = alice().addElement("A"); //$NON-NLS-1$
		final TestElement b = alice().addElement("B"); //$NON-NLS-1$
		final TestElement moved = element("moved"); //$NON-NLS-1$
		change(new Runnable() {
			public void run() {
				a.getContainedElements().add(moved);
				moved.getContainedElements().add(element("inside")); //$NON-NLS-1$
				b.getReferences().addAll(Arrays.asList(moved, a));
				b.setReference(moved);
				moved.setReference(b);
			}
		});
		share();
		final TestElement added = element("new"); //$NON-NLS-1$
		change(new Runnable() {
			public void run() {
				added.getContainedElements2().add(moved);
				moved.getContainedElements().add(element("inside too")); //$NON-NLS-1$
				alice().getInternalProject().addModelElement(added);
			}
		});
		assertSame(added, moved.eContainer());
		assertEquals(Arrays.asList(moved, a), b.getReferences());
		share();
		assertConverged();
	}

	@Test
	public void elementsMovedWithinTheirFeatureIntoANewElementKeepTheirReferences() throws ESException {
		final TestElement a = alice().addElement("A"); //$NON-NLS-1$
		final TestElement moved = element("moved"); //$NON-NLS-1$
		change(new Runnable() {
			public void run() {
				a.getContainedElements().add(moved);
				a.setReference(moved);
			}
		});
		share();
		final TestElement added = element("new"); //$NON-NLS-1$
		change(new Runnable() {
			public void run() {
				added.getContainedElements().add(moved);
				a.getContainedElements().add(added);
			}
		});
		assertSame(moved, a.getReference());
		share();
		assertConverged();
	}

	@Test
	public void anyHistoryCanBeUndoneAndRedone() throws ESException {
		for (int round = 0; round < ROUNDS; round++) {
			final Random random = new Random(SEED * 1000 + round);
			final StringBuilder log = new StringBuilder("round " + round); //$NON-NLS-1$
			try {
				undoAndRedoHistory(random, log);
			} catch (final AssertionError | ESException | RuntimeException ex) {
				throw new AssertionError(ex + "\n" + log, ex); //$NON-NLS-1$
			}
		}
	}

	private void undoAndRedoHistory(Random random, StringBuilder log) throws ESException {
		while (all().size() < 6) {
			alice().addElement("e" + created++); //$NON-NLS-1$
		}
		final int edits = 4 + random.nextInt(5);
		final List<Project> states = new ArrayList<Project>();
		states.add(state());
		for (int i = 0; i < edits; i++) {
			final long seed = random.nextLong();
			final int kind = random.nextInt(4);
			final List<TestElement> all = all();
			if (all.isEmpty()) {
				break;
			}
			final TestElement element = all.get(random.nextInt(all.size()));
			log.append("\n kind ").append(kind).append(' ').append(element.getName()); //$NON-NLS-1$
			if (kind == 0) {
				stack().execute(remove(element));
			} else if (kind == 1) {
				final CompoundCommand compound = new CompoundCommand();
				compound.append(remove(element));
				compound.append(edits(seed, 2, log));
				stack().execute(compound);
			} else if (kind == 2) {
				final Random editRandom = new Random(seed);
				change(new Runnable() {
					public void run() {
						edit(editRandom, 3, log);
					}
				});
				if (!stack().canUndo()) {
					states.clear();
				}
			} else {
				stack().execute(edits(seed, 4, log));
			}
			states.add(state());
		}
		assertChangesGiveTheSameProject();
		int at = states.size() - 1;
		for (int step = 0; step < 3 * edits; step++) {
			final boolean undo = step < edits || random.nextInt(3) == 0;
			if (undo && at > 0 && stack().canUndo()) {
				log.append("\n undo to ").append(--at); //$NON-NLS-1$
				stack().undo();
			} else if (!undo && at < states.size() - 1) {
				log.append("\n redo to ").append(++at); //$NON-NLS-1$
				assertTrue(stack().canRedo());
				stack().redo();
			}
			assertState(states.get(at));
			assertChangesGiveTheSameProject();
		}
		share();
		assertConverged();
	}

	private Command edits(final long seed, final int count, final StringBuilder log) {
		return new Change() {
			@Override
			protected void doExecute() {
				edit(new Random(seed), count, log);
			}
		};
	}

	// BEGIN COMPLEX CODE
	private void edit(Random random, int count, StringBuilder log) {
		for (int i = 0; i < count; i++) {
			final List<TestElement> all = all();
			if (all.isEmpty()) {
				return;
			}
			final TestElement a = all.get(random.nextInt(all.size()));
			final TestElement b = all.get(random.nextInt(all.size()));
			final int kind = random.nextInt(14);
			log.append("\n  edit ").append(kind).append(' ').append(a.getName()).append(' ').append(b.getName()); //$NON-NLS-1$
			switch (kind) {
			case 0:
				EcoreUtil.delete(a, true);
				break;
			case 1:
				EcoreUtil.remove(a);
				break;
			case 2:
			case 3:
				if (!EcoreUtil.isAncestor(a, b)) {
					b.getContainedElements().add(a);
				}
				break;
			case 4:
				final TestElement created = element("e" + this.created++); //$NON-NLS-1$
				created.setReference(b);
				a.getContainedElements2().add(created);
				b.getReferences().add(0, created);
				break;
			case 5:
				a.setReference(b);
				break;
			case 6:
				a.setNonContained_NTo1(b);
				break;
			case 7:
				if (!a.getNonContained_NToM().contains(b)) {
					a.getNonContained_NToM().add(random.nextInt(a.getNonContained_NToM().size() + 1), b);
				}
				break;
			case 8:
				a.getElementMap().put(b, all.get(random.nextInt(all.size())));
				break;
			case 9:
				a.getStringToElementMap().put("key " + random.nextInt(3), b); //$NON-NLS-1$
				break;
			case 10:
				if (a.getReferences().size() > 1) {
					a.getReferences().move(0, a.getReferences().size() - 1);
				}
				break;
			case 11:
				a.getNonContained_MToN().clear();
				break;
			default:
				if (!a.getReferences().contains(b)) {
					a.getReferences().add(random.nextInt(a.getReferences().size() + 1), b);
				}
				break;
			}
		}
	}
	// END COMPLEX CODE

	/** Executes a command, undoes, redoes and undoes it, and checks the project each time. */
	private void undoAndRedo(Command command) {
		final Project before = state();
		stack().execute(command);
		final Project after = state();
		stack().undo();
		assertState(before);
		stack().redo();
		assertState(after);
		stack().undo();
		assertState(before);
	}

	private Command remove(TestElement element) {
		final EditingDomain domain = ESWorkspaceProviderImpl.getInstance().getEditingDomain();
		if (element.eContainer() instanceof TestElement) {
			return RemoveCommand.create(domain, element.eContainer(), element.eContainingFeature(), element);
		}
		return new RemoveCommand(domain, alice().getInternalProject().getModelElements(), element);
	}

	private List<TestElement> all() {
		final List<TestElement> result = new ArrayList<TestElement>();
		for (final Object element : alice().getInternalProject().getAllModelElements()) {
			if (element instanceof TestElement) {
				result.add((TestElement) element);
			}
		}
		return result;
	}

	private Project state() {
		return ModelUtil.clone(alice().getInternalProject());
	}

	private void assertState(Project expected) {
		assertSameProject(expected, alice().getInternalProject());
	}

	/** Applies alice's changes to bob's project, as he would get them. */
	private void assertChangesGiveTheSameProject() {
		final Project project = ModelUtil.clone(bob().getInternalProject());
		final ESCloseableIterable<AbstractOperation> changes = alice().getProjectSpace().getLocalChangePackage()
			.operations();
		try {
			for (final AbstractOperation operation : changes.iterable()) {
				ModelUtil.clone(operation).apply(project);
			}
		} finally {
			changes.close();
		}
		assertSameProject(project, alice().getInternalProject());
	}

	private static void assertSameProject(Project expected, Project actual) {
		if (!ModelUtil.areEqual(expected, actual)) {
			try {
				assertEquals(ModelUtil.eObjectToString(expected), ModelUtil.eObjectToString(actual));
			} catch (final SerializationException ex) {
				throw new IllegalStateException(ex);
			}
			fail("the projects differ"); //$NON-NLS-1$
		}
	}

	private void share() throws ESException {
		if (alice().hasLocalChanges()) {
			assertChangesGiveTheSameProject();
			alice().commit();
		}
		bob().update();
	}

	private static TestElement element(String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(name);
		return element;
	}

	private void change(final Runnable change) {
		alice().edit(new Callable<Void>() {
			public Void call() {
				change.run();
				return null;
			}
		});
	}

	private static CommandStack stack() {
		return ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack();
	}

	/** Records its changes on alice's project. */
	private abstract class Change extends ChangeCommand {
		Change() {
			super(alice().getInternalProject());
		}
	}
}
