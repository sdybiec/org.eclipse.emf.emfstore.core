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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.impl.ModelElementIdAdapter;
import org.eclipse.emf.emfstore.internal.common.model.impl.ProjectImpl;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.Test;

/**
 * Tests that a model element holds the id its project's id maps give it.
 */
public class ModelElementIdAdapterTest {

	private static TestElement element(String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(name);
		return element;
	}

	private static Project projectWithTree() {
		final Project project = ModelFactory.eINSTANCE.createProject();
		final TestElement parent = element("parent"); //$NON-NLS-1$
		parent.getContainedElements().add(element("child")); //$NON-NLS-1$
		project.addModelElement(parent);
		// a project that is not loaded from a resource builds its id maps on first use
		project.getAllModelElements();
		return project;
	}

	private static void assertHeldIdsMatch(Project project) {
		for (final EObject element : project.getAllModelElements()) {
			final ModelElementId id = project.getModelElementId(element);
			assertEquals(id.getId(), ModelElementIdAdapter.getId(element));
			assertSame(element, project.getModelElement(id));
		}
	}

	@Test
	public void addedElementsHoldTheirIds() {
		final Project project = projectWithTree();
		assertEquals(2, project.getAllModelElements().size());
		assertHeldIdsMatch(project);
	}

	@Test
	public void aRemovedElementKeepsItsId() {
		final Project project = projectWithTree();
		final TestElement parent = (TestElement) project.getModelElements().get(0);
		final TestElement child = parent.getContainedElements().get(0);
		final String id = project.getModelElementId(child).getId();

		parent.getContainedElements().remove(child);

		assertFalse(project.contains(child));
		assertEquals(id, ModelElementIdAdapter.getId(child));
	}

	@Test
	public void aPlainCopyHasNoId() {
		final Project project = projectWithTree();
		final EObject parent = project.getModelElements().get(0);
		assertNull(ModelElementIdAdapter.getId(EcoreUtil.copy(parent)));
	}

	@Test
	public void aCopiedProjectsElementsHoldTheCopiedIds() {
		final Project project = projectWithTree();
		final Project copy = ((ProjectImpl) project).copy();
		assertHeldIdsMatch(copy);
		assertHeldIdsMatch(project);
		final EObject original = project.getModelElements().get(0);
		final EObject copied = copy.getModelElements().get(0);
		assertEquals(ModelElementIdAdapter.getId(original), ModelElementIdAdapter.getId(copied));
	}

	@Test
	public void holdingAnIdSendsNoNotification() {
		final TestElement element = element("watched"); //$NON-NLS-1$
		final List<Notification> seen = new ArrayList<Notification>();
		element.eAdapters().add(new AdapterImpl() {
			@Override
			public void notifyChanged(Notification msg) {
				seen.add(msg);
			}
		});
		ModelElementIdAdapter.setId(element, "a"); //$NON-NLS-1$
		ModelElementIdAdapter.setId(element, "b"); //$NON-NLS-1$
		ModelElementIdAdapter.setId(element, null);
		assertTrue(seen.isEmpty());
		assertNull(ModelElementIdAdapter.getId(element));
	}

	@Test
	public void aDisagreementIsReported() {
		final TestElement element = element("held"); //$NON-NLS-1$
		ModelElementIdAdapter.setId(element, "held-id"); //$NON-NLS-1$
		final String previous = System.getProperty(ModelElementIdAdapter.VERIFY_PROPERTY);
		try {
			System.setProperty(ModelElementIdAdapter.VERIFY_PROPERTY, "fail"); //$NON-NLS-1$
			assertTrue(ModelElementIdAdapter.verify(element, "held-id")); //$NON-NLS-1$
			try {
				ModelElementIdAdapter.verify(element, "other-id"); //$NON-NLS-1$
				fail("a disagreement should fail"); //$NON-NLS-1$
			} catch (final IllegalStateException expected) {
				assertTrue(expected.getMessage().contains("other-id")); //$NON-NLS-1$
			}
			System.setProperty(ModelElementIdAdapter.VERIFY_PROPERTY, "log"); //$NON-NLS-1$
			final long before = ModelElementIdAdapter.getMismatchCount();
			assertFalse(ModelElementIdAdapter.verify(element, "other-id")); //$NON-NLS-1$
			assertEquals(before + 1, ModelElementIdAdapter.getMismatchCount());
		} finally {
			if (previous == null) {
				System.clearProperty(ModelElementIdAdapter.VERIFY_PROPERTY);
			} else {
				System.setProperty(ModelElementIdAdapter.VERIFY_PROPERTY, previous);
			}
		}
	}

