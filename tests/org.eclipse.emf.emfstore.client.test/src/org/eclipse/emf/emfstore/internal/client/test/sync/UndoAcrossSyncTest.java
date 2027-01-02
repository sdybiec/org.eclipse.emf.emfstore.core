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
package org.eclipse.emf.emfstore.internal.client.test.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.edit.command.AddCommand;
import org.eclipse.emf.edit.command.DeleteCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.observer.ESUndoHistoryObserver;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.Usersession;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelPackage;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Undo and redo across sync, with each user in a named workspace of their own, so that each has their own editing
 * domain and command stack.
 */
public class UndoAcrossSyncTest extends NamedWorkspacesTestCase {

	private Client alice;
	private Client bob;
	private final List<Integer> truncations = Collections.synchronizedList(new ArrayList<Integer>());

	@Override
	@Before
	public void before() {
		super.before();
		Configuration.getClientBehavior().setKeepUndoAcrossSync(Boolean.TRUE);
	}

	@Override
	@After
	public void after() {
		Configuration.getClientBehavior().setKeepUndoAcrossSync(null);
		super.after();
	}

	private void openAliceAndBob() throws Exception {
		alice = open("alice"); //$NON-NLS-1$
		bob = open("bob"); //$NON-NLS-1$
		inside(alice, new Callable<Void>() {
			public Void call() {
				ESWorkspaceProviderImpl.getObserverBus().register(new ESUndoHistoryObserver() {
					public void undoHistoryTruncated(ESLocalProject localProject, int removedCommands) {
						truncations.add(Integer.valueOf(removedCommands));
					}
				});
				return null;
			}
		});
	}

	/** Alice creates and commits elements with these names, and Bob receives them. */
	private List<TestElement> shared(final String... names) throws Exception {
		final List<TestElement> elements = inside(alice, new Callable<List<TestElement>>() {
			public List<TestElement> call() throws Exception {
				final List<TestElement> result = new ArrayList<TestElement>();
				for (final String name : names) {
					result.add(alice.client.addElement(name));
				}
				alice.client.commit();
				return result;
			}
		});
		inside(bob, new Callable<Void>() {
			public Void call() throws Exception {
				bob.client.update();
				return null;
			}
		});
		// the shared setup is not the user's to undo
		inside(alice, new Callable<Void>() {
			public Void call() {
				stack(alice).flush();
				return null;
			}
		});
		return elements;
	}

	private static CommandStack stack(Client client) {
		return client.workspace.getEditingDomain().getCommandStack();
	}

	private static EditingDomain domain(Client client) {
		return client.workspace.getEditingDomain();
	}

	private static void execute(final Client client, final Command command) throws Exception {
		inside(client, new Callable<Void>() {
			public Void call() {
				stack(client).execute(command);
				return null;
			}
		});
	}

	private static Command rename(Client client, TestElement element, String name) {
		return SetCommand.create(domain(client), element, TestmodelPackage.Literals.TEST_ELEMENT__NAME, name);
	}

	private static void undo(final Client client) throws Exception {
		inside(client, new Callable<Void>() {
			public Void call() {
				assertTrue("nothing to undo for " + client.client.getName(), stack(client).canUndo()); //$NON-NLS-1$
				stack(client).undo();
				return null;
			}
		});
	}

	private static void sync(final Client client) throws Exception {
		inside(client, new Callable<Void>() {
			public Void call() throws Exception {
				client.client.sync(ConflictPolicy.MINE_WINS);
				return null;
			}
		});
	}

	private static void update(final Client client) throws Exception {
		inside(client, new Callable<Void>() {
			public Void call() throws Exception {
				client.client.update(ConflictPolicy.MINE_WINS);
				return null;
			}
		});
	}

	private TestElement bobsCopy(TestElement alicesElement) {
		return bob.client.find(alice.client.idOf(alicesElement));
	}

