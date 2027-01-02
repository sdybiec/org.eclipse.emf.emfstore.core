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
package org.eclipse.emf.emfstore.internal.client.test.torture;

import java.util.List;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.ExtendedMetaData;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;

/**
 * A kind of {@link TestElement} with mixed content: one feature map that holds text, emphasized text, contained
 * elements and links to other elements, in one order. Every edit of a {@code TestElement} applies to it too.
 */
final class MixedModel {

	/** The containment features of the map. */
	static final String CHILD = "child"; //$NON-NLS-1$
	static final String NOTE = "note"; //$NON-NLS-1$

	private final EPackage ePackage = EcoreFactory.eINSTANCE.createEPackage();
	private final EClass mixedElement = EcoreFactory.eINSTANCE.createEClass();
	private final EAttribute content;
	private final EAttribute emphasis;
	private final EReference child;
	private final EReference note;
	private final EReference link;

	MixedModel() {
		ePackage.setName("torturemixed"); //$NON-NLS-1$
		ePackage.setNsPrefix("torturemixed"); //$NON-NLS-1$
		ePackage.setNsURI("http://www.eclipse.org/emfstore/test/torturemixed"); //$NON-NLS-1$
		mixedElement.setName("MixedElement"); //$NON-NLS-1$
		mixedElement.getESuperTypes().add(TestmodelPackage.Literals.TEST_ELEMENT);
		ePackage.getEClassifiers().add(mixedElement);
		ExtendedMetaData.INSTANCE.setContentKind(mixedElement, ExtendedMetaData.MIXED_CONTENT);
		content = attribute("content", EcorePackage.Literals.EFEATURE_MAP_ENTRY); //$NON-NLS-1$
		ExtendedMetaData.INSTANCE.setFeatureKind(content, ExtendedMetaData.ELEMENT_WILDCARD_FEATURE);
		ExtendedMetaData.INSTANCE.setName(content, ":mixed"); //$NON-NLS-1$
		emphasis = attribute("emphasis", EcorePackage.Literals.ESTRING); //$NON-NLS-1$
		inMap(emphasis);
		child = reference(CHILD, true);
		note = reference(NOTE, true);
		link = reference("link", false); //$NON-NLS-1$
	}

	void register() {
		EPackage.Registry.INSTANCE.put(ePackage.getNsURI(), ePackage);
	}

	void unregister() {
		EPackage.Registry.INSTANCE.remove(ePackage.getNsURI());
	}

	private EAttribute attribute(String name, EDataType type) {
		final EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
		attribute.setName(name);
		attribute.setEType(type);
		attribute.setUpperBound(ETypedElement.UNBOUNDED_MULTIPLICITY);
		attribute.setUnique(false);
		mixedElement.getEStructuralFeatures().add(attribute);
		return attribute;
	}

	private EReference reference(String name, boolean containment) {
		final EReference reference = EcoreFactory.eINSTANCE.createEReference();
		reference.setName(name);
		reference.setEType(TestmodelPackage.Literals.TEST_ELEMENT);
		reference.setContainment(containment);
		reference.setUpperBound(ETypedElement.UNBOUNDED_MULTIPLICITY);
		mixedElement.getEStructuralFeatures().add(reference);
		inMap(reference);
		return reference;
	}

	private static void inMap(EStructuralFeature feature) {
		feature.setTransient(true);
		feature.setVolatile(true);
		feature.setDerived(true);
		ExtendedMetaData.INSTANCE.setFeatureKind(feature, ExtendedMetaData.ELEMENT_FEATURE);
	}

	TestElement create(String name) {
		final TestElement element = (TestElement) EcoreUtil.create(mixedElement);
		element.setName(name);
		return element;
	}

	boolean isMixed(EObject element) {
		return element.eClass() == mixedElement;
	}

	/**
	 * Performs one of the steps on a feature map. A place in the map is given by any number, taken modulo the map's
	 * size, so that a step still means something when steps before it are left out.
	 *
	 * @param action the step; its value holds two places and a text, separated by spaces
	 * @param element the element with the map
	 * @param other the element to put into the map or link to, or {@code null}
	 */
	void change(Action action, TestElement element, TestElement other) {
		final FeatureMap map = (FeatureMap) element.eGet(content);
		final String[] value = action.value.split(" "); //$NON-NLS-1$
		final int at = Integer.parseInt(value[0]) % (map.size() + 1);
		final int existing = map.isEmpty() ? -1 : Integer.parseInt(value[1]) % map.size();
		final String text = value[2];
		switch (action.kind) {
		case MAP_ADD_TEXT:
			map.add(at, FeatureMapUtil.createTextEntry(text));
			break;
		case MAP_ADD_EMPHASIS:
			map.add(at, emphasis, text);
			break;
		case MAP_ADD_LINK:
			if (!((List<?>) element.eGet(link)).contains(other)) {
				map.add(at, link, other);
			}
			break;
		case MAP_PUT:
			if (!EcoreUtil.isAncestor(other, element) && other.eContainer() != element) {
				map.add(at, NOTE.equals(text) ? note : child, other);
			}
			break;
		case MAP_MOVE:
			if (existing >= 0) {
				map.move(at % map.size(), existing);
			}
			break;
		case MAP_REMOVE:
			if (existing >= 0) {
				map.remove(existing);
			}
			break;
		case MAP_SET_TEXT:
			if (existing >= 0) {
				// EMF's ChangeRecorder can't record an element or link replaced by text with set()
				map.remove(existing);
				map.add(existing, FeatureMapUtil.createTextEntry(text));
			}
			break;
		case MAP_CLEAR_LINKS:
			((List<?>) element.eGet(link)).clear();
			break;
		default:
			throw new IllegalArgumentException(action.toString());
		}
	}

	/** Puts a new element into the map of another one. */
	void add(TestElement container, String feature, TestElement created) {
		((FeatureMap) container.eGet(content)).add(NOTE.equals(feature) ? note : child, created);
	}
}
