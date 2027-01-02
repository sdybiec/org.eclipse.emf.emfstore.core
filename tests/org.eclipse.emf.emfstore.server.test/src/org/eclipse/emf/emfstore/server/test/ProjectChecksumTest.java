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
package org.eclipse.emf.emfstore.server.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Random;
import java.util.TimeZone;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.emfstore.internal.common.EMFStoreResource;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;
import org.junit.After;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;

/**
 * A project's checksum is computed without copying the project, and has the same value as that of a copy. With the
 * check set to fail, computing one compares the two.
 */
public class ProjectChecksumTest {

	private String previousMode;
	private Project project;

	@Before
	public void compareWithCopy() {
		previousMode = System.getProperty(ModelUtil.VERIFY_CHECKSUM_PROPERTY);
		System.setProperty(ModelUtil.VERIFY_CHECKSUM_PROPERTY, "fail"); //$NON-NLS-1$
		project = ModelFactory.eINSTANCE.createProject();
		project.initMapping();
	}

	@After
	public void restoreMode() {
		if (previousMode == null) {
			System.clearProperty(ModelUtil.VERIFY_CHECKSUM_PROPERTY);
		} else {
			System.setProperty(ModelUtil.VERIFY_CHECKSUM_PROPERTY, previousMode);
		}
	}

	@Test
	public void anEmptyProject() throws SerializationException {
		assertComputedDirectly();
	}

	@Test
	public void randomModels() throws SerializationException {
		for (long seed = 0; seed < 200; seed++) {
			newProject();
			fill(new Random(seed));
			assertComputedDirectly();
		}
	}

	@Test
	public void aProjectInAResource() throws SerializationException {
		fill(new Random(1));
		final long detached = ModelUtil.computeChecksum(project);
		new EMFStoreResource(URI.createURI("some/project.xmi")).getContents().add(project); //$NON-NLS-1$
		assertEquals(detached, assertComputedDirectly());
	}

	@Test
	public void aProjectInAContainer() throws SerializationException {
		fill(new Random(2));
		final long alone = ModelUtil.computeChecksum(project);
		final EReference content = EcoreFactory.eINSTANCE.createEReference();
		content.setName("content"); //$NON-NLS-1$
		content.setEType(EcorePackage.Literals.EOBJECT);
		content.setContainment(true);
		final EObject container = EcoreUtil.create(eClass(content));
		container.eSet(content, project);
		assertEquals(alone, assertComputedDirectly());
		new EMFStoreResource(URI.createURI("some/container.xmi")).getContents().add(container); //$NON-NLS-1$
		assertEquals(alone, assertComputedDirectly());
		new EMFStoreResource(URI.createURI("some/project.xmi")).getContents().add(project); //$NON-NLS-1$
		assertEquals(alone, assertComputedDirectly());
	}

	@Test
	public void datesAreWrittenInTheGivenTimeZone() throws SerializationException {
		final EAttribute start = EcoreFactory.eINSTANCE.createEAttribute();
		start.setName("start"); //$NON-NLS-1$
		start.setEType(EcorePackage.Literals.EDATE);
		final EObject element = EcoreUtil.create(eClass(start));
		project.addModelElement(element);
		final TimeZone here = TimeZone.getDefault();
		final TimeZone there = TimeZone.getTimeZone("Pacific/Kiritimati"); //$NON-NLS-1$
		assertEquals("no date", ModelUtil.computeChecksum(project), ModelUtil.computeChecksum(project, there)); //$NON-NLS-1$
		// one in summer and one in winter
		for (final long time : new long[] { 1436954524404L, 1421229724007L }) {
			element.eSet(start, new Date(time));
			final long own = assertComputedDirectly();
			assertEquals(own, ModelUtil.computeChecksum(project, here));
			assertEquals(own, ModelUtil.computeChecksum(project, null));
			assertNotEquals(own, ModelUtil.computeChecksum(project, there));
			assertEquals("the time zone is used for one checksum", own, ModelUtil.computeChecksum(project)); //$NON-NLS-1$
		}
	}

