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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.internal.common.EMFStoreResource;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.ProjectImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.Before;
import org.junit.Test;

/**
 * A project's resource uses the ids of the project instead of keeping them again.
 */
public class SharedResourceIdsTest {

	private Project project;
	private EMFStoreResource resource;
	private TestElement parent;
	private TestElement child;

	/**
	 * Puts a project with two elements into a resource.
	 */
	@Before
	public void setUp() {
		project = ModelFactory.eINSTANCE.createProject();
		parent = Create.testElement();
		child = Create.testElement();
		parent.getContainedElements().add(child);
		project.addModelElement(parent);
		project.getAllModelElements();
		resource = new EMFStoreResource(URI.createURI("test:/project")); //$NON-NLS-1$
		resource.getContents().add(project);
		((ProjectImpl) project).shareIdsWith(resource);
	}

	private String idOf(EObject element) {
		final ModelElementId id = project.getModelElementId(element);
		return id == null ? null : id.getId();
	}

	private void assertShared(EObject element) {
		assertEquals(idOf(element), resource.getID(element));
		assertSame(element, resource.getEObject(idOf(element)));
		assertEquals(idOf(element), resource.getURIFragment(element));
	}

	/**
	 * The resource knows elements that were added, and forgets those that were removed, without being told.
	 */
	@Test
	public void followsTheProject() {
		assertShared(parent);
		assertShared(child);
		final TestElement added = Create.testElement();
		parent.getContainedElements().add(added);
		assertShared(added);
		assertEquals(3, resource.getEObjectToIDMap().size());
		assertEquals(3, resource.getIDToEObjectMap().size());

		final String id = idOf(child);
		project.deleteModelElement(child);
		assertNull(resource.getID(child));
		assertNull(resource.getIDToEObjectMap().get(id));
		assertEquals(2, resource.getEObjectToIDMap().size());
		assertShared(parent);
	}

	/**
	 * Setting an id on the resource doesn't change the project, and works for elements that aren't in it.
	 */
	@Test
	public void theProjectDecidesAboutItsElements() {
		final String id = idOf(parent);
		resource.setID(parent, "other"); //$NON-NLS-1$
		assertEquals(id, idOf(parent));
		assertShared(parent);
		resource.setID(parent, null);
		assertShared(parent);

		final TestElement foreign = Create.testElement();
		resource.setID(foreign, "foreign"); //$NON-NLS-1$
		assertEquals("foreign", resource.getID(foreign)); //$NON-NLS-1$
		assertSame(foreign, resource.getIDToEObjectMap().get("foreign")); //$NON-NLS-1$
		assertNull(idOf(foreign));
		resource.setID(foreign, null);
		assertNull(resource.getID(foreign));
		assertNull(resource.getIDToEObjectMap().get("foreign")); //$NON-NLS-1$
	}

	/**
	 * A resource that the project has left forgets its ids, and the new one knows them.
	 */
	@Test
	public void forgetsAProjectThatMoved() {
		final EMFStoreResource next = new EMFStoreResource(URI.createURI("test:/next")); //$NON-NLS-1$
		next.getContents().add(project);
		((ProjectImpl) project).shareIdsWith(next);
		assertNull(resource.getID(child));
		assertEquals(0, resource.getEObjectToIDMap().size());
		assertEquals(0, resource.getIDToEObjectMap().size());
		assertEquals(idOf(child), next.getID(child));
		resource.getContents().add(project);
		assertShared(child);
	}

	/**
	 * A project keeps its ids when it is saved and loaded again, and when its own map is built anew.
	 *
	 * @throws Exception if saving or loading fails
	 */
	@Test
	public void idsSurvive() throws Exception {
		final String id = idOf(child);
		((ProjectImpl) project).dispose();
		assertEquals(id, resource.getID(child));
		project.getAllModelElements();
		assertShared(child);
		assertEquals(id, idOf(child));

		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		resource.save(out, ModelUtil.getResourceSaveOptions());
		final EMFStoreResource loaded = new EMFStoreResource(URI.createURI("test:/loaded")); //$NON-NLS-1$
		loaded.load(new ByteArrayInputStream(out.toByteArray()), new HashMap<Object, Object>());
		final Project copy = (Project) loaded.getContents().get(0);
		copy.getAllModelElements();
		final EObject loadedChild = copy.getModelElements().get(0).eContents().get(0);
		assertEquals(id, copy.getModelElementId(loadedChild).getId());
		assertEquals(id, loaded.getID(loadedChild));
		assertSame(loadedChild, loaded.getEObject(id));
		assertEquals(2, loaded.getEObjectToIDMap().size());
		assertEquals(ModelUtil.computeChecksum(project), ModelUtil.computeChecksum(copy));

		loaded.unload();
		assertEquals(0, loaded.getEObjectToIDMap().size());
		assertNull(loaded.getID(loadedChild));
		EcoreUtil.resolveAll(resource);
		assertShared(child);
	}
}
