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
package org.eclipse.emf.emfstore.client.directory;

import org.eclipse.emf.ecore.EFactory;
import org.eclipse.emf.emfstore.client.directory.impl.DirectoryFactoryImpl;

/**
 * Creates the folder model's objects. Use {@link ProjectDirectories} to change a project's tree.
 */
public interface DirectoryFactory extends EFactory {

	/** The singleton factory. */
	DirectoryFactory eINSTANCE = DirectoryFactoryImpl.init();

	/** @return a new directory */
	Directory createDirectory();

	/** @return a new element */
	Element createElement();

	/** @return a new root */
	ProjectDirectory createProjectDirectory();

	/** @return the package */
	DirectoryPackage getDirectoryPackage();
}
