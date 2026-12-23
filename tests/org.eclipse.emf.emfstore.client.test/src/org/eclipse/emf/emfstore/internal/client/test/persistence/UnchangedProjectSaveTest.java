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
package org.eclipse.emf.emfstore.internal.client.test.persistence;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.Callable;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.xmi.XMLHelper;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.ecore.xmi.impl.XMIHelperImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTest;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.common.EMFStoreResource;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * A save writes the project's file only if the project changed since the file was written, and writes it faster but
 * no differently than EMF does.
 */
public class UnchangedProjectSaveTest extends ESTest {

	// long ago, so that any write shows
	private static final long OLD = 1000000000000L;

	private TestElement element;
	private TestElement other;

	@Before
	public void savedProject() {
		element = Create.testElement();
		other = Create.testElement();
		Add.toProject(getLocalProject(), element);
		Add.toProject(getLocalProject(), other);
		space().save();
		assertTrue(file().setLastModified(OLD));
	}

	@After
	public void noStepListener() {
		AtomicFileGroup.setStepListener(null);
	}

	@Test
	public void anUnchangedProjectIsNotWrittenAgain() {
		space().save();
		assertEquals(OLD, file().lastModified());
	}

	@Test
	public void aChangedAttributeIsWritten() throws IOException {
		change(new Runnable() {
			public void run() {
				element.setName("changed"); //$NON-NLS-1$
			}
		});
		assertSaveWrites();
	}

	@Test
	public void aChangedReferenceIsWritten() throws IOException {
		change(new Runnable() {
			public void run() {
				element.getReferences().add(other);
			}
		});
		assertSaveWrites();
	}

	@Test
	public void addedAndRemovedElementsAreWritten() throws IOException {
		change(new Runnable() {
			public void run() {
				element.getContainedElements().add(Create.testElement());
			}
		});
		assertSaveWrites();
		change(new Runnable() {
			public void run() {
				getProject().deleteModelElement(other);
			}
		});
		assertSaveWrites();
	}

	@Test
	public void aChangeWhileNothingIsRecordedIsWritten() throws IOException {
		space().stopChangeRecording();
		try {
			change(new Runnable() {
				public void run() {
					element.setName("not recorded"); //$NON-NLS-1$
				}
			});
		} finally {
			space().startChangeRecording();
		}
		assertSaveWrites();
	}

	@Test
	public void aMissingFileIsWritten() {
		assertTrue(file().delete());
		space().save();
		assertTrue(file().isFile());
	}

	@Test
	public void aSaveThatFailedIsTriedAgain() throws IOException {
		change(new Runnable() {
			public void run() {
				element.setName("changed"); //$NON-NLS-1$
			}
		});
		AtomicFileGroup.setStepListener(new Runnable() {
			public void run() {
				throw new IllegalStateException("stopped"); //$NON-NLS-1$
			}
		});
		try {
			space().save();
		} catch (final IllegalStateException ex) {
			assertEquals("stopped", ex.getMessage()); //$NON-NLS-1$
		}
		AtomicFileGroup.setStepListener(null);
		assertTrue(file().setLastModified(OLD));
		assertSaveWrites();
	}

	@Test
	public void theModificationCountMovesWithEveryChange() {
		final IdEObjectCollectionImpl project = (IdEObjectCollectionImpl) getProject();
		assertTrue(project.isModificationCounted());
		final long before = project.getModificationCount();
		change(new Runnable() {
			public void run() {
				element.setName("changed"); //$NON-NLS-1$
			}
		});
		assertNotEquals(before, project.getModificationCount());
	}

	@Test
	public void referencesAreWrittenAsEMFWritesThem() throws IOException {
		final URI uri = URI.createFileURI(new File("references.xmi").getAbsolutePath()); //$NON-NLS-1$
		final URI outside = URI.createFileURI(new File("outside.xmi").getAbsolutePath()); //$NON-NLS-1$
		assertEquals(write(new XMIResourceImpl(uri) {
			@Override
			protected XMLHelper createXMLHelper() {
				return new XMIHelperImpl(this);
			}
		}, new XMIResourceImpl(outside), false), write(new EMFStoreResource(uri), new XMIResourceImpl(outside), false));
		assertEquals(write(new XMIResourceImpl(uri), new XMIResourceImpl(outside), true),
			write(new EMFStoreResource(uri), new XMIResourceImpl(outside), true));
	}

	private static String write(XMLResource resource, XMLResource outside, boolean withIds) throws IOException {
		final TestElement first = Create.testElement();
		first.setName("first"); //$NON-NLS-1$
		final TestElement second = Create.testElement();
		final TestElement child = Create.testElement();
		final TestElement elsewhere = Create.testElement();
		resource.getContents().add(first);
		resource.getContents().add(second);
		outside.getContents().add(elsewhere);
		second.getContainedElements().add(child);
		first.getReferences().add(child);
		first.getReferences().add(second);
		first.getReferences().add(elsewhere);
		first.setReference(second);
		child.setReference(elsewhere);
		if (withIds) {
			resource.setID(first, "_id 1"); //$NON-NLS-1$
			resource.setID(second, "_id/ä%2"); //$NON-NLS-1$
			resource.setID(child, "_id#3?"); //$NON-NLS-1$
		}
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		resource.save(out, ModelUtil.getResourceSaveOptions());
		return out.toString("UTF-8"); //$NON-NLS-1$
	}

	private void assertSaveWrites() throws IOException {
		space().save();
		assertNotEquals(OLD, file().lastModified());
		assertTrue(file().setLastModified(OLD));
		// and only once
		space().save();
		assertEquals(OLD, file().lastModified());
	}

	private void change(final Runnable runnable) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() throws Exception {
				runnable.run();
				return null;
			}
		});
	}

	private ProjectSpaceBase space() {
		return (ProjectSpaceBase) getProjectSpace();
	}

	private File file() {
		return new File(getProject().eResource().getResourceSet().getURIConverter()
			.normalize(getProject().eResource().getURI()).toFileString());
	}
}
