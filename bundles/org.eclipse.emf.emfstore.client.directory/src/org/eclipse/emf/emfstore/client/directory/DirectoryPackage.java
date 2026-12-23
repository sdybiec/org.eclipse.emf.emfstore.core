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

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.emfstore.client.directory.impl.DirectoryPackageImpl;

/**
 * The folder model's package, written in the style of EMF's generated code (see model/directory.ecore).
 */
public interface DirectoryPackage extends EPackage {

	/** The package name. */
	String eNAME = "directory"; //$NON-NLS-1$
	/** The namespace URI. */
	String eNS_URI = "http://eclipse.org/emf/emfstore/client/directory/1.0"; //$NON-NLS-1$
	/** The namespace prefix. */
	String eNS_PREFIX = "org.eclipse.emf.emfstore.client.directory"; //$NON-NLS-1$

	/** The singleton package. */
	DirectoryPackage eINSTANCE = DirectoryPackageImpl.init();

	/** Class id of Node. */
	int NODE = 0;
	/** Feature id of Node.name. */
	int NODE__NAME = 0;
	/** Number of Node's features. */
	int NODE_FEATURE_COUNT = 1;

	/** Class id of Directory. */
	int DIRECTORY = 1;
	/** Feature id of Directory.name. */
	int DIRECTORY__NAME = NODE__NAME;
	/** Feature id of Directory.children. */
	int DIRECTORY__CHILDREN = NODE_FEATURE_COUNT;
	/** Number of Directory's features. */
	int DIRECTORY_FEATURE_COUNT = NODE_FEATURE_COUNT + 1;

	/** Class id of Element. */
	int ELEMENT = 2;
	/** Feature id of Element.name. */
	int ELEMENT__NAME = NODE__NAME;
	/** Feature id of Element.content. */
	int ELEMENT__CONTENT = NODE_FEATURE_COUNT;
	/** Number of Element's features. */
	int ELEMENT_FEATURE_COUNT = NODE_FEATURE_COUNT + 1;

	/** Class id of ProjectDirectory. */
	int PROJECT_DIRECTORY = 3;
	/** Feature id of ProjectDirectory.name. */
	int PROJECT_DIRECTORY__NAME = DIRECTORY__NAME;
	/** Feature id of ProjectDirectory.children. */
	int PROJECT_DIRECTORY__CHILDREN = DIRECTORY__CHILDREN;
	/** Number of ProjectDirectory's features. */
	int PROJECT_DIRECTORY_FEATURE_COUNT = DIRECTORY_FEATURE_COUNT;

	/** @return the Node class */
	EClass getNode();

	/** @return the Node.name attribute */
	EAttribute getNode_Name();

	/** @return the Directory class */
	EClass getDirectory();

	/** @return the Directory.children reference */
	EReference getDirectory_Children();

	/** @return the Element class */
	EClass getElement();

	/** @return the Element.content reference */
	EReference getElement_Content();

	/** @return the ProjectDirectory class */
	EClass getProjectDirectory();

	/** @return the factory */
	DirectoryFactory getDirectoryFactory();
}
