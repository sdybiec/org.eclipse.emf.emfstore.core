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
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.storage.ServerXMIResourceSetProvider;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;
import org.eclipse.emf.emfstore.server.ESServerURIUtil;
import org.junit.Test;

/**
 * How the server finds a file among those it has loaded.
 */
public class ServerResourceSetTest {

	private static final int PROJECTS = 2000;

	private int normalized;

	private ResourceSet createResourceSet() {
		final ResourceSet result = new ServerXMIResourceSetProvider().getResourceSet();
		result.setURIConverter(new XMIServerURIConverter() {
			@Override
			public URI normalize(URI uri) {
				normalized++;
				return super.normalize(uri);
			}
		});
		return result;
	}

	private static URI history(int number) {
		final ProjectId id = ModelFactory.eINSTANCE.createProjectId();
		id.setId("project" + number); //$NON-NLS-1$
		return ESServerURIUtil.createProjectHistoryURI(id);
	}

	/**
	 * Finding a file, or that it isn't loaded yet, takes as long with many projects as with a few.
	 */
	@Test
	public void lookupDoesNotDependOnTheNumberOfProjects() {
		final ResourceSet resources = createResourceSet();
		for (int i = 0; i < PROJECTS; i++) {
			assertNull(resources.getResource(history(i), false));
			final Resource created = resources.createResource(history(i));
			assertSame(created, resources.getResource(history(i), false));
		}
		assertEquals(PROJECTS, resources.getResources().size());
		assertTrue(normalized + " for " + PROJECTS, normalized <= 5 * PROJECTS); //$NON-NLS-1$
	}

	/**
	 * A file that was dropped, as the trash does with a project, isn't found again, and one that replaces it is.
	 */
	@Test
	public void aDroppedFileIsNotFound() {
		final ResourceSet resources = createResourceSet();
		final Resource first = resources.createResource(history(1));
		assertSame(first, resources.getResource(history(1), false));
		resources.getResources().remove(first);
		assertNull(resources.getResource(history(1), false));
		final Resource second = resources.createResource(history(1));
		assertNotSame(first, second);
		assertSame(second, resources.getResource(history(1), false));
	}
}
