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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/** Links from a project to the elements of another resource, such as a file open in another editor. */
public class LinksToOtherResourcesTest extends ESTestWithTwoClients {

	private TestElement orders;
	private TestElement products;
	private TestElement fileRoot;
	private Resource file;

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Test
	public void movesTheOtherResourcesContentsByDefault() throws ESException {
		share(false);
		link(fileRoot.getContainedElements().get(0));
		assertTrue(alice().getProject().contains(fileRoot));
		assertTrue(file.getContents().isEmpty());
	}

	@Test
	public void leavesTheOtherResourceAloneIfAllowed() throws ESException {
		share(true);
		final TestElement linked = fileRoot.getContainedElements().get(0);
		final int before = alice().getProject().getUncommittedOperationCount();
		link(linked);

		assertSame(linked, orders.getReference());
		assertSame(file, linked.eResource());
		assertFalse(alice().getProject().contains(fileRoot));
		assertEquals(before, alice().getProject().getUncommittedOperationCount());

		link(products);
		assertEquals(before + 1, alice().getProject().getUncommittedOperationCount());
		assertCommits();
		assertEquals("Products", bob().find(orders, alice()).getReference().getName()); //$NON-NLS-1$
	}

	@Test
	public void addsAnElementWithoutItsLinkToAnotherResource() throws ESException {
		share(true);
		final TestElement added = element("Added"); //$NON-NLS-1$
		added.setReference(fileRoot);
		added.getReferences().add(fileRoot);
		added.getReferences().add(products);
		edit(new Runnable() {
			public void run() {
				orders.getContainedElements().add(added);
			}
		});
		assertSame(file, fileRoot.eResource());
		edit(new Runnable() {
			public void run() {
				added.setReference(orders);
				added.getReferences().remove(fileRoot);
			}
		});
		assertCommits();
		assertEquals(1, bob().find(added, alice()).getReferences().size());
	}

	@Test
	public void recordsAListAsItLooksWithoutTheLinksToAnotherResource() throws ESException {
		share(true);
		final List<TestElement> inside = new ArrayList<TestElement>(products.getContainedElements());
		final List<TestElement> outside = new ArrayList<TestElement>(fileRoot.getContainedElements());
		final Random random = new Random(7);
		for (int round = 0; round < 20; round++) {
			for (int i = 0; i < 15; i++) {
				edit(new Runnable() {
					public void run() {
						change(orders.getReferences(), inside, outside, random);
					}
				});
			}
			edit(new Runnable() {
				public void run() {
					orders.getReferences().removeAll(outside);
				}
			});
			assertCommits();
		}
	}

	private static void change(EList<TestElement> list, List<TestElement> inside, List<TestElement> outside,
		Random random) {
		final List<TestElement> free = new ArrayList<TestElement>(random.nextBoolean() ? inside : outside);
		free.removeAll(list);
		final int position = list.isEmpty() ? 0 : random.nextInt(list.size());
		switch (list.isEmpty() ? 0 : random.nextInt(6)) {
		case 0:
			if (!free.isEmpty()) {
				list.add(position, free.get(0));
			}
			break;
		case 1:
			list.addAll(position, free.subList(0, Math.min(2, free.size())));
			break;
		case 2:
			list.remove(position);
			break;
		case 3:
			list.move(random.nextInt(list.size()), position);
			break;
		case 4:
			if (!free.isEmpty()) {
				list.set(position, free.get(0));
			}
			break;
		default:
			list.removeAll(new ArrayList<TestElement>(list.subList(position, Math.min(position + 2, list.size()))));
			break;
		}
	}

	/** A commit checks that the recorded operations lead to the same project. */
	private void assertCommits() throws ESException {
		alice().commit();
		bob().update();
		assertConverged();
	}

	private void link(final TestElement target) {
		edit(new Runnable() {
			public void run() {
				orders.setReference(target);
			}
		});
	}

	private void share(boolean allowed) throws ESException {
		orders = element("Orders"); //$NON-NLS-1$
		products = element("Products"); //$NON-NLS-1$
		fileRoot = element("File"); //$NON-NLS-1$
		for (int i = 0; i < 6; i++) {
			products.getContainedElements().add(element("Product " + i)); //$NON-NLS-1$
			fileRoot.getContainedElements().add(element("Linked " + i)); //$NON-NLS-1$
		}
		file = new XMIResourceImpl(URI.createURI("test:/file.xmi")); //$NON-NLS-1$
		file.getContents().add(fileRoot);
		edit(new Runnable() {
			public void run() {
				alice().getProject().getModelElements().add(orders);
				alice().getProject().getModelElements().add(products);
			}
		});
		alice().commit();
		bob().update();
		alice().getProject().setLinksToOtherResourcesAllowed(allowed);
	}

	private static TestElement element(String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(name);
		return element;
	}

	private void edit(final Runnable change) {
		alice().edit(new Callable<Void>() {
			public Void call() {
				change.run();
				return null;
			}
		});
	}
}
