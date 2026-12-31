/*
 * Copyright (c) 2026 Bindery contributors.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.emf.emfstore.migration.cambium.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.junit.Test;

/**
 * The nsURIs of EMFStore's own models are the version of the format in which servers and clients store data. So a model
 * may grow under its nsURI, but data that fits the frozen version has to fit today's too. The contributing guide says
 * what to do if this test fails.
 */
@SuppressWarnings("nls")
public class StoredModelsBaselineTest {

	/**
	 * What was frozen as version 1.0.0 still fits.
	 *
	 * @throws Exception if the models can't be read
	 */
	@Test
	public void dataOfTheBaselineFitsTodaysModels() throws Exception {
		List<String> misfits = new ArrayList<>();
		for (EPackage frozen : StoredModelVersions.load(StoredModelVersions.TODAY).values()) {
			EPackage today = EPackage.Registry.INSTANCE.getEPackage(frozen.getNsURI());
			if (today == null) {
				misfits.add("no package " + frozen.getNsURI());
			} else {
				compare(frozen, today, misfits);
			}
		}
		assertEquals("Changes that need new nsURIs", List.of(), misfits);
	}

	/**
	 * The comparison finds what the trial version 2.0.0 changes.
	 *
	 * @throws Exception if the models can't be read
	 */
	@Test
	public void incompatibleChangesAreFound() throws Exception {
		List<String> misfits = new ArrayList<>();
		Map<String, EPackage> next = StoredModelVersions.load(StoredModelVersions.NEXT);
		for (EPackage frozen : StoredModelVersions.load(StoredModelVersions.TODAY).values()) {
			compare(frozen, next.get(StoredModelVersions.nsUri(frozen.getNsURI(), StoredModelVersions.NEXT)), misfits);
		}
		assertTrue(misfits.toString(), misfits.contains("Project is missing"));
		assertTrue(misfits.toString(), misfits.contains("PrimaryVersionSpec.projectStateChecksum is missing"));
		assertFalse("only the changes", misfits.toString().contains("Workspace"));
	}

	private static void compare(EPackage frozen, EPackage today, List<String> misfits) {
		for (EClassifier classifier : frozen.getEClassifiers()) {
			EClassifier now = today.getEClassifier(classifier.getName());
			if (now == null || now.eClass() != classifier.eClass()) {
				misfits.add(classifier.getName() + " is missing");
			} else if (classifier instanceof EEnum literals) {
				for (EEnumLiteral literal : literals.getELiterals()) {
					if (((EEnum) now).getEEnumLiteral(literal.getName()) == null) {
						misfits.add(classifier.getName() + "." + literal.getName() + " is missing");
					}
				}
			} else if (classifier instanceof EClass eClass) {
				compare(eClass, (EClass) now, misfits);
			}
		}
	}

	private static void compare(EClass frozen, EClass today, List<String> misfits) {
		if (today.isAbstract() && !frozen.isAbstract()) {
			misfits.add(frozen.getName() + " is abstract");
		}
		for (EClass superType : frozen.getESuperTypes()) {
			if (today.getEAllSuperTypes().stream().noneMatch(now -> now.getName().equals(superType.getName()))) {
				misfits.add(frozen.getName() + " is no " + superType.getName());
			}
		}
		for (EStructuralFeature feature : frozen.getEStructuralFeatures()) {
			String name = frozen.getName() + "." + feature.getName();
			EStructuralFeature now = today.getEStructuralFeature(feature.getName());
			if (now == null) {
				misfits.add(name + " is missing");
			} else if (now.eClass() != feature.eClass() || !isSameType(feature, now)) {
				misfits.add(name + " has another type");
			} else if (feature.isMany() && !now.isMany() || feature.isTransient() != now.isTransient()
					|| feature instanceof EReference reference
							&& reference.isContainment() != ((EReference) now).isContainment()) {
				misfits.add(name + " is stored in another way");
			}
		}
	}

	private static boolean isSameType(EStructuralFeature feature, EStructuralFeature now) {
		if (feature instanceof EAttribute) {
			return feature.getEType().getName().equals(now.getEType().getName());
		}
		EClass before = (EClass) feature.getEType();
		EClass after = (EClass) now.getEType();
		// a more general type accepts the old values
		return before.getName().equals(after.getName()) || "EObject".equals(after.getName())
				|| before.getEAllSuperTypes().stream().anyMatch(type -> type.getName().equals(after.getName()));
	}
}