	@Test
	public void maps() throws SerializationException {
		final TestElement element = element("maps"); //$NON-NLS-1$
		final TestElement key = element("key"); //$NON-NLS-1$
		final TestElement value = element("value"); //$NON-NLS-1$
		project.addModelElement(value);
		project.addModelElement(key);
		project.addModelElement(element);
		element.getStringToStringMap().put("a", "b"); //$NON-NLS-1$ //$NON-NLS-2$
		element.getElementMap().put(key, value);
		element.getElementToStringMap().put(key, "text"); //$NON-NLS-1$
		element.getStringToElementMap().put("text", value); //$NON-NLS-1$
		assertComputedDirectly();
	}

	@Test
	public void elementsContainedInAFeatureMapAreComputedDirectly() throws SerializationException {
		final TestElement element = element("feature maps"); //$NON-NLS-1$
		for (int i = 0; i < 3; i++) {
			element.getFeatureMapEntries().add(FeatureMapUtil.createEntry(
				TestmodelPackage.Literals.TEST_ELEMENT__FEATURE_MAP_REFERENCES1, element("first " + i))); //$NON-NLS-1$
			element.getFeatureMapEntries().add(FeatureMapUtil.createEntry(
				TestmodelPackage.Literals.TEST_ELEMENT__FEATURE_MAP_REFERENCES2, element("second " + i))); //$NON-NLS-1$
		}
		project.addModelElement(element);
		assertComputedDirectly();
	}

	@Test
	public void theOrderOfTopLevelElementsDoesNotCount() throws SerializationException {
		for (int i = 0; i < 10; i++) {
			project.addModelElement(element("element " + i)); //$NON-NLS-1$
		}
		final long before = assertComputedDirectly();
		project.getModelElements().move(0, 9);
		assertEquals(before, assertComputedDirectly());
	}

	@Test
	public void everyChangeCounts() throws SerializationException {
		final TestElement first = element("first"); //$NON-NLS-1$
		final TestElement second = element("second"); //$NON-NLS-1$
		project.addModelElement(first);
		project.addModelElement(second);
		final long before = assertComputedDirectly();
		first.setReference(second);
		final long referring = assertComputedDirectly();
		assertNotEquals(before, referring);
		first.setReference(first);
		assertNotEquals(referring, assertComputedDirectly());
	}

	@Test
	public void aReferenceOutOfTheProjectTakesACopy() throws SerializationException {
		final TestElement outside = element("outside"); //$NON-NLS-1$
		new EMFStoreResource(URI.createURI("other.xmi")).getContents().add(outside); //$NON-NLS-1$
		final TestElement element = element("inside"); //$NON-NLS-1$
		project.addModelElement(element);
		project.eSetDeliver(false);
		element.eSetDeliver(false);
		element.setReference(outside);
		assertComputedWithCopy();
	}

	@Test
	public void aProxyTakesACopy() throws SerializationException {
		final TestElement proxy = TestmodelFactory.eINSTANCE.createTestElement();
		((InternalEObject) proxy).eSetProxyURI(URI.createURI("nowhere.xmi#id")); //$NON-NLS-1$
		final TestElement element = element("inside"); //$NON-NLS-1$
		project.addModelElement(element);
		element.eSetDeliver(false);
		element.setReference(proxy);
		assertComputedWithCopy();
	}

	@Test
	public void aStoredFeatureThatIsNotCopiedTakesACopy() throws SerializationException {
		final EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
		attribute.setName("derived"); //$NON-NLS-1$
		attribute.setEType(EcorePackage.Literals.ESTRING);
		attribute.setDerived(true);
		final EObject element = EcoreUtil.create(eClass(attribute));
		element.eSet(attribute, "value"); //$NON-NLS-1$
		project.addModelElement(element);
		assertComputedWithCopy();
	}

