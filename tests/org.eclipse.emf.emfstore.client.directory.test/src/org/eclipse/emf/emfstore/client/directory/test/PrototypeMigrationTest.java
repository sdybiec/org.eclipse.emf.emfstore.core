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
package org.eclipse.emf.emfstore.client.directory.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.directory.Directory;
import org.eclipse.emf.emfstore.client.directory.Element;
import org.eclipse.emf.emfstore.client.directory.Node;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectories;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectory;
import org.eclipse.emf.emfstore.client.directory.PrototypeMigration;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests migrating projects from the prototype folder model. The prototype's package is rebuilt here as a dynamic
 * package with the same namespace, classes and features, so the test needs no prototype code.
 */
public class PrototypeMigrationTest extends ESTestWithTwoClients {

	private static EPackage prototype;
	private static EClass projectDirectoryClass;
	private static EClass directoryClass;
	private static EClass elementClass;

	/** Registers the prototype package and starts the test server. */
	@BeforeClass
	public static void beforeClass() {
		prototype = createPrototypePackage();
		EPackage.Registry.INSTANCE.put(PrototypeMigration.PROTOTYPE_NS_URI, prototype);
		startEMFStore();
	}

	/** Stops the test server and unregisters the prototype package. */
	@AfterClass
	public static void afterClass() {
		stopEMFStore();
		EPackage.Registry.INSTANCE.remove(PrototypeMigration.PROTOTYPE_NS_URI);
	}

	private static EPackage createPrototypePackage() {
		final EcoreFactory ecore = EcoreFactory.eINSTANCE;
		final EPackage pkg = ecore.createEPackage();
		pkg.setName("projectdirectory"); //$NON-NLS-1$
		pkg.setNsPrefix("projectdirectory"); //$NON-NLS-1$
		pkg.setNsURI(PrototypeMigration.PROTOTYPE_NS_URI);

		final EClass node = ecore.createEClass();
		node.setName("Node"); //$NON-NLS-1$
		node.setAbstract(true);
		node.getEStructuralFeatures().add(attribute("name")); //$NON-NLS-1$

		directoryClass = ecore.createEClass();
		directoryClass.setName("Directory"); //$NON-NLS-1$
		directoryClass.getESuperTypes().add(node);
		elementClass = ecore.createEClass();
		elementClass.setName("Element"); //$NON-NLS-1$
		elementClass.getESuperTypes().add(node);
		elementClass.getEStructuralFeatures().add(attribute("id")); //$NON-NLS-1$
		elementClass.getEStructuralFeatures().add(attribute("nsURI")); //$NON-NLS-1$
		final EReference modelElement = ecore.createEReference();
		modelElement.setName("modelElement"); //$NON-NLS-1$
		modelElement.setEType(EcorePackage.Literals.EOBJECT);
		elementClass.getEStructuralFeatures().add(modelElement);
		directoryClass.getEStructuralFeatures().add(containment("subdirectories", directoryClass)); //$NON-NLS-1$
		directoryClass.getEStructuralFeatures().add(containment("elements", elementClass)); //$NON-NLS-1$

		projectDirectoryClass = ecore.createEClass();
		projectDirectoryClass.setName("ProjectDirectory"); //$NON-NLS-1$
		final EReference rootDirectory = containment("rootDirectory", directoryClass); //$NON-NLS-1$
		rootDirectory.setUpperBound(1);
		projectDirectoryClass.getEStructuralFeatures().add(rootDirectory);

		pkg.getEClassifiers().addAll(Arrays.asList(node, directoryClass, elementClass, projectDirectoryClass));
		return pkg;
	}

	private static EAttribute attribute(String name) {
		final EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
		attribute.setName(name);
		attribute.setEType(EcorePackage.Literals.ESTRING);
		return attribute;
	}

	private static EReference containment(String name, EClass type) {
		final EReference reference = EcoreFactory.eINSTANCE.createEReference();
		reference.setName(name);
		reference.setEType(type);
		reference.setContainment(true);
		reference.setUpperBound(-1);
		return reference;
	}

	private static EObject directory(String name) {
		final EObject directory = EcoreUtil.create(directoryClass);
		directory.eSet(directoryClass.getEStructuralFeature("name"), name); //$NON-NLS-1$
		return directory;
	}

	@SuppressWarnings("unchecked")
	private static EList<EObject> children(EObject directory, String feature) {
		return (EList<EObject>) directory.eGet(directoryClass.getEStructuralFeature(feature));
	}

	private static EObject element(String name, EObject content, String id) {
		final EObject element = EcoreUtil.create(elementClass);
		element.eSet(elementClass.getEStructuralFeature("name"), name); //$NON-NLS-1$
		element.eSet(elementClass.getEStructuralFeature("modelElement"), content); //$NON-NLS-1$
		element.eSet(elementClass.getEStructuralFeature("id"), id); //$NON-NLS-1$
		return element;
	}

	private static ESLocalProject project(TestClient client) {
		return client.getProject();
	}

