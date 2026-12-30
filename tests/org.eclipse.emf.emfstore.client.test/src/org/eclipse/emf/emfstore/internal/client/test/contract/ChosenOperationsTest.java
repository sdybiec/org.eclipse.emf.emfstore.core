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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.exceptions.ESDependentOperationsException;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.ESOperation;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Commits or undoes some of the local operations without the others, as an application does that keeps several documents
 * in one project.
 */
public class ChosenOperationsTest extends ESTestWithTwoClients {

	private TestElement orders;
	private TestElement products;

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Test
	public void commitsTheChosenOperationsOnly() throws ESException {
		share();
		final List<String> mine = ids(rename(orders, "Orders 2")); //$NON-NLS-1$
		final TestElement[] added = new TestElement[1];
		final List<String> others = ids(edit(new Runnable() {
			public void run() {
				added[0] = child(products, "new product"); //$NON-NLS-1$
			}
		}));
		mine.addAll(ids(rename(orders, "Orders 3"))); //$NON-NLS-1$

		assertTrue(project().canCommitOperations(mine));
		commit(mine);

		assertEquals(others, ids(project().getUncommittedOperations(0)));
		assertSame(products, added[0].eContainer());
		bob().update();
		assertEquals("Orders 3", bob().find(orders, alice()).getName()); //$NON-NLS-1$
		assertTrue(bob().find(products, alice()).getContainedElements().isEmpty());

		alice().commit();
		bob().update();
		assertConverged();
		assertEquals(1, bob().find(products, alice()).getContainedElements().size());
	}

	@Test
	public void refusesToCommitALinkToAnUncommittedElement() throws ESException {
		share();
		final TestElement[] added = new TestElement[1];
		edit(new Runnable() {
			public void run() {
				added[0] = child(products, "new product"); //$NON-NLS-1$
			}
		});
		final List<String> link = ids(edit(new Runnable() {
			public void run() {
				orders.setReference(added[0]);
			}
		}));
		assertFalse(project().canCommitOperations(link));
		final int before = project().getUncommittedOperationCount();
		final int version = project().getBaseVersion().getIdentifier();
		try {
			commit(link);
			fail("A link to nothing was committed"); //$NON-NLS-1$
		} catch (final ESDependentOperationsException expected) {
			assertEquals(before, project().getUncommittedOperationCount());
			assertEquals(version, project().getBaseVersion().getIdentifier());
			assertSame(added[0], orders.getReference());
		}
		alice().commit();
		bob().update();
		assertConverged();
	}

	@Test
	public void refusesToCommitWhatIsBehindTheServer() throws ESException {
		share();
		bob().update();
		bob().rename(bob().find(products, alice()), "Products 2"); //$NON-NLS-1$
		bob().commit();
		final List<String> mine = ids(rename(orders, "Orders 2")); //$NON-NLS-1$
		try {
			commit(mine);
			fail("A commit skipped a version"); //$NON-NLS-1$
		} catch (final ESUpdateRequiredException expected) {
			assertEquals(mine, ids(project().getUncommittedOperations(0)));
		}
	}

	@Test
	public void undoesTheChosenOperationsOnly() throws ESException {
		share();
		final List<String> mine = ids(rename(orders, "Orders 2")); //$NON-NLS-1$
		final TestElement[] added = new TestElement[1];
		final List<String> others = ids(edit(new Runnable() {
			public void run() {
				added[0] = child(products, "new product"); //$NON-NLS-1$
			}
		}));
		mine.addAll(ids(rename(orders, "Orders 3"))); //$NON-NLS-1$

		project().undoOperations(mine);

		assertEquals("Orders", orders.getName()); //$NON-NLS-1$
		assertEquals(others, ids(project().getUncommittedOperations(0)));
		assertSame(added[0], products.getContainedElements().get(0));
		alice().commit();
		bob().update();
		assertConverged();
	}

	@Test
	public void undoesAnElementBeforeOneThatStays() throws ESException {
		share();
		final List<String> first = ids(edit(new Runnable() {
			public void run() {
				orders.getStrings().add("first"); //$NON-NLS-1$
			}
		}));
		rename(products, "Products 2"); //$NON-NLS-1$

		project().undoOperations(first);

		assertTrue(orders.getStrings().isEmpty());
		assertEquals("Products 2", products.getName()); //$NON-NLS-1$
	}

