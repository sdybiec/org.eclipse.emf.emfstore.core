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

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.impl.EPackageImpl;
import org.eclipse.emf.emfstore.client.directory.Directory;
import org.eclipse.emf.emfstore.client.directory.DirectoryFactory;
import org.eclipse.emf.emfstore.client.directory.DirectoryPackage;
import org.eclipse.emf.emfstore.client.directory.Element;
import org.eclipse.emf.emfstore.client.directory.Node;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectory;

/**
 * The folder model's package, following the structure of EMF's generated package implementations.
 */
public class DirectoryPackageImpl extends EPackageImpl implements DirectoryPackage {

	private static boolean isInited;

	private EClass nodeEClass;
	private EClass directoryEClass;
	private EClass elementEClass;
	private EClass projectDirectoryEClass;

	private boolean isCreated;
	private boolean isInitialized;

	private DirectoryPackageImpl() {
		super(eNS_URI, DirectoryFactory.eINSTANCE);
	}

	/**
	 * Creates, registers and initializes the package, as EMF's generated code does.
	 *
	 * @return the package
	 */
	public static DirectoryPackage init() {
		if (isInited) {
			return (DirectoryPackage) EPackage.Registry.INSTANCE.getEPackage(eNS_URI);
		}
		final Object registered = EPackage.Registry.INSTANCE.get(eNS_URI);
		final DirectoryPackageImpl thePackage = registered instanceof DirectoryPackageImpl
			? (DirectoryPackageImpl) registered
			: new DirectoryPackageImpl();
		isInited = true;
		EcorePackage.eINSTANCE.eClass();
		thePackage.createPackageContents();
		thePackage.initializePackageContents();
		thePackage.freeze();
		EPackage.Registry.INSTANCE.put(eNS_URI, thePackage);
		return thePackage;
	}

	public EClass getNode() {
		return nodeEClass;
	}

	public EAttribute getNode_Name() {
		return (EAttribute) nodeEClass.getEStructuralFeatures().get(0);
	}

	public EClass getDirectory() {
		return directoryEClass;
	}

	public EReference getDirectory_Children() {
		return (EReference) directoryEClass.getEStructuralFeatures().get(0);
	}

	public EClass getElement() {
		return elementEClass;
	}

	public EReference getElement_Content() {
		return (EReference) elementEClass.getEStructuralFeatures().get(0);
	}

	public EClass getProjectDirectory() {
		return projectDirectoryEClass;
	}

	public DirectoryFactory getDirectoryFactory() {
		return (DirectoryFactory) getEFactoryInstance();
	}

	/**
	 * Creates the classes and their features.
	 */
	public void createPackageContents() {
		if (isCreated) {
			return;
		}
		isCreated = true;
		nodeEClass = createEClass(NODE);
		createEAttribute(nodeEClass, NODE__NAME);
		directoryEClass = createEClass(DIRECTORY);
		createEReference(directoryEClass, DIRECTORY__CHILDREN);
		elementEClass = createEClass(ELEMENT);
		createEReference(elementEClass, ELEMENT__CONTENT);
		projectDirectoryEClass = createEClass(PROJECT_DIRECTORY);
	}

	/**
	 * Sets names, super types and feature details.
	 */
	public void initializePackageContents() {
		if (isInitialized) {
			return;
		}
		isInitialized = true;
		setName(eNAME);
		setNsPrefix(eNS_PREFIX);
		setNsURI(eNS_URI);

		directoryEClass.getESuperTypes().add(getNode());
		elementEClass.getESuperTypes().add(getNode());
		projectDirectoryEClass.getESuperTypes().add(getDirectory());

		initEClass(nodeEClass, Node.class, "Node", IS_ABSTRACT, !IS_INTERFACE, IS_GENERATED_INSTANCE_CLASS); //$NON-NLS-1$
		initEAttribute(getNode_Name(), ecorePackage.getEString(), "name", null, 0, 1, Node.class, !IS_TRANSIENT, //$NON-NLS-1$
			!IS_VOLATILE, IS_CHANGEABLE, !IS_UNSETTABLE, !IS_ID, IS_UNIQUE, !IS_DERIVED, IS_ORDERED);

		initEClass(directoryEClass, Directory.class, "Directory", !IS_ABSTRACT, !IS_INTERFACE, //$NON-NLS-1$
			IS_GENERATED_INSTANCE_CLASS);
		initEReference(getDirectory_Children(), getNode(), null, "children", null, 0, -1, Directory.class, //$NON-NLS-1$
			!IS_TRANSIENT, !IS_VOLATILE, IS_CHANGEABLE, IS_COMPOSITE, !IS_RESOLVE_PROXIES, !IS_UNSETTABLE, IS_UNIQUE,
			!IS_DERIVED, IS_ORDERED);

		initEClass(elementEClass, Element.class, "Element", !IS_ABSTRACT, !IS_INTERFACE, //$NON-NLS-1$
			IS_GENERATED_INSTANCE_CLASS);
		initEReference(getElement_Content(), ecorePackage.getEObject(), null, "content", null, 1, 1, //$NON-NLS-1$
			Element.class, !IS_TRANSIENT, !IS_VOLATILE, IS_CHANGEABLE, IS_COMPOSITE, !IS_RESOLVE_PROXIES,
			!IS_UNSETTABLE, IS_UNIQUE, !IS_DERIVED, IS_ORDERED);

		initEClass(projectDirectoryEClass, ProjectDirectory.class, "ProjectDirectory", !IS_ABSTRACT, //$NON-NLS-1$
			!IS_INTERFACE, IS_GENERATED_INSTANCE_CLASS);

		createResource(eNS_URI);

		// a directory that a merge keeps because it was moved or renamed keeps its entries
		addAnnotation(getDirectory_Children(), "http://eclipse.org/emf/emfstore/merge", //$NON-NLS-1$
			new String[] { "keepContents", "true" }); //$NON-NLS-1$ //$NON-NLS-2$
	}
}