	@Test
	public void undoDoesNotLogAUserOutOrIn() throws Exception {
		openAliceAndBob();
		final TestElement element = shared("a").get(0); //$NON-NLS-1$
		inside(alice, new Callable<Void>() {
			public Void call() throws Exception {
				final Usersession usersession = alice.client.getProjectSpace().getUsersession();
				stack(alice).execute(rename(alice, element, "b")); //$NON-NLS-1$
				usersession.logIn();
				stack(alice).undo();
				assertEquals("a", element.getName()); //$NON-NLS-1$
				assertTrue(usersession.isLoggedIn());
				assertFalse(stack(alice).canUndo());
				return null;
			}
		});
		sync(alice);
	}

	@Test
	public void syncKeepsHistoryAndAnUndoAfterCommitReachesTheOtherClient() throws Exception {
		openAliceAndBob();
		final TestElement y = shared("y").get(0); //$NON-NLS-1$
		final Command renameY = rename(alice, y, "y2"); //$NON-NLS-1$
		execute(alice, renameY);
		sync(alice);

		// EMFStore's own commands for the sync are not in the history: the rename is still on top
		assertSame(renameY, stack(alice).getUndoCommand());
		undo(alice);
		assertEquals("y", y.getName()); //$NON-NLS-1$
		// the undo is a new local change, sent like any other
		assertTrue(alice.client.hasLocalChanges());
		sync(alice);
		update(bob);
		assertEquals("y", bobsCopy(y).getName()); //$NON-NLS-1$
		ESTestWithTwoClients.assertConverged(alice.client, bob.client);
		assertTrue(truncations.isEmpty());
	}

	@Test
	public void nonOverlappingIncomingChangeKeepsTheWholeHistory() throws Exception {
		openAliceAndBob();
		final List<TestElement> elements = shared("y", "z"); //$NON-NLS-1$ //$NON-NLS-2$
		final TestElement y = elements.get(0);
		execute(alice, rename(alice, y, "y2")); //$NON-NLS-1$
		execute(alice, rename(alice, y, "y3")); //$NON-NLS-1$
		sync(alice);

		final TestElement bobsZ = bobsCopy(elements.get(1));
		execute(bob, rename(bob, bobsZ, "bob")); //$NON-NLS-1$
		sync(bob);

		sync(alice);
		assertEquals("bob", elements.get(1).getName()); //$NON-NLS-1$
		undo(alice);
		undo(alice);
		assertEquals("y", y.getName()); //$NON-NLS-1$
		assertFalse(stack(alice).canUndo());
		sync(alice);
		sync(bob);
		ESTestWithTwoClients.assertConverged(alice.client, bob.client);
		assertTrue(truncations.isEmpty());
	}

	@Test
	public void incomingChangeToATouchedElementCutsTheHistoryThroughThatCommand() throws Exception {
		openAliceAndBob();
		final List<TestElement> elements = shared("y", "z"); //$NON-NLS-1$ //$NON-NLS-2$
		final TestElement y = elements.get(0);
		final TestElement z = elements.get(1);
		execute(alice, rename(alice, y, "y2")); //$NON-NLS-1$
		final Command renameZ = rename(alice, z, "z2"); //$NON-NLS-1$
		execute(alice, renameZ);
		sync(alice);

		update(bob);
		execute(bob, rename(bob, bobsCopy(y), "bob")); //$NON-NLS-1$
		sync(bob);

		update(alice);
		assertEquals("bob", y.getName()); //$NON-NLS-1$
		assertEquals(Collections.singletonList(Integer.valueOf(1)), truncations);
		// the rename of y is gone from the history; the newer rename of z can still be undone
		assertSame(renameZ, stack(alice).getUndoCommand());
		undo(alice);
		assertEquals("z", z.getName()); //$NON-NLS-1$
		assertFalse(stack(alice).canUndo());
		assertEquals("bob", y.getName()); //$NON-NLS-1$
		sync(alice);
		sync(bob);
		ESTestWithTwoClients.assertConverged(alice.client, bob.client);
	}