	@Test
	public void refusesToUndoWhatOthersNeed() throws ESException {
		share();
		final TestElement[] added = new TestElement[1];
		final List<String> creation = ids(edit(new Runnable() {
			public void run() {
				added[0] = child(products, "new product"); //$NON-NLS-1$
			}
		}));
		edit(new Runnable() {
			public void run() {
				orders.setReference(added[0]);
			}
		});
		try {
			project().undoOperations(creation);
			fail("A linked element was undone"); //$NON-NLS-1$
		} catch (final ESDependentOperationsException expected) {
			assertSame(added[0], orders.getReference());
			assertSame(products, added[0].eContainer());
		}
	}

	@Test
	public void refusesAnUnknownOperation() throws ESException {
		share();
		rename(orders, "Orders 2"); //$NON-NLS-1$
		try {
			project().undoOperations(Collections.singleton("unknown")); //$NON-NLS-1$
			fail("An unknown operation was undone"); //$NON-NLS-1$
		} catch (final IllegalArgumentException expected) {
			assertEquals("Orders 2", orders.getName()); //$NON-NLS-1$
		}
	}

	@Test
	public void committingNothingLeavesTheVersion() throws ESException {
		share();
		rename(orders, "Orders 2"); //$NON-NLS-1$
		final int version = project().getBaseVersion().getIdentifier();
		commit(new ArrayList<String>());
		assertEquals(version, project().getBaseVersion().getIdentifier());
		assertEquals(1, project().getUncommittedOperationCount());
		assertTrue(project().getUncommittedOperations(1).isEmpty());
	}

	@Test
	public void theNewestOperationsComeInTheOrderTheyWereMade() throws ESException {
		share();
		final List<String> made = new ArrayList<String>();
		for (int i = 0; i < 5; i++) {
			made.addAll(ids(rename(i % 2 == 0 ? orders : products, "Name " + i))); //$NON-NLS-1$
		}
		assertEquals(5, made.size());
		for (int from = 0; from <= 5; from++) {
			assertEquals(made.subList(from, 5), ids(project().getUncommittedOperations(from)));
		}
	}

	@Test
	public void aNewElementIsCommittedWithoutItsSiblingDocument() throws ESException {
		share();
		final TestElement[] added = new TestElement[2];
		final List<String> mine = ids(edit(new Runnable() {
			public void run() {
				added[0] = child(orders, "new order"); //$NON-NLS-1$
			}
		}));
		edit(new Runnable() {
			public void run() {
				added[1] = child(products, "new product"); //$NON-NLS-1$
			}
		});
		commit(mine);
		bob().update();
		assertEquals("new order", bob().find(added[0], alice()).getName()); //$NON-NLS-1$
		assertNull(bob().find(added[1], alice()));
		assertFalse(project().getUncommittedOperations(0).isEmpty());
	}

	private void share() throws ESException {
		orders = alice().addElement("Orders"); //$NON-NLS-1$
		products = alice().addElement("Products"); //$NON-NLS-1$
		alice().commit();
		bob().update();
	}

	private ESLocalProject project() {
		return alice().getProject();
	}

	private void commit(Collection<String> operations) throws ESException {
		project().commitOperations(operations, "some", null, new NullProgressMonitor()); //$NON-NLS-1$
	}

	private List<ESOperation> rename(final TestElement element, final String name) {
		return edit(new Runnable() {
			public void run() {
				element.setName(name);
			}
		});
	}

	private List<ESOperation> edit(final Runnable change) {
		final int before = project().getUncommittedOperationCount();
		alice().edit(new Callable<Void>() {
			public Void call() {
				change.run();
				return null;
			}
		});
		return project().getUncommittedOperations(before);
	}

	private static TestElement child(TestElement parent, String name) {
		final TestElement child = TestmodelFactory.eINSTANCE.createTestElement();
		child.setName(name);
		parent.getContainedElements().add(child);
		return child;
	}

	private static List<String> ids(List<ESOperation> operations) {
		final List<String> ids = new ArrayList<String>();
		for (final ESOperation operation : operations) {
			ids.add(operation.getId());
		}
		assertEquals(ids.size(), new HashSet<String>(ids).size());
		return ids;
	}
}