	private static EClass eClass(EStructuralFeature feature) {
		final EPackage ePackage = EcoreFactory.eINSTANCE.createEPackage();
		ePackage.setName("p"); //$NON-NLS-1$
		ePackage.setNsPrefix("p"); //$NON-NLS-1$
		ePackage.setNsURI("http://project-checksum-test"); //$NON-NLS-1$
		final EClass eClass = EcoreFactory.eINSTANCE.createEClass();
		eClass.setName("C"); //$NON-NLS-1$
		eClass.getEStructuralFeatures().add(feature);
		ePackage.getEClassifiers().add(eClass);
		return eClass;
	}

	/**
	 * EMF loads a two-way list in another order than it was saved in, if the element is in its own list and one from before
	 * it in the file is, too. The project's checksum then differs from the server's.
	 */
	@Ignore("EMF changes the order when it loads the file")
	@Test
	public void aListThatHoldsItsOwnerIsLoadedInOrder() throws Exception {
		newProject();
		final TestElement one = element("one"); //$NON-NLS-1$
		final TestElement two = element("two"); //$NON-NLS-1$
		project.addModelElement(one);
		project.addModelElement(two);
		two.getNonContained_MToN().add(one);
		two.getNonContained_MToN().add(two);
		final java.io.File file = java.io.File.createTempFile("project", ".xmi"); //$NON-NLS-1$ //$NON-NLS-2$
		try {
			final org.eclipse.emf.common.util.URI uri = org.eclipse.emf.common.util.URI
				.createFileURI(file.getAbsolutePath());
			final long checksum = ModelUtil.computeChecksum(project);
			ModelUtil.saveEObjectToResource(ModelUtil.clone(project), uri);
			assertEquals(checksum, ModelUtil.computeChecksum(ModelUtil.loadEObjectFromResource(
				org.eclipse.emf.emfstore.internal.common.model.ModelPackage.eINSTANCE.getProject(), uri, false)));
		} finally {
			file.delete();
		}
	}

	private long assertComputedDirectly() throws SerializationException {
		final long copies = ModelUtil.getChecksumCopyCount();
		final long checksum = ModelUtil.computeChecksum(project);
		assertEquals("copies made", copies, ModelUtil.getChecksumCopyCount()); //$NON-NLS-1$
		return checksum;
	}

	private void assertComputedWithCopy() throws SerializationException {
		final long copies = ModelUtil.getChecksumCopyCount();
		ModelUtil.computeChecksum(project);
		assertEquals("copies made", copies + 1, ModelUtil.getChecksumCopyCount()); //$NON-NLS-1$
	}

	private void newProject() {
		project = ModelFactory.eINSTANCE.createProject();
		project.initMapping();
	}

	private void fill(Random random) {
		final List<TestElement> all = new ArrayList<TestElement>();
		final int size = 1 + random.nextInt(30);
		for (int i = 0; i < size; i++) {
			final TestElement element = element(text(random));
			final TestElement parent = all.isEmpty() ? null : all.get(random.nextInt(all.size()));
			final int place = parent == null ? 0 : random.nextInt(4);
			if (place == 1) {
				parent.getContainedElements().add(element);
			} else if (place == 2 && parent.getContainedElement() == null) {
				parent.setContainedElement(element);
			} else {
				project.addModelElement(element);
			}
			all.add(element);
		}
		for (final TestElement element : all) {
			for (int i = random.nextInt(4); i > 0; i--) {
				element.getReferences().add(all.get(random.nextInt(size)));
				element.getStrings().add(text(random));
			}
			if (random.nextBoolean()) {
				element.setReference(all.get(random.nextInt(size)));
			}
			if (random.nextBoolean()) {
				element.setOtherReference(all.get(random.nextInt(size)));
			}
			if (random.nextBoolean()) {
				element.setDescription(text(random));
			}
		}
	}

	private static String text(Random random) {
		final String characters = "ab \t\n<>&\"'#%\u00e4\u20ac"; //$NON-NLS-1$
		final StringBuilder text = new StringBuilder();
		for (int i = random.nextInt(8); i > 0; i--) {
			text.append(characters.charAt(random.nextInt(characters.length())));
		}
		return text.toString();
	}

	private static TestElement element(String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(name);
		return element;
	}
}
