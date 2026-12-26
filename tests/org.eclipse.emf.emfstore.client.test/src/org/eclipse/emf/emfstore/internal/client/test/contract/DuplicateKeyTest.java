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
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.ExtendedMetaData;
import org.eclipse.emf.emfstore.client.ESDuplicateKey;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESSyncOptions;
import org.eclipse.emf.emfstore.client.ESSyncResult;
import org.eclipse.emf.emfstore.client.callbacks.ESCommitCheck;
import org.eclipse.emf.emfstore.client.exceptions.ESCommitRefusedException;
import org.eclipse.emf.emfstore.client.observer.ESDuplicateKeyObserver;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.DuplicateKeyMode;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.MergeMode;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/**
 * Elements of one list that have the same key are reported after an update, before a commit and once in a sync. The
 * model has a library whose items are in contained lists, in plain and two-way references and in a feature map, all with
 * keys.
 */
@RunWith(Parameterized.class)
public class DuplicateKeyTest extends ESTestWithTwoClients {

	private static final int ROUNDS = Integer.getInteger("emfstore.keys.rounds", 40); //$NON-NLS-1$
	private static final long SEED = Long.getLong("emfstore.keys.seed", 1); //$NON-NLS-1$

	private static EPackage ePackage;
	private static EClass library;
	private static EClass item;
	private static EAttribute code;
	private static EAttribute row;
	private static EAttribute number;
	private static EAttribute title;
	private static EReference items;
	private static EReference places;
	private static EReference favorites;
	private static EReference shown;
	private static EReference parts;

	private final MergeMode mode;
	private final boolean hasIndex;
	private String previousIndex;
	private final List<String> events = new ArrayList<String>();
	private List<ESDuplicateKey> last = Collections.emptyList();
	private Runnable reaction;
	private final ESDuplicateKeyObserver observer = new ESDuplicateKeyObserver() {
		public void duplicateKeysFound(ESLocalProject project, List<ESDuplicateKey> duplicates,
			IProgressMonitor monitor) {
			events.add(project.equals(alice().getProject()) ? "alice" : "bob"); //$NON-NLS-1$ //$NON-NLS-2$
			last = duplicates;
			if (reaction != null) {
				reaction.run();
			}
		}
	};

	/**
	 * @param mode how updates merge
	 * @param hasIndex whether the clients keep an index of references
	 */
	public DuplicateKeyTest(MergeMode mode, boolean hasIndex) {
		this.mode = mode;
		this.hasIndex = hasIndex;
	}

	/** @return both ways to merge, and no index */
	@Parameters(name = "{0}, index {1}")
	public static Collection<Object[]> modes() {
		return Arrays.asList(new Object[] { MergeMode.SLOTS, true }, new Object[] { MergeMode.SLOTS, false },
			new Object[] { MergeMode.OPERATIONS, true });
	}

	@BeforeClass
	public static void beforeClass() {
		createModel();
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
		EPackage.Registry.INSTANCE.remove(ePackage.getNsURI());
	}