	@Test
	public void elementCreatedLocallyAndReplacedByTheUpdateCutsTheHistory() throws Exception {
		openAliceAndBob();
		shared("y"); //$NON-NLS-1$
		final TestElement x = TestmodelFactory.eINSTANCE.createTestElement();
		x.setName("x"); //$NON-NLS-1$
		execute(alice, AddCommand.create(domain(alice), alice.client.getInternalProject(),
			ModelPackage.Literals.PROJECT__MODEL_ELEMENTS, x));
		final ModelElementId xId = alice.client.idOf(x);

		inside(bob, new Callable<Void>() {
			public Void call() throws Exception {
				bob.client.addElement("b"); //$NON-NLS-1$
				bob.client.commit();
				return null;
			}
		});
		// the update takes x back and creates it again as a new object, which the add command does not hold
		update(alice);
		final TestElement current = alice.client.find(xId);
		assertNotNull(current);
		assertFalse(current == x);
		assertFalse(stack(alice).canUndo());
		assertEquals(Collections.singletonList(Integer.valueOf(1)), truncations);
		sync(alice);
		update(bob);
		ESTestWithTwoClients.assertConverged(alice.client, bob.client);
	}

	@Test
	public void redoOfADeleteAfterOthersLinkedTheElementLeavesNoDanglingReference() throws Exception {
		// the EMFStore developers' example: A and B reference each other; Bob links A to a new C while Alice
		// deletes A and undoes the delete; redoing the delete by replaying its old operation would leave A-C
		openAliceAndBob();
		final List<TestElement> elements = shared("A", "B"); //$NON-NLS-1$ //$NON-NLS-2$
		final TestElement a = elements.get(0);
		final TestElement b = elements.get(1);
		execute(alice, AddCommand.create(domain(alice), a, TestmodelPackage.Literals.TEST_ELEMENT__REFERENCES, b));
		execute(alice, AddCommand.create(domain(alice), b, TestmodelPackage.Literals.TEST_ELEMENT__REFERENCES, a));
		sync(alice);
		update(bob);

		inside(bob, new Callable<Void>() {
			public Void call() throws Exception {
				final TestElement bobsA = bobsCopy(a);
				final TestElement c = bob.client.addElement("C"); //$NON-NLS-1$
				bob.client.edit(new Callable<Void>() {
					public Void call() {
						bobsA.getReferences().add(c);
						return null;
					}
				});
				bob.client.commit();
				return null;
			}
		});

		execute(alice, DeleteCommand.create(domain(alice), a));
		undo(alice);
		assertTrue(stack(alice).canRedo());
		update(alice);
		// a sync is a new action: the redo history is gone, so the stale delete cannot be replayed
		assertFalse(stack(alice).canRedo());
		// no reference in Alice's project points outside it
		for (final EObject element : alice.client.getInternalProject().getAllModelElements()) {
			if (element instanceof TestElement) {
				for (final TestElement target : ((TestElement) element).getReferences()) {
					assertTrue(target + " is referenced but not in the project", //$NON-NLS-1$
						alice.client.getInternalProject().contains(target));
				}
			}
		}
		sync(alice);
		update(bob);
		ESTestWithTwoClients.assertConverged(alice.client, bob.client);
	}

	@Test
	public void withTheSwitchOffSyncClearsTheHistoryAsUpstreamDoes() throws Exception {
		Configuration.getClientBehavior().setKeepUndoAcrossSync(Boolean.FALSE);
		openAliceAndBob();
		final TestElement y = shared("y").get(0); //$NON-NLS-1$
		execute(alice, rename(alice, y, "y2")); //$NON-NLS-1$
		assertTrue(stack(alice).canUndo());
		sync(alice);
		assertFalse(stack(alice).canUndo());
		assertNull(stack(alice).getUndoCommand());
	}
}
