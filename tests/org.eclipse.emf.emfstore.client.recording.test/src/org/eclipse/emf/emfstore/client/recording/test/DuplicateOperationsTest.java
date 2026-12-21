/*******************************************************************************
 * Copyright (c) 2011-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Edgar Mueller - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.client.recording.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTest;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.util.ESVoidCallable;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.Usersession;
import org.eclipse.emf.emfstore.internal.client.model.controller.UpdateController;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESWorkspaceImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AttributeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.junit.Test;


/**
 * @author emueller
 *
 */
public class DuplicateOperationsTest extends ESTest {

	private static final String A = "A"; //$NON-NLS-1$
	private static final String B = "B"; //$NON-NLS-1$
	private static final String C = "C"; //$NON-NLS-1$
	private static final String TRUNK = "trunk"; //$NON-NLS-1$

	private UpdateController createDummyUpdateController() {
		final ProjectSpaceBase p = (ProjectSpaceBase) getProjectSpace();
		final Usersession u = org.eclipse.emf.emfstore.internal.client.model.ModelFactory.eINSTANCE.createUsersession();
		final ESWorkspaceImpl workspace = (ESWorkspaceImpl) ESWorkspaceProvider.INSTANCE.getWorkspace();
		RunESCommand.run(new Callable<Void>() {
			public Void call() throws Exception {
				workspace.toInternalAPI().getUsersessions().add(u);
				p.setUsersession(u);
				p.setBaseVersion(Versions.createPRIMARY(TRUNK, 0));
				return null;
			}
		});
		return new UpdateController(p, null,
			ESUpdateCallback.NOCALLBACK, new NullProgressMonitor());
	}

	private static AbstractOperation createOperation(String identifer) {
		final AttributeOperation dummyOp = OperationsFactory.eINSTANCE.createAttributeOperation();
		dummyOp.setIdentifier(identifer);
		return dummyOp;
	}

	private static ChangePackage createChangePackage(AbstractOperation... ops) {
		final ChangePackage changePackage = VersioningFactory.eINSTANCE
			.createChangePackage();
		changePackage.getOperations().addAll(Arrays.asList(ops));
		return changePackage;
	}