	private static void createModel() {
		ePackage = EcoreFactory.eINSTANCE.createEPackage();
		ePackage.setName("keys"); //$NON-NLS-1$
		ePackage.setNsPrefix("keys"); //$NON-NLS-1$
		ePackage.setNsURI("http://www.eclipse.org/emfstore/test/keys"); //$NON-NLS-1$
		library = eClass("Library"); //$NON-NLS-1$
		item = eClass("Item"); //$NON-NLS-1$
		code = attribute(item, "code", EcorePackage.Literals.ESTRING); //$NON-NLS-1$
		row = attribute(item, "row", EcorePackage.Literals.ESTRING); //$NON-NLS-1$
		number = attribute(item, "number", EcorePackage.Literals.EINT); //$NON-NLS-1$
		title = attribute(item, "title", EcorePackage.Literals.ESTRING); //$NON-NLS-1$
		items = reference(library, "items", item, true, code); //$NON-NLS-1$
		places = reference(library, "places", item, true, row, number); //$NON-NLS-1$
		favorites = reference(library, "favorites", item, false, code); //$NON-NLS-1$
		shown = reference(library, "shown", item, false, code); //$NON-NLS-1$
		final EReference shownIn = reference(item, "shownIn", library, false); //$NON-NLS-1$
		shown.setEOpposite(shownIn);
		shownIn.setEOpposite(shown);
		final EAttribute content = attribute(library, "content", EcorePackage.Literals.EFEATURE_MAP_ENTRY); //$NON-NLS-1$
		content.setUpperBound(ETypedElement.UNBOUNDED_MULTIPLICITY);
		content.setUnique(false);
		ExtendedMetaData.INSTANCE.setContentKind(library, ExtendedMetaData.MIXED_CONTENT);
		ExtendedMetaData.INSTANCE.setFeatureKind(content, ExtendedMetaData.ELEMENT_WILDCARD_FEATURE);
		ExtendedMetaData.INSTANCE.setName(content, ":mixed"); //$NON-NLS-1$
		parts = reference(library, "parts", item, true, code); //$NON-NLS-1$
		parts.setTransient(true);
		parts.setVolatile(true);
		parts.setDerived(true);
		ExtendedMetaData.INSTANCE.setFeatureKind(parts, ExtendedMetaData.ELEMENT_FEATURE);
		EPackage.Registry.INSTANCE.put(ePackage.getNsURI(), ePackage);
	}

	private static EClass eClass(String name) {
		final EClass eClass = EcoreFactory.eINSTANCE.createEClass();
		eClass.setName(name);
		ePackage.getEClassifiers().add(eClass);
		return eClass;
	}

	private static EAttribute attribute(EClass owner, String name, EDataType type) {
		final EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
		attribute.setName(name);
		attribute.setEType(type);
		owner.getEStructuralFeatures().add(attribute);
		return attribute;
	}

	private static EReference reference(EClass owner, String name, EClass type, boolean containment,
		EAttribute... keys) {
		final EReference reference = EcoreFactory.eINSTANCE.createEReference();
		reference.setName(name);
		reference.setEType(type);
		reference.setContainment(containment);
		reference.setUpperBound(ETypedElement.UNBOUNDED_MULTIPLICITY);
		reference.getEKeys().addAll(Arrays.asList(keys));
		owner.getEStructuralFeatures().add(reference);
		return reference;
	}

	@Override
	@Before
	public void before() {
		previousIndex = System.setProperty(ProjectSpaceBase.INVERSE_CROSS_REFERENCE_CACHE_PROPERTY,
			String.valueOf(hasIndex));
		super.before();
		Configuration.getClientBehavior().setMergeMode(mode);
		ESWorkspaceProviderImpl.getObserverBus().register(observer);
	}

	@Override
	@After
	public void after() {
		ESWorkspaceProviderImpl.getObserverBus().unregister(observer);
		Configuration.getClientBehavior().setMergeMode(null);
		Configuration.getClientBehavior().setDuplicateKeyMode(null);
		if (previousIndex == null) {
			System.clearProperty(ProjectSpaceBase.INVERSE_CROSS_REFERENCE_CACHE_PROPERTY);
		} else {
			System.setProperty(ProjectSpaceBase.INVERSE_CROSS_REFERENCE_CACHE_PROPERTY, previousIndex);
		}
		super.after();
	}