	@Test
	public void aMatchingCacheIsLeftAlone() {
		final Project project = projectWithTree();
		assertTrue(((ProjectImpl) project).checkIdCache().isEmpty());
		assertHeldIdsMatch(project);
	}

	@Test
	public void aCorruptedCacheIsRebuiltFromTheIdsTheElementsHold() {
		final Project project = projectWithTree();
		final TestElement parent = (TestElement) project.getModelElements().get(0);
		final TestElement child = parent.getContainedElements().get(0);
		final String parentId = project.getModelElementId(parent).getId();
		final String childId = project.getModelElementId(child).getId();
		final TestElement stray = element("stray"); //$NON-NLS-1$

		// corrupt both maps the way past bugs did: a stray element takes the child's id, and the parent is lost
		project.getIdToEObjectMapping().put(childId, stray);
		project.getEObjectToIdMapping().put(stray, childId);
		project.getEObjectToIdMapping().remove(parent);
		project.getIdToEObjectMapping().remove(parentId);

		final String previous = System.getProperty(ModelElementIdAdapter.VERIFY_PROPERTY);
		try {
			System.setProperty(ModelElementIdAdapter.VERIFY_PROPERTY, "log"); //$NON-NLS-1$
			final long before = ModelElementIdAdapter.getMismatchCount();
			assertFalse(((ProjectImpl) project).checkIdCache().isEmpty());
			assertEquals(before + 1, ModelElementIdAdapter.getMismatchCount());
		} finally {
			if (previous == null) {
				System.clearProperty(ModelElementIdAdapter.VERIFY_PROPERTY);
			} else {
				System.setProperty(ModelElementIdAdapter.VERIFY_PROPERTY, previous);
			}
		}

		assertEquals(2, project.getEObjectToIdMapping().size());
		assertEquals(2, project.getIdToEObjectMapping().size());
		assertFalse(project.contains(stray));
		assertEquals(parentId, project.getModelElementId(parent).getId());
		assertSame(child, project.getModelElement(project.getModelElementId(child)));
		assertEquals(childId, project.getModelElementId(child).getId());
		assertTrue(((ProjectImpl) project).checkIdCache().isEmpty());
	}

	@Test
	public void theCheckIsSkippedWhenVerifyingIsOff() {
		final Project project = projectWithTree();
		final EObject parent = project.getModelElements().get(0);
		project.getEObjectToIdMapping().remove(parent);
		final String previous = System.getProperty(ModelElementIdAdapter.VERIFY_PROPERTY);
		try {
			System.setProperty(ModelElementIdAdapter.VERIFY_PROPERTY, "off"); //$NON-NLS-1$
			assertTrue(((ProjectImpl) project).checkIdCache().isEmpty());
			assertFalse(project.getEObjectToIdMapping().containsKey(parent));
		} finally {
			if (previous == null) {
				System.clearProperty(ModelElementIdAdapter.VERIFY_PROPERTY);
			} else {
				System.setProperty(ModelElementIdAdapter.VERIFY_PROPERTY, previous);
			}
		}
	}

	@Test
	public void anElementPutBackInTheSameCommandGetsItsIdAgain() {
		final Project project = projectWithTree();
		final TestElement parent = (TestElement) project.getModelElements().get(0);
		final TestElement child = parent.getContainedElements().get(0);
		final String id = project.getModelElementId(child).getId();

		parent.getContainedElements().remove(child);
		assertEquals(id, ((ProjectImpl) project).getDeletedModelElementId(child).getId());
		parent.getContainedElements().add(child);

		assertEquals(id, project.getModelElementId(child).getId());
		assertTrue(((ProjectImpl) project).getAllocatedIdToEObjectMapping().isEmpty());
	}

	@Test
	public void afterTheCommandAnElementPutBackGetsANewIdUnlessAnUndoPutsItBack() {
		final Project project = projectWithTree();
		final TestElement parent = (TestElement) project.getModelElements().get(0);
		final TestElement child = parent.getContainedElements().get(0);
		final String id = project.getModelElementId(child).getId();

		parent.getContainedElements().remove(child);
		((ProjectImpl) project).clearAllocatedCaches();
		assertTrue(((ProjectImpl) project).getAllocatedEObjectToIdMapping().isEmpty());
		IdEObjectCollectionImpl.beginRestoring();
		try {
			parent.getContainedElements().add(child);
		} finally {
			IdEObjectCollectionImpl.endRestoring();
		}
		assertEquals(id, project.getModelElementId(child).getId());

		parent.getContainedElements().remove(child);
		((ProjectImpl) project).clearAllocatedCaches();
		parent.getContainedElements().add(child);
		assertFalse(id.equals(project.getModelElementId(child).getId()));
		assertHeldIdsMatch(project);
	}
}
