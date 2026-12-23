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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;

/**
 * Moves a project from the prototype folder model ({@value #PROTOTYPE_NS_URI}) to this bundle's folder tree.
 * <p>
 * In the prototype the tree is a separate top-level {@code ProjectDirectory} whose {@code Element}s reference
 * top-level model elements, by reference and by element id. The migration builds the same directories and
 * elements in this bundle's tree, moves each referenced model element into its new {@link Element} (so it keeps
 * its element id and history), and deletes the prototype tree, all in one command. An existing root is reused,
 * and name clashes are repaired as in {@link ProjectDirectories#repair}.
 * </p>
 * <p>
 * The prototype model is read reflectively, by namespace URI, class and feature names: its package must be
 * registered so the project can be loaded, but this bundle does not depend on it.
 * </p>
 * <p>
 * During sync the fork runs the migration under the project lease, so a shared project is migrated once and
 * other clients receive the result. Call {@link #migrate} directly only for a project that is not shared.
 * </p>
 */
public final class PrototypeMigration {

	/** Namespace URI of the prototype folder model. */
	public static final String PROTOTYPE_NS_URI = "http://www.humanfactor.com/projectdirectory/1.0.0"; //$NON-NLS-1$

	private static final String PROJECT_DIRECTORY = "ProjectDirectory"; //$NON-NLS-1$
	private static final String ROOT_DIRECTORY = "rootDirectory"; //$NON-NLS-1$
	private static final String SUBDIRECTORIES = "subdirectories"; //$NON-NLS-1$
	private static final String ELEMENTS = "elements"; //$NON-NLS-1$
	private static final String MODEL_ELEMENT = "modelElement"; //$NON-NLS-1$
	private static final String NAME = "name"; //$NON-NLS-1$
	private static final String ID = "id"; //$NON-NLS-1$
	private static final String UNNAMED = "unnamed"; //$NON-NLS-1$

	/**
	 * What a migration did.
	 */
	public static final class Result {
		private int directories;
		private int elements;
		private final List<String> skipped = new ArrayList<String>();

		/** @return the number of directories created */
		public int getDirectories() {
			return directories;
		}

		/** @return the number of elements created */
		public int getElements() {
			return elements;
		}

		/**
		 * @return the paths of prototype elements that were not migrated, because their model element is
		 *         missing, already filed, or not a top-level element; their model elements stay unfiled
		 */
		public List<String> getSkipped() {
			return skipped;
		}

		/** @return whether anything was migrated or skipped */
		public boolean hasChanges() {
			return directories + elements + skipped.size() > 0;
		}
	}

	private PrototypeMigration() {
	}

	/**
	 * @param project a project
	 * @return whether the project holds a prototype folder tree
	 */
	public static boolean needsMigration(final ESLocalProject project) {
		return RunESCommand.runReadOnly(new Callable<Boolean>() {
			public Boolean call() {
				return Boolean.valueOf(!prototypeRoots(project).isEmpty());
			}
		}).booleanValue();
	}

	/**
	 * Migrates the project's prototype folder trees, if it has any, in one command.
	 *
	 * @param project the project
	 * @return what was done; empty if there was nothing to migrate
	 */
	public static Result migrate(final ESLocalProject project) {
		if (!needsMigration(project)) {
			return new Result();
		}
		return RunESCommand.runWithResult(new Callable<Result>() {
			public Result call() {
				final Result result = new Result();
				final List<EObject> prototypes = prototypeRoots(project);
				if (prototypes.isEmpty()) {
					return result;
				}
				ProjectDirectory root = ProjectDirectories.root(project);
				if (root == null) {
					root = DirectoryFactory.eINSTANCE.createProjectDirectory();
					project.getModelElements().add(root);
				}
				for (final EObject prototype : prototypes) {
					final EObject rootDirectory = (EObject) get(prototype, ROOT_DIRECTORY);
					if (rootDirectory != null) {
						copy(project, rootDirectory, root, "", result); //$NON-NLS-1$
					}
				}
				project.getModelElements().removeAll(prototypes);
				ProjectDirectories.repairTree(project, true);
				return result;
			}
		});
	}

	private static List<EObject> prototypeRoots(ESLocalProject project) {
		final List<EObject> roots = new ArrayList<EObject>();
		for (final EObject element : project.getModelElements()) {
			if (isPrototype(element, PROJECT_DIRECTORY)) {
				roots.add(element);
			}
		}
		return roots;
	}

	private static boolean isPrototype(EObject object, String className) {
		final EClass eClass = object.eClass();
		return eClass.getEPackage() != null && PROTOTYPE_NS_URI.equals(eClass.getEPackage().getNsURI())
			&& (className == null || className.equals(eClass.getName()));
	}

	private static void copy(ESLocalProject project, EObject source, Directory target, String sourcePath,
		Result result) {
		for (final EObject subdirectory : list(source, SUBDIRECTORIES)) {
			final String name = validName((String) get(subdirectory, NAME));
			Directory copy;
			final Node existing = target.getChild(name);
			if (existing instanceof Directory) {
				copy = (Directory) existing;
			} else {
				copy = DirectoryFactory.eINSTANCE.createDirectory();
				copy.setName(name);
				target.getChildren().add(copy);
				result.directories++;
			}
			copy(project, subdirectory, copy, sourcePath + "/" + name, result); //$NON-NLS-1$
		}
		for (final EObject element : list(source, ELEMENTS)) {
			final String name = validName((String) get(element, NAME));
			final EObject content = contentOf(project, element);
			if (content == null || !project.getModelElements().contains(content) || content instanceof Node
				|| isPrototype(content, null)) {
				result.skipped.add(sourcePath + "/" + name); //$NON-NLS-1$
				continue;
			}
			final Element copy = DirectoryFactory.eINSTANCE.createElement();
			copy.setName(name);
			target.getChildren().add(copy);
			copy.setContent(content);
			result.elements++;
		}
	}

	private static EObject contentOf(ESLocalProject project, EObject element) {
		final Object referenced = get(element, MODEL_ELEMENT);
		if (referenced instanceof EObject && !((EObject) referenced).eIsProxy()) {
			return (EObject) referenced;
		}
		final Object id = get(element, ID);
		if (id instanceof String) {
			for (final EObject candidate : project.getModelElements()) {
				final ESModelElementId candidateId = project.getModelElementId(candidate);
				if (candidateId != null && id.equals(candidateId.getId())) {
					return candidate;
				}
			}
		}
		return null;
	}

	private static String validName(String name) {
		if (name == null) {
			return UNNAMED;
		}
		final String cleaned = name.replace('/', '_');
		if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) { //$NON-NLS-1$ //$NON-NLS-2$
			return UNNAMED;
		}
		return cleaned;
	}

	private static Object get(EObject object, String featureName) {
		final EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
		return feature == null ? null : object.eGet(feature);
	}

	@SuppressWarnings("unchecked")
	private static List<EObject> list(EObject object, String featureName) {
		final Object value = get(object, featureName);
		return value instanceof List ? new ArrayList<EObject>((List<EObject>) value) : new ArrayList<EObject>();
	}
}