	@Test
	public void bothAddTheSameKey() throws ESException {
		for (final EReference reference : new EReference[] { items, parts }) {
			if (reference == parts && mode == MergeMode.OPERATIONS) {
				// two changes to one feature map are a conflict there, so only one of the elements is left
				continue;
			}
			events.clear();
			final EObject shared = sharedLibrary();
			add(bob(), his(shared), reference, "A1"); //$NON-NLS-1$
			bob().commit();
			assertEvents();
			final ModelElementId mine = alice().idOf(add(alice(), shared, reference, "A1")); //$NON-NLS-1$

			alice().update(ConflictPolicy.MINE_WINS);

			assertEvents("alice"); //$NON-NLS-1$
			assertEquals(1, last.size());
			final ESDuplicateKey duplicate = last.get(0);
			assertSame(shared, duplicate.getOwner());
			assertSame(reference, duplicate.getReference());
			assertEquals(Arrays.asList(code), duplicate.getKeys());
			assertEquals(Arrays.asList((Object) "A1"), duplicate.getValues()); //$NON-NLS-1$
			assertEquals(list(shared, reference), duplicate.getElements());
			assertEquals(2, duplicate.getElements().size());
			assertEquals(Arrays.asList(alice().find(mine)), duplicate.getLocalElements());
			assertEquals(1, duplicate.getIncomingElements().size());
			assertFalse(duplicate.getIncomingElements().contains(alice().find(mine)));
			assertTrue(duplicate.toString(), duplicate.toString().contains("code=A1")); //$NON-NLS-1$

			// the commit goes on, and Bob hears of it too
			alice().commit();
			bob().update();
			assertEvents("alice", "alice", "bob"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			assertConverged();
		}
	}

	@Test
	public void aSyncReportsOnceAndReturnsTheDuplicates() throws ESException {
		final EObject shared = sharedLibrary();
		add(bob(), his(shared), items, "A1"); //$NON-NLS-1$
		assertTrue(bob().sync(ConflictPolicy.MINE_WINS).getDuplicateKeys().isEmpty());
		final ModelElementId mine = alice().idOf(add(alice(), shared, items, "A1")); //$NON-NLS-1$

		final ESSyncResult result = alice().sync(ConflictPolicy.MINE_WINS);

		assertEvents("alice"); //$NON-NLS-1$
		assertTrue(result.isCommitted());
		assertEquals(1, result.getDuplicateKeys().size());
		assertEquals(Arrays.asList(alice().find(mine)), result.getDuplicateKeys().get(0).getLocalElements());
		assertEquals(1, result.getDuplicateKeys().get(0).getIncomingElements().size());
		assertEquals(1, bob().sync(ConflictPolicy.MINE_WINS).getDuplicateKeys().size());
		assertTrue(alice().sync(ConflictPolicy.MINE_WINS).getDuplicateKeys().isEmpty());
		assertEvents("alice", "bob"); //$NON-NLS-1$ //$NON-NLS-2$
		assertConverged();
	}

	@Test
	public void anObserverCanRepairWithinTheSync() throws ESException {
		final EObject shared = sharedLibrary();
		add(bob(), his(shared), items, "A1"); //$NON-NLS-1$
		bob().commit();
		add(alice(), shared, items, "A1"); //$NON-NLS-1$
		reaction = new Runnable() {
			public void run() {
				set(alice(), last.get(0).getLocalElements().get(0), code, "A2"); //$NON-NLS-1$
			}
		};

		alice().sync(ConflictPolicy.MINE_WINS);
		bob().update();

		assertEvents("alice"); //$NON-NLS-1$
		assertConverged();
		assertTrue(bob().getProject().findDuplicateKeys().isEmpty());
	}

	/** Refuses a commit while one of the user's own elements has the key of another. */
	private ESSyncOptions refusingDuplicates(final List<Integer> calls) {
		return new ESSyncOptions().setMaxLeaseWaitMs(0).setCommitCheck(new ESCommitCheck() {
			public void beforeCommit(ESLocalProject project, List<ESDuplicateKey> duplicateKeys,
				IProgressMonitor monitor) throws ESCommitRefusedException {
				calls.add(duplicateKeys.size());
				for (final ESDuplicateKey duplicate : duplicateKeys) {
					if (!duplicate.getLocalElements().isEmpty()) {
						throw new ESCommitRefusedException(duplicate.toString());
					}
				}
			}
		});
	}

	@Test
	public void aCheckCanStopTheCommitOfASync() throws ESException {
		final EObject shared = sharedLibrary();
		add(bob(), his(shared), items, "A1"); //$NON-NLS-1$
		bob().commit();
		final ModelElementId mine = alice().idOf(add(alice(), shared, items, "A1")); //$NON-NLS-1$
		final List<Integer> calls = new ArrayList<Integer>();

		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				alice().sync(refusingDuplicates(calls), ConflictPolicy.MINE_WINS);
				// the second sync receives nothing, and the duplicate is still the user's
				fail("The sync committed a duplicate key"); //$NON-NLS-1$
			} catch (final ESCommitRefusedException expected) {
				assertTrue(expected.getMessage(), expected.getMessage().contains("code=A1")); //$NON-NLS-1$
			}
		}

