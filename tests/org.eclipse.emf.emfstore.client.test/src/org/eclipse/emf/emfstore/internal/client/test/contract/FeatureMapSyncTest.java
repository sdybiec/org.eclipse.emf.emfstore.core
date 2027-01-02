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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;

import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.ExtendedMetaData;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.ecore.xml.type.XMLTypePackage;
import org.eclipse.emf.edit.command.ChangeCommand;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.MergeMode;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.ProjectInvariants;
import org.eclipse.emf.emfstore.internal.common.ResourceFactoryRegistry;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/**
 * Edits to feature maps are recorded, undone, synced and merged like any other edit. The model has mixed content: a
 * paragraph's map holds text, emphasized text, contained paragraphs and links to other paragraphs, in one order.
 */
@RunWith(Parameterized.class)
public class FeatureMapSyncTest extends ESTestWithTwoClients {

	private static final int ROUNDS = Integer.getInteger("emfstore.featuremaps.rounds", 40); //$NON-NLS-1$
	private static final long SEED = Long.getLong("emfstore.featuremaps.seed", 1); //$NON-NLS-1$
	private static final String VERIFY = "emfstore.merge.verify"; //$NON-NLS-1$

	private static EPackage ePackage;
	private static EClass paragraph;
	private static EAttribute content;
	private static EAttribute name;
	private static EAttribute emphasis;
	private static EReference child;
	private static EReference note;
	private static EReference link;

	private final MergeMode mode;
	private String previousVerify;
	private int created;

	/** @param mode how updates merge */
	public FeatureMapSyncTest(MergeMode mode) {
		this.mode = mode;
	}

	/** @return both ways to merge */
	@Parameters(name = "{0}")
	public static Collection<Object[]> modes() {
		return Arrays.asList(new Object[] { MergeMode.SLOTS }, new Object[] { MergeMode.OPERATIONS });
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
		ePackage.setName("mixed"); //$NON-NLS-1$
		ePackage.setNsPrefix("mixed"); //$NON-NLS-1$
		ePackage.setNsURI("http://www.eclipse.org/emfstore/test/mixed"); //$NON-NLS-1$
		paragraph = EcoreFactory.eINSTANCE.createEClass();
		paragraph.setName("Paragraph"); //$NON-NLS-1$
		ePackage.getEClassifiers().add(paragraph);
		ExtendedMetaData.INSTANCE.setContentKind(paragraph, ExtendedMetaData.MIXED_CONTENT);
		content = attribute("content", EcorePackage.Literals.EFEATURE_MAP_ENTRY, true); //$NON-NLS-1$
		content.setUnique(false);
		ExtendedMetaData.INSTANCE.setFeatureKind(content, ExtendedMetaData.ELEMENT_WILDCARD_FEATURE);
		ExtendedMetaData.INSTANCE.setName(content, ":mixed"); //$NON-NLS-1$
		name = attribute("name", EcorePackage.Literals.ESTRING, false); //$NON-NLS-1$
		emphasis = attribute("emphasis", EcorePackage.Literals.ESTRING, true); //$NON-NLS-1$
		emphasis.setUnique(false);
		inMap(emphasis);
		child = reference("child", true); //$NON-NLS-1$
		note = reference("note", true); //$NON-NLS-1$
		link = reference("link", false); //$NON-NLS-1$
		EPackage.Registry.INSTANCE.put(ePackage.getNsURI(), ePackage);
	}

	private static EAttribute attribute(String featureName, EDataType type, boolean many) {
		final EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
		attribute.setName(featureName);
		attribute.setEType(type);
		attribute.setUpperBound(many ? ETypedElement.UNBOUNDED_MULTIPLICITY : 1);
		paragraph.getEStructuralFeatures().add(attribute);
		return attribute;
	}

	private static EReference reference(String featureName, boolean containment) {
		final EReference reference = EcoreFactory.eINSTANCE.createEReference();
		reference.setName(featureName);
		reference.setEType(paragraph);
		reference.setContainment(containment);
		reference.setUpperBound(ETypedElement.UNBOUNDED_MULTIPLICITY);
		paragraph.getEStructuralFeatures().add(reference);
		inMap(reference);
		return reference;
	}