	@Test
	public void testConflictinggetLocalChangePackage() throws ESException {
		final UpdateController updateController = createDummyUpdateController();

		Add.toProject(getLocalProject(), Create.testElement());
		Add.toProject(getLocalProject(), Create.testElement());

		final AbstractChangePackage cp = VersioningFactory.eINSTANCE.createChangePackage();
		final ESCloseableIterable<AbstractOperation> operations = getProjectSpace().getLocalChangePackage()
			.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				// Add copies: adding the operation itself would move it out of the project's
				// in-memory change package, outside any transaction.
				cp.add(ModelUtil.clone(operation));
			}
		} finally {
			operations.close();
		}

		RunESCommand.run(new ESVoidCallable() {
			@Override
			public void run() {
				final boolean hasBeenRemoved = updateController
					.removeDuplicateOperations(cp, getProjectSpace().getLocalChangePackage());
				assertTrue(hasBeenRemoved);
			}
		});
		assertEquals(0, getProjectSpace().getLocalChangePackage().size());
	}

	@Test
	public void testConflictingChangePackageWithMoreOpsThanLocal() throws ESException {
		final UpdateController updateController = createDummyUpdateController();

		Add.toProject(getLocalProject(), Create.testElement("foo")); //$NON-NLS-1$
		Add.toProject(getLocalProject(), Create.testElement("bar")); //$NON-NLS-1$
		Add.toProject(getLocalProject(), Create.testElement("baz")); //$NON-NLS-1$

		final ChangePackage cp = VersioningFactory.eINSTANCE.createChangePackage();
		final ESCloseableIterable<AbstractOperation> operations = getProjectSpace().getLocalChangePackage()
			.operations();
		final Iterable<AbstractOperation> operationIterable = operations.iterable();
		// One iterator for both: a file-based iterable can be iterated only once, an in-memory one
		// starts again on each call, so separate lookups would pick different operations.
		final Iterator<AbstractOperation> operationIterator = operationIterable.iterator();
		final AbstractOperation firstOp = operationIterator.next();
		final AbstractOperation secondOp = operationIterator.next();
		cp.getOperations().add(ModelUtil.clone(firstOp));
		cp.getOperations().add(ModelUtil.clone(secondOp));
		operations.close();

		final List<ESChangePackage> incoming = new ArrayList<ESChangePackage>();
		incoming.add(cp.toAPI());

		RunESCommand.run(new ESVoidCallable() {
			@Override
			public void run() {
				final boolean hasBeenRemoved = updateController
					.removeDuplicateOperations(cp, getProjectSpace().getLocalChangePackage());
				assertTrue(hasBeenRemoved);
			}
		});
		assertEquals(1, getProjectSpace().getLocalChangePackage().size());
	}

	@Test
	public void testNonConflictinggetLocalChangePackage() throws ESException {
		final UpdateController updateController = createDummyUpdateController();
		final AbstractOperation a = createOperation(A);
		final AbstractOperation b = createOperation(B);
		final AbstractOperation c = createOperation(C);
		final ChangePackage cp = createChangePackage(a, b);
		final ChangePackage localCP = createChangePackage(c);
		final boolean hasBeenRemoved = updateController.removeDuplicateOperations(cp, localCP);
		assertFalse(hasBeenRemoved);
	}

	@Test
	public void testNoLocalChanges() throws ESException {
		final UpdateController updateController = createDummyUpdateController();
		final AbstractOperation a = createOperation(A);
		final AbstractOperation b = createOperation(B);
		final ChangePackage cp = createChangePackage(a, b);
		final ChangePackage localCP = createChangePackage();
		final boolean hasBeenRemoved = updateController.removeDuplicateOperations(cp, localCP);
		assertFalse(hasBeenRemoved);
	}

	/**
	 * A commit reached the server, and the client crashed before saving its last edit: the local operations hold
	 * only the first part of the version. Used to throw on every update, so the client could never update again.
	 */
	@Test
	public void testLocalChangesHoldOnlyTheFirstPartOfTheVersion() throws ESException {
		final UpdateController updateController = createDummyUpdateController();
		final AbstractOperation a = createOperation(A);
		final AbstractOperation b = createOperation(B);
		final AbstractOperation c = createOperation(C);
		final ChangePackage cp = createChangePackage(a, b, c);
		final ChangePackage localCP = createChangePackage(
			ModelUtil.clone(a), ModelUtil.clone(b));
		final AbstractChangePackage[] rest = new AbstractChangePackage[1];
		assertFalse(updateController.removeDuplicateOperations(cp, localCP, rest));
		assertEquals(1, rest[0].size());
		assertEquals(c.getIdentifier(), rest[0].get(0).getIdentifier());
		assertEquals(0, getProjectSpace().getLocalChangePackage().size());
	}

	/** As above, with a new local edit after the restart. */
	@Test
	public void testLocalChangesHoldTheFirstPartOfTheVersionAndANewEdit() throws ESException {
		final UpdateController updateController = createDummyUpdateController();
		final AbstractOperation a = createOperation(A);
		final AbstractOperation b = createOperation(B);
		final AbstractOperation c = createOperation(C);
		final ChangePackage cp = createChangePackage(a, b);
		final ChangePackage localCP = createChangePackage(
			ModelUtil.clone(a), c);
		final AbstractChangePackage[] rest = new AbstractChangePackage[1];
		assertFalse(updateController.removeDuplicateOperations(cp, localCP, rest));
		assertEquals(1, rest[0].size());
		assertEquals(b.getIdentifier(), rest[0].get(0).getIdentifier());
		assertEquals(1, getProjectSpace().getLocalChangePackage().size());
		assertEquals(c.getIdentifier(), getProjectSpace().getLocalChangePackage().get(0).getIdentifier());
	}

	@Test
	public void testRemovegetLocalChangePackage() throws ESException {
		final UpdateController updateController = createDummyUpdateController();
		Add.toProject(getLocalProject(), Create.testElement());
		Add.toProject(getLocalProject(), Create.testElement());

		final ChangePackage changePackage = VersioningFactory.eINSTANCE.createChangePackage();
		final ESCloseableIterable<AbstractOperation> operations = getProjectSpace().getLocalChangePackage()
			.operations();
		try {
			for (final AbstractOperation op : operations.iterable()) {
				changePackage.add(ModelUtil.clone(op));
			}
		} finally {
			operations.close();
		}

		final List<AbstractChangePackage> incoming = new ArrayList<AbstractChangePackage>();
		incoming.add(changePackage);
		RunESCommand.run(new ESVoidCallable() {
			@Override
			public void run() {
				final int delta = updateController.removeFromChangePackages(incoming);
				assertEquals(1, delta);
			}
		});
		assertEquals(0, getProjectSpace().getLocalChangePackage().size());
		assertEquals(0, incoming.size());
	}

	@Test
	public void testRemoveChangePackageWithMoreIncomingChanges() throws ESException {
		final UpdateController updateController = createDummyUpdateController();

		Add.toProject(getLocalProject(), Create.testElement());
		Add.toProject(getLocalProject(), Create.testElement());

		final ChangePackage cp = VersioningFactory.eINSTANCE.createChangePackage();
		final ESCloseableIterable<AbstractOperation> operations = getProjectSpace().getLocalChangePackage()
			.operations();
		final Iterable<AbstractOperation> iterable = operations.iterable();
		final Iterator<AbstractOperation> operationIterator = iterable.iterator();
		final AbstractOperation firstOp = operationIterator.next();
		final AbstractOperation secondOp = operationIterator.next();
		final AbstractOperation thirdOp = createOperation("fooOp"); //$NON-NLS-1$
		operations.close();
		cp.add(ModelUtil.clone(firstOp));
		cp.add(ModelUtil.clone(secondOp));

		final ChangePackage cp2 = VersioningFactory.eINSTANCE.createChangePackage();
		cp2.getOperations().add(thirdOp);

		final List<AbstractChangePackage> incoming = new ArrayList<AbstractChangePackage>();
		incoming.add(cp);
		incoming.add(cp2);

		RunESCommand.run(new ESVoidCallable() {
			@Override
			public void run() {
				final int delta = updateController.removeFromChangePackages(
					incoming);
				assertEquals(1, delta);
			}
		});
		assertEquals(0, getProjectSpace().getLocalChangePackage().size());
		assertEquals(1, incoming.size());
	}

}
