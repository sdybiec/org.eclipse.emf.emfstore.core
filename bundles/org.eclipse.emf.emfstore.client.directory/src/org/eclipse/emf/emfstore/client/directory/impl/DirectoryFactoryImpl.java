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
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.impl.EFactoryImpl;
import org.eclipse.emf.ecore.plugin.EcorePlugin;
import org.eclipse.emf.emfstore.client.directory.Directory;
import org.eclipse.emf.emfstore.client.directory.DirectoryFactory;
import org.eclipse.emf.emfstore.client.directory.DirectoryPackage;
import org.eclipse.emf.emfstore.client.directory.Element;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectory;

/**
 * The folder model's factory, following the structure of EMF's generated factories.
 */
public class DirectoryFactoryImpl extends EFactoryImpl implements DirectoryFactory {

	/**
	 * @return the registered factory, or a new one
	 */
	public static DirectoryFactory init() {
		try {
			final DirectoryFactory theFactory = (DirectoryFactory) EPackage.Registry.INSTANCE
				.getEFactory(DirectoryPackage.eNS_URI);
			if (theFactory != null) {
				return theFactory;
			}
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final Exception exception) {
			// END SUPRESS CATCH EXCEPTION
			EcorePlugin.INSTANCE.log(exception);
		}
		return new DirectoryFactoryImpl();
	}

	@Override
	public EObject create(EClass eClass) {
		switch (eClass.getClassifierID()) {
		case DirectoryPackage.DIRECTORY:
			return createDirectory();
		case DirectoryPackage.ELEMENT:
			return createElement();
		case DirectoryPackage.PROJECT_DIRECTORY:
			return createProjectDirectory();
		default:
			throw new IllegalArgumentException("The class '" + eClass.getName() + "' is not a valid classifier"); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	public Directory createDirectory() {
		return new DirectoryImpl();
	}

	public Element createElement() {
		return new ElementImpl();
	}

	public ProjectDirectory createProjectDirectory() {
		return new ProjectDirectoryImpl();
	}

	public DirectoryPackage getDirectoryPackage() {
		return (DirectoryPackage) getEPackage();
	}
}