		// refused once for each sync, not once for each attempt
		assertEquals(Arrays.asList(1, 1), calls);
		assertEquals(2, list(shared, items).size());
		assertTrue(alice().hasLocalChanges());
		// nothing was sent, and the project is free again
		assertFalse(bob().sync(refusingDuplicates(calls), ConflictPolicy.MINE_WINS).isCommitted());
		assertEquals(1, list(his(shared), items).size());
		assertEquals("Not asked with nothing to commit", 2, calls.size()); //$NON-NLS-1$

		// the update has put a new object in place of the one added above
		set(alice(), alice().find(mine), code, "A2"); //$NON-NLS-1$
		assertTrue(alice().sync(refusingDuplicates(calls), ConflictPolicy.MINE_WINS).isCommitted());
		bob().update();
		assertEquals(Arrays.asList(1, 1, 0), calls);
		assertConverged();
	}

	@Test
	public void aCheckSeesTheProjectAfterTheRepairs() throws ESException {
		final EObject shared = sharedLibrary();
		add(bob(), his(shared), items, "A1"); //$NON-NLS-1$
		bob().commit();
		add(alice(), shared, items, "A1"); //$NON-NLS-1$
		reaction = new Runnable() {
			public void run() {
				set(alice(), last.get(0).getLocalElements().get(0), code, "A2"); //$NON-NLS-1$
			}
		};
		final List<Integer> calls = new ArrayList<Integer>();

		assertTrue(alice().sync(refusingDuplicates(calls), ConflictPolicy.MINE_WINS).isCommitted());

		assertEquals(Arrays.asList(0), calls);
		bob().update();
		assertConverged();
	}

	@Test
	public void aFailingCheckStopsTheCommitToo() throws ESException {
		final EObject shared = sharedLibrary();
		add(alice(), shared, items, "A1"); //$NON-NLS-1$
		try {
			alice().sync(new ESSyncOptions().setCommitCheck(new ESCommitCheck() {
				public void beforeCommit(ESLocalProject project, List<ESDuplicateKey> duplicateKeys,
					IProgressMonitor monitor) {
					throw new IllegalStateException("check"); //$NON-NLS-1$
				}
			}), ConflictPolicy.MINE_WINS);
			fail("The sync committed although its check failed"); //$NON-NLS-1$
		} catch (final IllegalStateException expected) {
			assertEquals("check", expected.getMessage()); //$NON-NLS-1$
		}
		assertTrue(alice().hasLocalChanges());
		assertTrue(alice().sync(new ESSyncOptions().setMaxLeaseWaitMs(0), ConflictPolicy.MINE_WINS).isCommitted());
	}

	@Test
	public void aFailingObserverDoesNotStopTheUpdate() throws ESException {
		final EObject shared = sharedLibrary();
		add(bob(), his(shared), items, "A1"); //$NON-NLS-1$
		bob().commit();
		add(alice(), shared, items, "A1"); //$NON-NLS-1$
		reaction = new Runnable() {
			public void run() {
				throw new IllegalStateException("the observer fails on purpose"); //$NON-NLS-1$
			}
		};

		alice().update(ConflictPolicy.MINE_WINS);
		alice().commit();
		bob().update();

		assertEvents("alice", "alice", "bob"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		assertConverged();
	}

	@Test
	public void aChangedKeyIsFoundInEveryListOfTheElement() throws ESException {
		final EObject shared = sharedLibrary();
		final EObject other = sharedLibrary();
		final EObject one = add(alice(), shared, items, "A1"); //$NON-NLS-1$
		final EObject two = add(alice(), other, items, "A2"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				list(shared, favorites).addAll(Arrays.asList(one, two));
				list(other, shown).addAll(Arrays.asList(one, two));
			}
		});
		share();
		assertEvents();

		set(bob(), his(two), code, "A1"); //$NON-NLS-1$
		bob().commit();

		assertEvents("bob"); //$NON-NLS-1$
		assertEquals(new HashSet<EReference>(Arrays.asList(favorites, shown)), references(last));
		alice().update();
		assertEvents("bob", "alice"); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(new HashSet<EReference>(Arrays.asList(favorites, shown)), references(last));
		for (final ESDuplicateKey duplicate : last) {
			assertEquals(Arrays.asList(two), duplicate.getIncomingElements());
			assertTrue(duplicate.getLocalElements().isEmpty());
			assertEquals(Arrays.asList(one, two), duplicate.getElements());
		}
	}

	@Test
	public void aMoveOrANewLinkCanLeadToADuplicate() throws ESException {
		final EObject shared = sharedLibrary();
		final EObject other = sharedLibrary();
		add(alice(), shared, items, "A1"); //$NON-NLS-1$
		final EObject two = add(alice(), other, items, "A1"); //$NON-NLS-1$
		share();
		assertEvents();

		change(alice(), new Runnable() {
			public void run() {
				list(shared, items).add(two);
			}
		});
		alice().commit();
		assertEvents("alice"); //$NON-NLS-1$
		bob().update();
		assertEvents("alice", "bob"); //$NON-NLS-1$ //$NON-NLS-2$

		// from the item's end of the two-way reference
		change(alice(), new Runnable() {
			@SuppressWarnings("unchecked")
			public void run() {
				for (final EObject element : list(shared, items)) {
					((EList<EObject>) element.eGet(shown.getEOpposite())).add(other);
				}
			}
		});
		alice().commit();
		assertEquals(Collections.singleton(shown), references(last));
		assertEvents("alice", "bob", "alice"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	@Test
	public void allKeysCountTogetherAndEmptyOnesDoNot() throws ESException {
		final EObject shared = sharedLibrary();
		change(alice(), new Runnable() {
			public void run() {
				list(shared, places).addAll(Arrays.asList(place("r", 1), place("r", 2), place("s", 1))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				// nothing filled in
				list(shared, places).addAll(Arrays.asList(place(null, 0), place(null, 0), place(" ", 0))); //$NON-NLS-1$
				list(shared, items).addAll(Arrays.asList(create(null), create(null), create(""), create(""))); //$NON-NLS-1$ //$NON-NLS-2$
			}
		});
		alice().commit();
		assertEvents();
		assertTrue(alice().getProject().findDuplicateKeys().isEmpty());

		change(alice(), new Runnable() {
			public void run() {
				// one part is enough to be a key
				list(shared, places).addAll(Arrays.asList(place("r", 1), place(null, 7), place(null, 7))); //$NON-NLS-1$
			}
		});
		alice().commit();
		assertEvents("alice"); //$NON-NLS-1$
		assertEquals(2, last.size());
		assertEquals(Arrays.asList((Object) "r", 1), last.get(0).getValues()); //$NON-NLS-1$
		assertEquals(Arrays.asList((Object) null, 7), last.get(1).getValues());
	}

	@Test
	public void anOldDuplicateIsNotReportedAgain() throws ESException {
		final EObject shared = sharedLibrary();
		final EObject one = add(alice(), shared, items, "A1"); //$NON-NLS-1$
		add(alice(), shared, items, "A1"); //$NON-NLS-1$
		share();
		events.clear();

		// changes to the list and to the elements that have nothing to do with the duplicate
		add(alice(), shared, items, "A2"); //$NON-NLS-1$
		set(alice(), one, title, "a title"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				list(shared, items).move(0, 1);
			}
		});
		share();

		assertEvents();
		assertEquals(1, alice().getProject().findDuplicateKeys().size());
		assertTrue(alice().getProject().findDuplicateKeys().get(0).getLocalElements().isEmpty());

		// a third one makes it news
		add(alice(), shared, items, "A1"); //$NON-NLS-1$
		alice().commit();
		assertEvents("alice"); //$NON-NLS-1$
		assertEquals(3, last.get(0).getElements().size());
		assertEquals(1, last.get(0).getLocalElements().size());
	}

	@Test
	public void aDuplicateThatIsGoneIsNotReported() throws ESException {
		final EObject shared = sharedLibrary();
		add(alice(), shared, items, "A1"); //$NON-NLS-1$
		share();
		final EObject second = add(alice(), shared, items, "A1"); //$NON-NLS-1$
		final EObject third = add(alice(), shared, items, "A1"); //$NON-NLS-1$
		set(alice(), second, code, "A2"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				EcoreUtil.delete(third);
			}
		});

		share();

		assertEvents();
	}

	@Test
	public void aNewLibraryArrivesWithItsDuplicates() throws ESException {
		final EObject created = EcoreUtil.create(library);
		list(created, items).addAll(Arrays.asList(create("A1"), create("A1"))); //$NON-NLS-1$ //$NON-NLS-2$
		change(bob(), new Runnable() {
			public void run() {
				bob().getInternalProject().getModelElements().add(created);
			}
		});
		bob().commit();
		alice().update();

		assertEvents("bob", "alice"); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(2, last.get(0).getIncomingElements().size());
	}

	/** Operations are written as XMI, where EMF names an element in a list with keys by the values of its keys. */
	@Test
	public void newElementsWithTheSameOrNoKeysKeepTheirIds() throws ESException {
		for (final EReference reference : new EReference[] { items, places, parts }) {
			final EObject created = EcoreUtil.create(library);
			for (final String key : new String[] { "same", "same", null, null, "it's [1] / 2" }) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				list(created, reference).add(create(key));
			}
			change(alice(), new Runnable() {
				public void run() {
					alice().getInternalProject().getModelElements().add(created);
					list(created, favorites).addAll(created.eContents());
				}
			});

			share();

			// what was sent has the right ids: a later change reaches the right element
			set(alice(), list(created, reference).get(1), title, "the second"); //$NON-NLS-1$
			share();
			// deleting and undoing sends them once more
			change(alice(), new Runnable() {
				public void run() {
					EcoreUtil.delete(created);
				}
			});
			alice().getProject().revert();
			assertSameModel(alice(), bob());
		}
	}

	@Test
	public void nothingIsReportedWhenOff() throws ESException {
		Configuration.getClientBehavior().setDuplicateKeyMode(DuplicateKeyMode.OFF);
		final EObject shared = sharedLibrary();
		add(alice(), shared, items, "A1"); //$NON-NLS-1$
		add(alice(), shared, items, "A1"); //$NON-NLS-1$

		assertTrue(alice().sync(ConflictPolicy.MINE_WINS).getDuplicateKeys().isEmpty());
		bob().update();

		assertEvents();
		assertEquals(1, alice().getProject().findDuplicateKeys().size());
	}

	/** Every duplicate that a sync brings about is reported, and nothing that is none. */
	@Test
	public void noDuplicateIsMissed() throws ESException {
		final List<EObject> libraries = Arrays.asList(sharedLibrary(), sharedLibrary(), sharedLibrary());
		final Random random = new Random(SEED);
		int found = 0;
		for (int round = 0; round < ROUNDS; round++) {
			for (final TestClient client : new TestClient[] { alice(), bob() }) {
				final List<EObject> own = new ArrayList<EObject>();
				for (final EObject element : libraries) {
					own.add(client == alice() ? element : his(element));
				}
				final Set<String> before = describe(client, client.getProject().findDuplicateKeys());
				for (int i = random.nextInt(3); i >= 0; i--) {
					change(client, new Runnable() {
						public void run() {
							edit(own, random);
						}
					});
				}
				final ESSyncResult result = client.sync(ConflictPolicy.MINE_WINS);
				final Set<String> after = describe(client, client.getProject().findDuplicateKeys());
				final Set<String> reported = describe(client, result.getDuplicateKeys());
				final String message = "round " + round + " " + client; //$NON-NLS-1$ //$NON-NLS-2$
				assertTrue(message + ": reported " + reported + " of " + after, after.containsAll(reported)); //$NON-NLS-1$ //$NON-NLS-2$
				after.removeAll(before);
				// a group that only got smaller is no news
				for (final String duplicate : after) {
					assertTrue(message + ": missed " + duplicate, //$NON-NLS-1$
						reported.contains(duplicate) || isPartOfOne(duplicate, before));
				}
				found += reported.size();
			}
		}
		bob().sync(ConflictPolicy.MINE_WINS);
		alice().sync(ConflictPolicy.MINE_WINS);
		assertConverged();
		assertTrue("only " + found, found > ROUNDS / 2); //$NON-NLS-1$
	}

	private static void edit(List<EObject> libraries, Random random) {
		final EReference[] references = { items, places, favorites, shown, parts };
		final EObject owner = libraries.get(random.nextInt(libraries.size()));
		final EReference reference = references[random.nextInt(references.length)];
		final List<EObject> all = new ArrayList<EObject>();
		for (final EObject element : libraries) {
			all.addAll(element.eContents());
		}
		final EObject some = all.isEmpty() ? null : all.get(random.nextInt(all.size()));
		final String key = "k" + random.nextInt(8); //$NON-NLS-1$
		switch (some == null ? 0 : random.nextInt(6)) {
		case 0:
		case 1:
			final EObject created = create(key);
			created.eSet(row, "r" + random.nextInt(2)); //$NON-NLS-1$
			created.eSet(number, random.nextInt(3));
			list(owner, reference.isContainment() ? reference : items).add(created);
			break;
		case 2:
			some.eSet(code, key);
			break;
		case 3:
			some.eSet(number, random.nextInt(3));
			break;
		case 4:
			if (!list(owner, reference).contains(some)) {
				list(owner, reference).add(some);
			}
			break;
		default:
			EcoreUtil.delete(some);
			break;
		}
	}

	private static boolean isPartOfOne(String duplicate, Set<String> others) {
		final int elements = duplicate.indexOf('[');
		for (final String other : others) {
			if (other.startsWith(duplicate.substring(0, elements)) && Arrays.asList(split(other, elements))
				.containsAll(Arrays.asList(split(duplicate, elements)))) {
				return true;
			}
		}
		return false;
	}

	private static String[] split(String duplicate, int elements) {
		return duplicate.substring(elements + 1, duplicate.length() - 1).split(", "); //$NON-NLS-1$
	}

	private static Set<String> describe(TestClient client, List<ESDuplicateKey> duplicates) {
		final Set<String> result = new HashSet<String>();
		for (final ESDuplicateKey duplicate : duplicates) {
			final Set<String> ids = new TreeSet<String>();
			for (final EObject element : duplicate.getElements()) {
				ids.add(client.idOf(element).getId());
			}
			result.add(client.idOf(duplicate.getOwner()).getId() + "." + duplicate.getReference().getName() //$NON-NLS-1$
				+ duplicate.getValues().toString().replace('[', '(') + ids);
		}
		return result;
	}

	private void assertEvents(String... expected) {
		assertEquals(Arrays.asList(expected), events);
	}

	private static Set<EReference> references(List<ESDuplicateKey> duplicates) {
		final Set<EReference> references = new HashSet<EReference>();
		for (final ESDuplicateKey duplicate : duplicates) {
			references.add(duplicate.getReference());
		}
		return references;
	}

	private EObject sharedLibrary() throws ESException {
		final EObject created = EcoreUtil.create(library);
		change(alice(), new Runnable() {
			public void run() {
				alice().getInternalProject().getModelElements().add(created);
			}
		});
		share();
		return created;
	}

	private void share() throws ESException {
		alice().commit();
		bob().update();
		assertConverged();
	}

	private EObject his(EObject element) {
		return bob().find(element, alice());
	}

	private static EObject add(TestClient client, final EObject owner, final EReference reference, String key) {
		final EObject created = create(key);
		change(client, new Runnable() {
			public void run() {
				list(owner, reference).add(created);
			}
		});
		return created;
	}

	private static void set(TestClient client, final EObject element, final EAttribute attribute, final Object value) {
		change(client, new Runnable() {
			public void run() {
				element.eSet(attribute, value);
			}
		});
	}

	private static EObject create(String key) {
		final EObject element = EcoreUtil.create(item);
		element.eSet(code, key);
		return element;
	}

	private static EObject place(String itsRow, int itsNumber) {
		final EObject element = EcoreUtil.create(item);
		element.eSet(row, itsRow);
		element.eSet(number, itsNumber);
		return element;
	}

	@SuppressWarnings("unchecked")
	private static EList<EObject> list(EObject owner, EReference reference) {
		return (EList<EObject>) owner.eGet(reference);
	}

	private static void change(TestClient client, final Runnable change) {
		client.edit(new Callable<Void>() {
			public Void call() {
				change.run();
				return null;
			}
		});
	}
}
