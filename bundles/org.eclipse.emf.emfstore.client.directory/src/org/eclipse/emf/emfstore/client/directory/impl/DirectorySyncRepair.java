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
package org.eclipse.emf.emfstore.client.directory.impl;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectories;
import org.eclipse.emf.emfstore.client.directory.PrototypeMigration;
import org.eclipse.emf.emfstore.client.observer.ESAfterUpdateObserver;
import org.eclipse.emf.emfstore.client.observer.ESSyncObserver;

/**
 * Migrates a prototype folder tree and repairs the folder tree during sync, under the project lease, so each is
 * committed once: see {@link PrototypeMigration#migrate(ESLocalProject)} and
 * {@link ProjectDirectories#repair(ESLocalProject)}. Registered through the {@code syncObserver} extension point.
 */
public class DirectorySyncRepair implements ESSyncObserver, ESAfterUpdateObserver {

	public void beforeSyncCommit(ESLocalProject project, IProgressMonitor monitor) {
		PrototypeMigration.migrate(project);
		ProjectDirectories.repair(project);
	}

	/** {@inheritDoc} */
	@Override
	public void afterUpdate(ESLocalProject project, IProgressMonitor monitor) {
		ProjectDirectories.renameUncommitted(project);
	}
}
