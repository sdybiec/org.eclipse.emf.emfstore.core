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

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.emfstore.client.directory.DirectoryPackage;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectory;

/**
 * The root of a project's folder tree.
 */
public class ProjectDirectoryImpl extends DirectoryImpl implements ProjectDirectory {

	@Override
	protected EClass eStaticClass() {
		return DirectoryPackage.eINSTANCE.getProjectDirectory();
	}
}
