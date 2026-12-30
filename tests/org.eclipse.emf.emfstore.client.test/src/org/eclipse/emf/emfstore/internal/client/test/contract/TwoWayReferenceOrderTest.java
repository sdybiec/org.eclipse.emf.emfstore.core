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
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;

import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * An element can have two-way references to elements of the project before it is added itself. The other ends then
 * already list it, but EMFStore records nothing until it is added. All clients must see these lists in the same order.
 */
public class TwoWayReferenceOrderTest extends ESTestWithTwoClients {

	private static final int ROUNDS = Integer.getInteger("emfstore.twowayorder.rounds", 40).intValue(); //$NON-NLS-1$
	private static final long SEED = Long.getLong("emfstore.twowayorder.seed", 1).longValue(); //$NON-NLS-1$

	/** Starts the test server. */
	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	/** Stops the test server. */
	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	private interface Change {
		void make();
	}

	private void edit(final Change change) {
		alice().edit(new Callable<Void>() {
			public Void call() {
				change.make();
				return null;
			}
		});
	}

	private static TestElement element(String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(name);
		return element;
	}

	private static List<String> names(List<TestElement> elements) {
		final List<String> names = new ArrayList<String>();
		for (final TestElement element : elements) {
			names.add(element.getName());
		}
		return names;
	}

	private void assertSameOrder(List<TestElement> elements) {
		for (final TestElement element : elements) {
			assertSameOrder(element, bob());
		}
	}

	private void assertSameOrder(TestElement element, TestClient other) {
		final TestElement theirs = other.find(element, alice());
		assertEquals(names(element.getNonContained_NToM()), names(theirs.getNonContained_NToM()));
		assertEquals(names(element.getNonContained_MToN()), names(theirs.getNonContained_MToN()));
		assertEquals(names(element.getNonContained_1ToN()), names(theirs.getNonContained_1ToN()));
	}

	@Test
	public void aLinkMadeBeforeAnotherKeepsItsPlace() throws ESException {
		final TestElement target = alice().addElement("target"); //$NON-NLS-1$
		final TestElement known = alice().addElement("known"); //$NON-NLS-1$
		alice().commit();
		bob().update();
		final TestElement added = element("added"); //$NON-NLS-1$
		edit(new Change() {
			public void make() {
				added.getNonContained_NToM().add(target);
				known.getNonContained_NToM().add(target);
			}
		});
		edit(new Change() {
			public void make() {
				alice().getProject().getModelElements().add(added);
			}
		});
		// adding the element last must not put it last in this list
		assertEquals(Arrays.asList("added", "known"), names(target.getNonContained_MToN())); //$NON-NLS-1$ //$NON-NLS-2$
		alice().commit();
		bob().update();
		assertSameOrder(target, bob());
		assertConverged();
	}

	@Test
	public void aSingleValuedEndKeepsItsPlaceInTheList() throws ESException {
		final TestElement target = alice().addElement("target"); //$NON-NLS-1$
		final TestElement known = alice().addElement("known"); //$NON-NLS-1$
		alice().commit();
		bob().update();
		final TestElement added = element("added"); //$NON-NLS-1$
		edit(new Change() {
			public void make() {
				added.setNonContained_NTo1(target);
				known.setNonContained_NTo1(target);
				alice().getProject().getModelElements().add(added);
			}
		});
		assertEquals(Arrays.asList("added", "known"), names(target.getNonContained_1ToN())); //$NON-NLS-1$ //$NON-NLS-2$
		alice().commit();
		bob().update();
		assertSameOrder(target, bob());
		assertConverged();
	}

	@Test
	public void randomLinksBeforeAdding() throws ESException {
		for (int round = 0; round < ROUNDS; round++) {
			final Random random = new Random(SEED * 10007 + round);
			final List<TestElement> elements = new ArrayList<TestElement>();
			for (int i = 0; i < 4; i++) {
				elements.add(alice().addElement("r" + round + "e" + i)); //$NON-NLS-1$ //$NON-NLS-2$
			}
			alice().commit();
			bob().update();
			final List<TestElement> outside = new ArrayList<TestElement>();
			for (int i = 0; i < 3; i++) {
				outside.add(element("r" + round + "n" + i)); //$NON-NLS-1$ //$NON-NLS-2$
			}
			final List<TestElement> all = new ArrayList<TestElement>(elements);
			all.addAll(outside);
			for (int step = 0; step < 8; step++) {
				edit(new Change() {
					public void make() {
						for (int i = 0; i <= random.nextInt(3); i++) {
							change(random, elements, outside, all);
						}
					}
				});
			}
			edit(new Change() {
				public void make() {
					alice().getProject().getModelElements().addAll(outside);
				}
			});
			alice().commit();
			bob().update();
			assertSameOrder(all);
			assertConverged();
		}
	}

	private void change(Random random, List<TestElement> elements, List<TestElement> outside, List<TestElement> all) {
		final TestElement one = all.get(random.nextInt(all.size()));
		final TestElement other = all.get(random.nextInt(all.size()));
		switch (random.nextInt(7)) {
		case 0:
			if (!one.getNonContained_NToM().contains(other)) {
				one.getNonContained_NToM().add(random.nextInt(one.getNonContained_NToM().size() + 1), other);
			}
			break;
		case 1:
			one.setNonContained_NTo1(other);
			break;
		case 2:
			if (!one.getNonContained_MToN().isEmpty()) {
				one.getNonContained_MToN().move(0, one.getNonContained_MToN().size() - 1);
			}
			break;
		case 3:
			if (!one.getNonContained_1ToN().isEmpty()) {
				one.getNonContained_1ToN().remove(0);
			}
			break;
		case 4:
			// a new element inside another new one comes into the project with it
			if (one != other && outside.contains(one) && outside.contains(other) && other.eContainer() == null
				&& one.eContainer() != other) {
				one.getContainedElements().add(other);
				outside.remove(other);
			}
			break;
		case 5:
			if (one != other && !one.getNonContained_NToM().isEmpty()) {
				one.getNonContained_NToM().remove(0);
				if (!one.getNonContained_NToM().contains(other)) {
					one.getNonContained_NToM().add(0, other);
				}
			}
			break;
		default:
			if (!outside.isEmpty()) {
				final TestElement added = outside.remove(random.nextInt(outside.size()));
				alice().getProject().getModelElements().add(added);
			}
			break;
		}
	}
}
