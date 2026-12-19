/*******************************************************************************
 * Copyright (c) 2012-2015 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Edgar Mueller - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.impl;

import java.util.Collections;

import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;

/**
 * A {@link Runnable} implementation that applies a given list of operations
 * onto a {@link ProjectSpaceBase}.
 *
 * @author emueller
 *
 */
public class ApplyOperationsRunnable implements Runnable {

	private final ProjectSpaceBase projectSpace;
	private final Iterable<AbstractOperation> operations;
	private final boolean addOperations;

	/**
	 * Constructor.
	 *
	 * @param projectSpaceBase
	 *            the {@link ProjectSpaceBase} onto which to apply the operations
	 * @param operations
	 *            the operations to be applied upon the project space
	 * @param addOperations
	 *            whether the operations should be added to the project space
	 */
	public ApplyOperationsRunnable(ProjectSpaceBase projectSpaceBase, Iterable<AbstractOperation> operations,
		boolean addOperations) {
		projectSpace = projectSpaceBase;
		this.operations = operations;
		this.addOperations = addOperations;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see java.lang.Runnable#run()
	 */
	public void run() {
		// During an update a failure must not leave the command below as a failed command: EMFStore's
		// command-failed handling would then act on the half-applied project before the update rolls it
		// back. So the failure is kept, the command ends normally and the failure is thrown afterwards.
		final RuntimeException[] failure = new RuntimeException[1];
		new EMFStoreCommand() {
			@Override
			protected void doRun() {
				projectSpace.stopChangeRecording();
				try {
					for (final AbstractOperation operation : operations) {
						try {
							operation.apply(projectSpace.getProject());
							// BEGIN SUPRESS CATCH EXCEPTION
						} catch (final RuntimeException e) {
							// END SUPRESS CATCH EXCEPTION
							if (projectSpace.isApplyingChanges()) {
								// a skipped operation leaves the project out of step with the server, so an
								// update fails whatever exception observers say; it is then rolled back
								failure[0] = e;
								return;
							}
							WorkspaceUtil.handleException(e);
						}
						try {
							projectSpace.checkForeignChangesAfterOperation();
							// BEGIN SUPRESS CATCH EXCEPTION
						} catch (final RuntimeException e) {
							// END SUPRESS CATCH EXCEPTION
							failure[0] = e;
							return;
						}
						if (addOperations) {
							projectSpace.addOperations(
								Collections.singletonList(
									ModelUtil.clone(operation)));
						}
					}
				} finally {
					if (projectSpace.getOperationManager() != null) {
						projectSpace.startChangeRecording();
					}
				}
			}
		}.run(false);
		if (failure[0] != null) {
			throw failure[0];
		}
	}
}