	/**
	 * Builds a prototype tree on alice and syncs it to both clients:
	 * /reports/summary, /notes (resolved by id only), /lost-and-found/loose, and /missing (no model element).
	 */
	private String[] sharePrototypeTree() throws Exception {
		final TestElement summary = alice().addElement("summary"); //$NON-NLS-1$
		final TestElement notes = alice().addElement("notes"); //$NON-NLS-1$
		final TestElement loose = alice().addElement("loose"); //$NON-NLS-1$
		final String notesId = alice().idOf(notes).getId();
		alice().edit(new Callable<Void>() {
			public Void call() {
				final EObject root = directory("root"); //$NON-NLS-1$
				final EObject reports = directory("reports"); //$NON-NLS-1$
				final EObject lostAndFound = directory("lost-and-found"); //$NON-NLS-1$
				children(root, "subdirectories").add(reports); //$NON-NLS-1$
				children(root, "subdirectories").add(lostAndFound); //$NON-NLS-1$
				children(reports, "elements").add(element("summary", summary, null)); //$NON-NLS-1$ //$NON-NLS-2$
				children(root, "elements").add(element("notes", null, notesId)); //$NON-NLS-1$ //$NON-NLS-2$
				children(lostAndFound, "elements").add(element("loose", loose, null)); //$NON-NLS-1$ //$NON-NLS-2$
				children(root, "elements").add(element("missing", null, "no-such-id")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				final EObject projectDirectory = EcoreUtil.create(projectDirectoryClass);
				projectDirectory.eSet(projectDirectoryClass.getEStructuralFeature("rootDirectory"), root); //$NON-NLS-1$
				project(alice()).getModelElements().add(projectDirectory);
				return null;
			}
		});
		final String[] ids = { alice().idOf(summary).getId(), notesId, alice().idOf(loose).getId() };
		alice().commit();
		bob().update();
		return ids;
	}

	private static String idAt(TestClient client, String path) {
		final Node node = ProjectDirectories.find(project(client), path);
		final EObject content = ((Element) node).getContent();
		return client.idOf(content).getId();
	}

	private static int count(TestClient client, final boolean prototypes) {
		return RunESCommand.runReadOnly(new Callable<Integer>() {
			public Integer call() {
				int count = 0;
				for (final EObject element : project(client).getModelElements()) {
					final boolean isPrototype = PrototypeMigration.PROTOTYPE_NS_URI
						.equals(element.eClass().getEPackage().getNsURI());
					if (prototypes ? isPrototype : element instanceof ProjectDirectory) {
						count++;
					}
				}
				return Integer.valueOf(count);
			}
		}).intValue();
	}

	private static List<String> names(final TestClient client, final String path) {
		return RunESCommand.runReadOnly(new Callable<List<String>>() {
			public List<String> call() {
				final List<String> names = new ArrayList<String>();
				for (final Node child : ((Directory) ProjectDirectories.find(project(client), path)).getChildren()) {
					names.add(child.getName());
				}
				Collections.sort(names);
				return names;
			}
		});
	}

	@Test
	public void syncMigratesTheTreeOnceAndKeepsContentIds() throws Exception {
		final String[] ids = sharePrototypeTree();
		assertTrue(PrototypeMigration.needsMigration(project(bob())));

		bob().sync(ConflictPolicy.FAIL);
		alice().sync(ConflictPolicy.FAIL);

		for (final TestClient client : new TestClient[] { alice(), bob() }) {
			assertFalse(PrototypeMigration.needsMigration(project(client)));
			assertEquals(0, count(client, true));
			assertEquals(1, count(client, false));
			assertEquals(ids[0], idAt(client, "/reports/summary")); //$NON-NLS-1$
			assertEquals(ids[1], idAt(client, "/notes")); //$NON-NLS-1$
			assertEquals(ids[2], idAt(client, "/lost-and-found/loose")); //$NON-NLS-1$
			assertEquals(Arrays.asList("lost-and-found", "notes", "reports"), names(client, "/")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			assertTrue(ProjectDirectories.getUnfiled(project(client)).isEmpty());
		}
		assertConverged();
	}

	@Test
	public void migrateReportsWhatItDid() throws Exception {
		sharePrototypeTree();
		final PrototypeMigration.Result result = PrototypeMigration.migrate(project(alice()));
		assertEquals(2, result.getDirectories());
		assertEquals(3, result.getElements());
		assertEquals(Arrays.asList("/missing"), result.getSkipped()); //$NON-NLS-1$
		assertFalse(PrototypeMigration.migrate(project(alice())).hasChanges());
		alice().commit();
		bob().update();
		assertConverged();
	}

	@Test
	public void migrationJoinsAnExistingTree() throws Exception {
		ProjectDirectories.ensureRoot(project(alice()));
		final ProjectDirectory root = ProjectDirectories.getRoot(project(alice()));
		ProjectDirectories.add(project(alice()), ProjectDirectories.mkdirs(project(alice()), "/reports"), //$NON-NLS-1$
			"summary", alice().addElement("newer")); //$NON-NLS-1$ //$NON-NLS-2$
		final String[] ids = sharePrototypeTree();

		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);

		assertEquals(alice().idOf(root), alice().idOf(ProjectDirectories.getRoot(project(alice()))));
		assertEquals(Arrays.asList("summary", "summary (2)"), names(bob(), "/reports")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		final String migrated = idAt(bob(), "/reports/summary").equals(ids[0]) ? "/reports/summary" //$NON-NLS-1$ //$NON-NLS-2$
			: "/reports/summary (2)"; //$NON-NLS-1$
		assertEquals(ids[0], idAt(bob(), migrated));
		assertConverged();
	}
}