	private static void inMap(EStructuralFeature feature) {
		feature.setTransient(true);
		feature.setVolatile(true);
		feature.setDerived(true);
		ExtendedMetaData.INSTANCE.setFeatureKind(feature, ExtendedMetaData.ELEMENT_FEATURE);
	}

	@Before
	public void setMode() {
		Configuration.getClientBehavior().setMergeMode(mode);
		previousVerify = System.setProperty(VERIFY, "fail"); //$NON-NLS-1$
	}

	@After
	public void resetMode() {
		Configuration.getClientBehavior().setMergeMode(null);
		if (previousVerify == null) {
			System.clearProperty(VERIFY);
		} else {
			System.setProperty(VERIFY, previousVerify);
		}
	}

	@Test
	public void everyKindOfEntryReachesTheOtherClient() throws ESException {
		final EObject a = shared("A"); //$NON-NLS-1$
		final EObject b = shared("B"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				text(a, "one "); //$NON-NLS-1$
				map(a).add(emphasis, "two"); //$NON-NLS-1$
				map(a).add(child, create("inside")); //$NON-NLS-1$
				text(a, "one "); //$NON-NLS-1$
				map(a).add(link, b);
			}
		});
		share();
		assertEquals("one |emphasis:two|child:inside|one |link:B", print(bob(), his(a))); //$NON-NLS-1$
		final EObject inside = (EObject) map(a).getValue(2);
		assertNotNull(alice().idOf(inside));

		change(alice(), new Runnable() {
			public void run() {
				map(a).move(0, 4);
				map(a).set(2, FeatureMapUtil.createEntry(emphasis, "2")); //$NON-NLS-1$
				inside.eSet(name, "renamed"); //$NON-NLS-1$
			}
		});
		share();
		assertEquals("link:B|one |emphasis:2|child:renamed|one ", print(bob(), his(a))); //$NON-NLS-1$

		change(alice(), new Runnable() {
			public void run() {
				map(a).removeAll(Arrays.asList(map(a).get(0), map(a).get(2)));
			}
		});
		share();
		assertEquals("one |child:renamed|one ", print(bob(), his(a))); //$NON-NLS-1$

		change(alice(), new Runnable() {
			public void run() {
				map(a).clear();
			}
		});
		share();
		assertEquals("", print(bob(), his(a))); //$NON-NLS-1$
		assertEquals(2, bob().getInternalProject().getAllModelElements().size());
	}

	/** Replacing an entry that contains an element, by a link or another element, deletes that element. */
	@Test
	public void replacingAnEntryDeletesItsElement() throws ESException {
		final EObject a = shared("A"); //$NON-NLS-1$
		final EObject b = shared("B"); //$NON-NLS-1$
		final FeatureMap.Entry[] replacements = { FeatureMapUtil.createEntry(link, b),
			FeatureMapUtil.createEntry(child, create("other")), FeatureMapUtil.createEntry(note, create("another")) }; //$NON-NLS-1$
		final String[] expected = { "link:B", "child:other", "note:another" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		for (int i = 0; i < replacements.length; i++) {
			final FeatureMap.Entry replacement = replacements[i];
			change(alice(), new Runnable() {
				public void run() {
					map(a).clear();
					map(a).add(child, create("inside")); //$NON-NLS-1$
				}
			});
			share();
			final Project before = ModelUtil.clone(alice().getInternalProject());
			final CommandStack stack = execute(alice(), new Runnable() {
				public void run() {
					map(a).set(0, replacement);
				}
			});
			assertEquals(expected[i], print(alice(), a));
			assertConsistent(alice());
			stack.undo();
			assertSameProject("undone", before, alice().getInternalProject()); //$NON-NLS-1$
			assertConsistent(alice());
			stack.redo();
			assertConsistent(alice());
			share();
			assertEquals(expected[i], print(bob(), his(a)));
			assertConsistent(bob());
		}
	}

	/**
	 * Replacing an element by text needs an edit that nothing records for an undo: EMF's ChangeRecorder fails, because
	 * EMF reports the text as a contained element. Removing the entry and adding another one always works.
	 */
	@Test
	public void replacingAnElementByTextDeletesIt() throws ESException {
		Assume.assumeFalse(ESWorkspaceProviderImpl.getInstance().getEditingDomain().getClass().getName()
			.contains("Transactional")); //$NON-NLS-1$
		final EObject a = shared("A"); //$NON-NLS-1$
		final EObject b = shared("B"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				map(a).add(child, create("inside")); //$NON-NLS-1$
				map(a).add(link, b);
			}
		});
		share();
		change(alice(), new Runnable() {
			public void run() {
				map(a).set(0, FeatureMapUtil.createTextEntry("one")); //$NON-NLS-1$
				map(a).set(1, FeatureMapUtil.createTextEntry("two")); //$NON-NLS-1$
			}
		});
		assertConsistent(alice());
		share();
		assertEquals("one|two", print(bob(), his(a))); //$NON-NLS-1$
		assertConsistent(bob());
	}

	/** An element that replaced a link is tracked like any other: deleting it removes the links to it. */
	@Test
	public void linksToAnElementThatReplacedALinkAreRemovedWithIt() throws ESException {
		final EObject a = shared("A"); //$NON-NLS-1$
		final EObject b = shared("B"); //$NON-NLS-1$
		final EObject inside = create("inside"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				map(a).add(link, b);
				map(a).set(0, FeatureMapUtil.createEntry(child, inside));
				map(b).add(link, a);
				map(inside).add(link, b);
			}
		});
		share();
		change(alice(), new Runnable() {
			public void run() {
				alice().getInternalProject().deleteModelElement(b);
			}
		});
		assertEquals("", print(inside)); //$NON-NLS-1$
		assertConsistent(alice());
		share();
		assertEquals("child:inside", print(bob(), his(a))); //$NON-NLS-1$
		assertConsistent(bob());
	}

	private static void assertConsistent(TestClient client) {
		assertEquals(Collections.emptyList(), ProjectInvariants.check(client.getProjectSpace(), true));
	}

	@Test
	public void deletingALinkedElementRemovesTheEntry() throws ESException {
		final EObject a = shared("A"); //$NON-NLS-1$
		final EObject b = shared("B"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				text(a, "see "); //$NON-NLS-1$
				map(a).add(link, b);
				text(a, " and more"); //$NON-NLS-1$
			}
		});
		share();
		delete(alice(), b);
		assertEquals("see | and more", print(alice(), a)); //$NON-NLS-1$
		alice().getProject().revert();
		assertEquals("see |link:B| and more", print(alice(), a)); //$NON-NLS-1$

		delete(alice(), alice().getInternalProject().getModelElements().get(
			"B".equals(alice().getInternalProject().getModelElements().get(1).eGet(name)) ? 1 : 0)); //$NON-NLS-1$
		share();
		assertEquals("see | and more", print(bob(), his(a))); //$NON-NLS-1$
	}

	@Test
	public void anElementMovesBetweenTheMapAndTheTopLevel() throws ESException {
		final EObject a = shared("A"); //$NON-NLS-1$
		final EObject b = shared("B"); //$NON-NLS-1$
		final String id = alice().idOf(b).getId();
		change(alice(), new Runnable() {
			public void run() {
				text(a, "text"); //$NON-NLS-1$
				map(a).add(0, child, b);
			}
		});
		share();
		assertEquals("child:B|text", print(bob(), his(a))); //$NON-NLS-1$
		assertEquals(id, bob().idOf((EObject) map(his(a)).getValue(0)).getId());

		change(alice(), new Runnable() {
			public void run() {
				alice().getInternalProject().getModelElements().add(b);
			}
		});
		share();
		assertEquals("text", print(bob(), his(a))); //$NON-NLS-1$
		assertEquals(id, bob().idOf(his(b)).getId());
	}

	@Test
	public void undoAndRedoRestoreTheMap() throws ESException {
		final EObject a = shared("A"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				text(a, "text"); //$NON-NLS-1$
				map(a).add(child, create("inside")); //$NON-NLS-1$
			}
		});
		share();
		final CommandStack stack = execute(alice(), new Runnable() {
			public void run() {
				map(a).move(0, 1);
				map(a).remove(1);
			}
		});
		stack.undo();
		assertEquals("text|child:inside", print(alice(), a)); //$NON-NLS-1$
		stack.redo();
		assertEquals("child:inside", print(alice(), a)); //$NON-NLS-1$
		share();
		assertEquals("child:inside", print(bob(), his(a))); //$NON-NLS-1$
	}

	@Test
	public void editsToDifferentEntriesMerge() throws ESException {
		final EObject a = shared("A"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				text(a, "first"); //$NON-NLS-1$
				map(a).add(child, create("inside")); //$NON-NLS-1$
				text(a, "last"); //$NON-NLS-1$
			}
		});
		share();
		final EObject his = his(a);
		change(bob(), new Runnable() {
			public void run() {
				map(his).add(0, emphasis, "bob's"); //$NON-NLS-1$
			}
		});
		bob().commit();
		change(alice(), new Runnable() {
			public void run() {
				map(a).set(2, FeatureMapUtil.createEntry(emphasis, "alice's")); //$NON-NLS-1$
			}
		});

		alice().update(ConflictPolicy.MINE_WINS);

		if (mode == MergeMode.SLOTS) {
			assertEquals("emphasis:bob's|first|child:inside|emphasis:alice's", print(alice(), a)); //$NON-NLS-1$
		} else {
			// merging by operation, the whole map is one property
			assertTrue(print(alice(), a), print(alice(), a).contains("alice's")); //$NON-NLS-1$
		}
		converge();
	}

	@Test
	public void anEditInsideADeletedEntryKeepsIt() throws ESException {
		final EObject a = shared("A"); //$NON-NLS-1$
		final EObject inside = alice().edit(new Callable<EObject>() {
			public EObject call() {
				final EObject element = create("inside"); //$NON-NLS-1$
				text(a, "before"); //$NON-NLS-1$
				map(a).add(child, element);
				text(a, "after"); //$NON-NLS-1$
				return element;
			}
		});
		share();
		delete(bob(), his(inside));
		assertEquals("before|after", print(bob(), his(a))); //$NON-NLS-1$
		bob().commit();
		change(alice(), new Runnable() {
			public void run() {
				inside.eSet(name, "alice's"); //$NON-NLS-1$
			}
		});

		alice().update(ConflictPolicy.MINE_WINS);

		if (mode == MergeMode.SLOTS) {
			assertEquals("before|child:alice's|after", print(alice(), a)); //$NON-NLS-1$
		}
		converge();
	}

	/** Without care, EMF's XML reader drops the text and gives an empty element for a link within the file. */
	@Test
	public void textAndLinksAreReadFromFilesAgain() throws ESException, IOException {
		final EObject a = shared("A"); //$NON-NLS-1$
		final EObject inside = create("inside"); //$NON-NLS-1$
		change(alice(), new Runnable() {
			public void run() {
				text(inside, " <in> & out|\n"); //$NON-NLS-1$
				map(inside).add(link, inside);
				map(inside).add(link, a);
				text(inside, ""); //$NON-NLS-1$
				map(a).add(child, inside);
				map(a).add(link, inside);
			}
		});
		final String expected = print(inside);
		assertEquals(" <in> & out|\n|link:inside|link:A|", expected); //$NON-NLS-1$
		alice().getProject().save();
		final ResourceSet files = new ResourceSetImpl();
		files.setResourceFactoryRegistry(new ResourceFactoryRegistry());
		files.setURIConverter(alice().getInternalProject().eResource().getResourceSet().getURIConverter());
		final Resource file = files.createResource(alice().getInternalProject().eResource().getURI());
		file.load(ModelUtil.getResourceLoadOptions());
		final Project read = (Project) file.getContents().get(0);
		assertEquals("child:inside|link:inside", print(read.getModelElements().get(0))); //$NON-NLS-1$
		assertEquals(expected, print((EObject) map(read.getModelElements().get(0)).getValue(0)));

		share();
		assertEquals(expected, print(bob(), his(inside)));

		// the deleted element is in the operation, which is a file
		delete(alice(), a);
		alice().getProject().revert();
		assertConverged();
	}

	/** Random edits by both, with every update checked: both end up the same, and reverting gives back the start. */
	@Test
	public void randomEditsConverge() throws ESException {
		final Random random = new Random(SEED);
		for (int i = 0; i < 4; i++) {
			shared("shared " + i); //$NON-NLS-1$
		}
		for (int round = 0; round < ROUNDS; round++) {
			final StringBuilder log = new StringBuilder("round " + round); //$NON-NLS-1$
			try {
				edit(bob(), random, log);
				final Project before = ModelUtil.clone(alice().getInternalProject());
				edit(alice(), random, log);
				if (random.nextInt(4) == 0) {
					alice().getProject().revert();
					assertFalse(alice().hasLocalChanges());
					assertSameProject("reverted", before, alice().getInternalProject()); //$NON-NLS-1$
					log.append("\n alice reverts"); //$NON-NLS-1$
					edit(alice(), random, log);
				}
				if (bob().hasLocalChanges()) {
					bob().commit();
				}
				log.append("\n alice updates"); //$NON-NLS-1$
				alice().update(random.nextBoolean() ? ConflictPolicy.MINE_WINS : ConflictPolicy.THEIRS_WIN);
				converge();
			} catch (final AssertionError | ESException | RuntimeException ex) {
				throw new AssertionError(ex + "\n" + log, ex); //$NON-NLS-1$
			}
		}
	}

	private void edit(final TestClient client, final Random random, final StringBuilder log) {
		for (int i = random.nextInt(5); i > 0; i--) {
			final List<EObject> all = new ArrayList<EObject>(client.getInternalProject().getAllModelElements());
			if (all.isEmpty()) {
				return;
			}
			final EObject element = all.get(random.nextInt(all.size()));
			final EObject other = all.get(random.nextInt(all.size()));
			final int size = map(element).size();
			final int kind = random.nextInt(11);
			final int index = random.nextInt(size + 1);
			final int second = size == 0 ? 0 : random.nextInt(size);
			log.append("\n " + client + " " + kind + " " + element.eGet(name) + " [" + print(client, element) + "] " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
				+ index + " " + second + " " + other.eGet(name)); //$NON-NLS-1$ //$NON-NLS-2$
			final long seed = random.nextLong();
			final Runnable edit = new Runnable() {
				public void run() {
					edit(client, element, other, kind, index, second, new Random(seed));
				}
			};
			if (random.nextInt(4) != 0) {
				change(client, edit);
				continue;
			}
			final Project before = ModelUtil.clone(client.getInternalProject());
			final CommandStack stack = execute(client, edit);
			if (stack.canUndo()) {
				log.append(" undo"); //$NON-NLS-1$
				stack.undo();
				assertSameProject("undone", before, client.getInternalProject()); //$NON-NLS-1$
				if (random.nextBoolean()) {
					log.append(" redo"); //$NON-NLS-1$
					stack.redo();
				}
			}
		}
	}

	// BEGIN COMPLEX CODE
	private void edit(TestClient client, EObject element, EObject other, int kind, int index, int second,
		Random random) {
		final FeatureMap map = map(element);
		switch (kind) {
		case 0:
			map.add(index, FeatureMapUtil.createTextEntry("t" + random.nextInt(3))); //$NON-NLS-1$
			break;
		case 1:
			map.add(index, emphasis, "e" + random.nextInt(3)); //$NON-NLS-1$
			break;
		case 2:
			map.add(index, random.nextBoolean() ? child : note, create("new " + created++)); //$NON-NLS-1$
			break;
		case 3:
			if (!links(element).contains(other)) {
				map.add(index, link, other);
			}
			break;
		case 4:
			if (!map.isEmpty()) {
				map.move(second, random.nextInt(map.size()));
			}
			break;
		case 5:
			if (!map.isEmpty() && !(map.getEStructuralFeature(second) == child
				|| map.getEStructuralFeature(second) == note)) {
				map.remove(second);
			}
			break;
		case 6:
			if (!EcoreUtil.isAncestor(other, element) && other.eContainer() != element) {
				map.add(index, random.nextBoolean() ? child : note, other);
			}
			break;
		case 7:
			if (client.getInternalProject().getAllModelElements().size() > 6) {
				EcoreUtil.delete(element, true);
			}
			break;
		case 8:
			if (element.eContainer() != client.getInternalProject()) {
				client.getInternalProject().getModelElements().add(element);
			}
			break;
		case 9:
			if (links(element).isEmpty()) {
				map.add(index, emphasis, "undone"); //$NON-NLS-1$
			} else {
				links(element).clear();
			}
			break;
		default:
			element.eSet(name, "name " + created++); //$NON-NLS-1$
			break;
		}
	}
	// END COMPLEX CODE

	private EObject shared(final String elementName) throws ESException {
		final EObject element = alice().edit(new Callable<EObject>() {
			public EObject call() {
				final EObject result = create(elementName);
				alice().getInternalProject().getModelElements().add(result);
				return result;
			}
		});
		share();
		return element;
	}

	private void share() throws ESException {
		alice().commit();
		bob().update();
		assertConverged();
	}

	private void converge() throws ESException {
		if (alice().hasLocalChanges()) {
			alice().commit();
		}
		bob().update();
		assertConverged();
	}

	private EObject his(EObject element) {
		return bob().find(element, alice());
	}

	private static void change(TestClient client, final Runnable change) {
		client.edit(new Callable<Void>() {
			public Void call() {
				change.run();
				return null;
			}
		});
	}

	/** Makes a change as one command that can be undone; no earlier one can. */
	private static CommandStack execute(TestClient client, final Runnable change) {
		final CommandStack stack = ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack();
		stack.flush();
		stack.execute(new ChangeCommand(client.getInternalProject()) {
			@Override
			protected void doExecute() {
				change.run();
			}
		});
		return stack;
	}

	private static void assertSameProject(String message, Project expected, Project actual) {
		if (!ModelUtil.areEqual(expected, actual)) {
			assertEquals(message, print(expected), print(actual));
			fail(message + ": the elements print the same but differ"); //$NON-NLS-1$
		}
	}

	private static String print(Project project) {
		final Set<String> elements = new TreeSet<String>();
		for (final EObject element : project.getAllModelElements()) {
			elements.add(project.getModelElementId(element).getId() + " " + element.eGet(name) + " [" + print(element) //$NON-NLS-1$ //$NON-NLS-2$
				+ "]"); //$NON-NLS-1$
		}
		return elements.toString().replace("], ", "]\n"); //$NON-NLS-1$ //$NON-NLS-2$
	}

	private static void delete(TestClient client, final EObject element) {
		change(client, new Runnable() {
			public void run() {
				EcoreUtil.delete(element, true);
			}
		});
	}

	private static EObject create(String elementName) {
		final EObject element = EcoreUtil.create(paragraph);
		element.eSet(name, elementName);
		return element;
	}

	private static FeatureMap map(EObject element) {
		return (FeatureMap) element.eGet(content);
	}

	@SuppressWarnings("unchecked")
	private static EList<EObject> links(EObject element) {
		return (EList<EObject>) element.eGet(link);
	}

	private static void text(EObject element, String text) {
		FeatureMapUtil.addText(map(element), text);
	}

	private static String print(TestClient client, EObject element) {
		assertSame(client.getInternalProject(), ModelUtil.getProject(element));
		return print(element);
	}

	private static String print(EObject element) {
		final StringBuilder result = new StringBuilder();
		for (final FeatureMap.Entry entry : map(element)) {
			result.append(result.length() == 0 ? "" : "|"); //$NON-NLS-1$ //$NON-NLS-2$
			if (entry.getEStructuralFeature() != XMLTypePackage.Literals.XML_TYPE_DOCUMENT_ROOT__TEXT) {
				result.append(entry.getEStructuralFeature().getName()).append(':');
			}
			result.append(entry.getValue() instanceof EObject ? ((EObject) entry.getValue()).eGet(name)
				: entry.getValue());
		}
		return result.toString();
	}

}
