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
package org.eclipse.emf.emfstore.internal.client.model.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.xmi.impl.XMLResourceImpl;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.impl.ModelElementIdAdapter;

/**
 * Checks the consistency of a project space's model and of the structures EMFStore derives from it: the two id
 * maps, the ids held for elements deleted during a command, the ids in the project's resource, references and their
 * opposites. Meant for tests and for a diagnostic mode that runs after each update, to find corruption where it
 * starts rather than at the next checksum error.
 * <p>
 * Also writes a canonical text form of a project, with references written as ids, so that two copies of a project,
 * or a project and what was saved of it, can be compared.
 */
public final class ProjectInvariants {

	/** Stop after this many violations; one broken map can produce thousands. */
	private static final int MAX_VIOLATIONS = 50;

	private ProjectInvariants() {
	}

	/**
	 * Checks a project space.
	 *
	 * @param projectSpace the project space
	 * @param idle whether no command or update is running, so that no ids may be held for deleted elements
	 * @return the violations found, empty if none
	 */
	public static List<String> check(ProjectSpace projectSpace, boolean idle) {
		final List<String> violations = new ArrayList<String>();
		final Project project = projectSpace.getProject();
		if (project == null) {
			violations.add("project space has no project"); //$NON-NLS-1$
			return violations;
		}
		checkProject(project, idle, violations);
		if (idle && projectSpace.getLocalChangePackage() != null
			&& projectSpace.isDirty() == projectSpace.getLocalChangePackage().isEmpty()) {
			add(violations, "has-local-changes flag is " + projectSpace.isDirty() + " but there are " //$NON-NLS-1$ //$NON-NLS-2$
				+ projectSpace.getLocalChangePackage().size() + " local operations"); //$NON-NLS-1$
		}
		if (idle && projectSpace instanceof ProjectSpaceBase && ((ProjectSpaceBase) projectSpace).isApplyingChanges()) {
			add(violations, "project space still marked as applying changes"); //$NON-NLS-1$
		}
		return violations;
	}

	/**
	 * Checks a project.
	 *
	 * @param project the project
	 * @param idle whether no command or update is running
	 * @param violations receives the violations found
	 */
	public static void checkProject(Project project, boolean idle, List<String> violations) {
		final Map<EObject, String> eObjectToId = project.getEObjectToIdMapping();
		final Map<String, EObject> idToEObject = project.getIdToEObjectMapping();

		// 1. the two id maps are each other's inverse
		if (eObjectToId.size() != idToEObject.size()) {
			add(violations, "id maps differ in size: " + eObjectToId.size() + " elements, " //$NON-NLS-1$ //$NON-NLS-2$
				+ idToEObject.size() + " ids"); //$NON-NLS-1$
		}
		for (final Map.Entry<EObject, String> entry : eObjectToId.entrySet()) {
			final EObject mapped = idToEObject.get(entry.getValue());
			if (mapped != entry.getKey()) {
				add(violations, "id " + entry.getValue() + " of " + describe(entry.getKey()) //$NON-NLS-1$ //$NON-NLS-2$
					+ " maps back to " + describe(mapped)); //$NON-NLS-1$
			}
		}
		for (final Map.Entry<String, EObject> entry : idToEObject.entrySet()) {
			final String id = eObjectToId.get(entry.getValue());
			if (!entry.getKey().equals(id)) {
				add(violations, describe(entry.getValue()) + " is found by id " + entry.getKey() //$NON-NLS-1$
					+ " but has id " + id); //$NON-NLS-1$
			}
		}

		// 1b. each element holds the id the maps give it
		for (final Map.Entry<EObject, String> entry : eObjectToId.entrySet()) {
			final String held = ModelElementIdAdapter.getId(entry.getKey());
			if (!entry.getValue().equals(held)) {
				add(violations, describe(entry.getKey()) + " has id " + entry.getValue() //$NON-NLS-1$ //$NON-NLS-2$
					+ " in the id maps but holds " + held); //$NON-NLS-1$
			}
		}

		// 2. the maps hold exactly the elements contained in the project
		final Map<EObject, Boolean> contained = new IdentityHashMap<EObject, Boolean>();
		for (final EObject element : containedElements(project)) {
			contained.put(element, Boolean.TRUE);
			if (!eObjectToId.containsKey(element)) {
				add(violations, describe(element) + " is in the project but has no id"); //$NON-NLS-1$
			}
		}
		for (final EObject element : eObjectToId.keySet()) {
			if (!contained.containsKey(element)) {
				add(violations, describe(element) + " with id " + eObjectToId.get(element) //$NON-NLS-1$
					+ " is in the id maps but not in the project"); //$NON-NLS-1$
			}
		}

		// 3. ids held for deleted elements
		if (project instanceof IdEObjectCollectionImpl) {
			final IdEObjectCollectionImpl collection = (IdEObjectCollectionImpl) project;
			final Map<String, EObject> allocated = collection.getAllocatedIdToEObjectMapping();
			final Map<EObject, String> allocatedById = collection.getAllocatedEObjectToIdMapping();
			for (final Map.Entry<String, EObject> entry : allocated.entrySet()) {
				final EObject live = idToEObject.get(entry.getKey());
				if (live != null) {
					add(violations, "id " + entry.getKey() + " is held for deleted " //$NON-NLS-1$ //$NON-NLS-2$
						+ describe(entry.getValue()) + " but in use by " + describe(live)); //$NON-NLS-1$
				}
			}
			if (allocated.size() != allocatedById.size()) {
				add(violations, "held id maps differ in size: " + allocated.size() + " ids, " //$NON-NLS-1$ //$NON-NLS-2$
					+ allocatedById.size() + " elements"); //$NON-NLS-1$
			}
			if (idle && !allocated.isEmpty()) {
				add(violations, allocated.size() + " ids still held for deleted elements outside a command: " //$NON-NLS-1$
					+ first(allocated.keySet()));
			}
		}

		// 4. the ids in the project's resource agree with the project's
		final Resource resource = project.eResource();
		if (resource instanceof XMLResourceImpl) {
			final XMLResourceImpl xmlResource = (XMLResourceImpl) resource;
			final Map<EObject, String> resourceIds = xmlResource.getEObjectToIDMap();
			if (resourceIds != null) {
				for (final Map.Entry<EObject, String> entry : resourceIds.entrySet()) {
					final String id = eObjectToId.get(entry.getKey());
					if (id != null && !id.equals(entry.getValue())) {
						add(violations, describe(entry.getKey()) + " has id " + id //$NON-NLS-1$
							+ " in the project but " + entry.getValue() + " in its resource"); //$NON-NLS-1$ //$NON-NLS-2$
					}
				}
			}
			final Map<String, EObject> resourceElements = xmlResource.getIDToEObjectMap();
			if (resourceElements != null) {
				for (final Map.Entry<String, EObject> entry : resourceElements.entrySet()) {
					final EObject live = idToEObject.get(entry.getKey());
					if (live != null && live != entry.getValue()) {
						add(violations, "id " + entry.getKey() + " is " + describe(live) //$NON-NLS-1$ //$NON-NLS-2$
							+ " in the project but " + describe(entry.getValue()) + " in its resource"); //$NON-NLS-1$ //$NON-NLS-2$
					}
				}
			}
		}

		// 5. references point into the project, and opposites agree
		for (final EObject element : contained.keySet()) {
			for (final EReference reference : FeatureMaps.getReferences(element)) {
				if (reference.isContainment() || reference.isContainer()
					|| (reference.isDerived() || reference.isTransient()) && FeatureMaps.getStore(element, reference) == null) {
					continue;
				}
				for (final EObject target : values(element, reference)) {
					if (target.eIsProxy()) {
						add(violations, describe(element) + "." + reference.getName() //$NON-NLS-1$
							+ " holds an unresolved proxy"); //$NON-NLS-1$
					} else if (target.eResource() == null) {
						add(violations, describe(element) + "." + reference.getName() //$NON-NLS-1$
							+ " references " + describe(target) + ", which is in no resource"); //$NON-NLS-1$ //$NON-NLS-2$
					} else if (isInSameProject(target, project) && !contained.containsKey(target)) {
						add(violations, describe(element) + "." + reference.getName() //$NON-NLS-1$
							+ " references " + describe(target) + ", which is not in the project"); //$NON-NLS-1$ //$NON-NLS-2$
					}
					final EReference opposite = reference.getEOpposite();
					if (opposite != null && !values(target, opposite).contains(element)) {
						add(violations, describe(element) + "." + reference.getName() + " references " //$NON-NLS-1$ //$NON-NLS-2$
							+ describe(target) + " but its " + opposite.getName() + " does not reference back"); //$NON-NLS-1$ //$NON-NLS-2$
					}
				}
			}
		}
	}

	private static boolean isInSameProject(EObject target, Project project) {
		return target.eResource() == project.eResource();
	}

	/**
	 * Writes a project in a canonical text form: one line per element in order of id, with its class, its container,
	 * and the values of its stored features, references written as ids.
	 *
	 * @param project the project
	 * @return the canonical form
	 */
	public static String canonical(final Project project) {
		return canonical(project.getModelElements(), new IdFunction() {
			public String idOf(EObject element) {
				return project.getEObjectToIdMapping().get(element);
			}
		});
	}

	/**
	 * Writes elements and everything they contain in a canonical text form.
	 *
	 * @param roots the top-level elements
	 * @param ids gives each element's id
	 * @return the canonical form
	 */
	public static String canonical(Collection<? extends EObject> roots, IdFunction ids) {
		final Map<String, String> lines = new TreeMap<String, String>();
		final StringBuilder unidentified = new StringBuilder();
		for (final EObject root : roots) {
			final Iterator<EObject> all = all(root);
			while (all.hasNext()) {
				final EObject element = all.next();
				final String id = ids.idOf(element);
				final String line = line(element, ids);
				if (id == null) {
					unidentified.append("? ").append(line).append('\n'); //$NON-NLS-1$
				} else if (lines.put(id, line) != null) {
					unidentified.append("duplicate ").append(id).append(' ').append(line).append('\n'); //$NON-NLS-1$
				}
			}
		}
		final StringBuilder result = new StringBuilder();
		// EMFStore does not version the order of top-level elements: a created root is
		// appended on every other client, wherever it was inserted locally. So roots are
		// compared as a set.
		final List<String> rootIds = new ArrayList<String>();
		for (final EObject root : roots) {
			rootIds.add(String.valueOf(ids.idOf(root)));
		}
		Collections.sort(rootIds);
		result.append("roots").append(rootIds).append('\n'); //$NON-NLS-1$
		for (final Map.Entry<String, String> entry : lines.entrySet()) {
			result.append(entry.getKey()).append(' ').append(entry.getValue()).append('\n');
		}
		return result.append(unidentified).toString();
	}

	/** Gives the id of an element, or {@code null}. */
	public interface IdFunction {
		/**
		 * @param element an element
		 * @return its id, or {@code null} if it has none
		 */
		String idOf(EObject element);
	}

	private static String line(EObject element, IdFunction ids) {
		final StringBuilder line = new StringBuilder(element.eClass().getName());
		final EObject container = element.eContainer();
		if (container != null) {
			final EReference feature = element.eContainmentFeature();
			line.append(" in ").append(ids.idOf(container)).append('.').append(feature.getName()); //$NON-NLS-1$
		}
		for (final EStructuralFeature feature : element.eClass().getEAllStructuralFeatures()) {
			if (feature.isDerived() || feature.isTransient() || feature.isVolatile()
				|| feature instanceof EReference && ((EReference) feature).isContainer()) {
				continue;
			}
			line.append(' ').append(feature.getName()).append('=').append(render(element.eGet(feature), ids));
		}
		return line.toString();
	}

	private static String render(Object value, IdFunction ids) {
		if (value instanceof EObject) {
			return "#" + ids.idOf((EObject) value); //$NON-NLS-1$
		}
		if (value instanceof FeatureMap.Entry) {
			final FeatureMap.Entry entry = (FeatureMap.Entry) value;
			return entry.getEStructuralFeature().getName() + ':' + render(entry.getValue(), ids);
		}
		if (value instanceof Collection<?>) {
			final StringBuilder list = new StringBuilder("["); //$NON-NLS-1$
			for (final Object item : (Collection<?>) value) {
				if (list.length() > 1) {
					list.append(',');
				}
				list.append(render(item, ids));
			}
			return list.append(']').toString();
		}
		return String.valueOf(value);
	}

	private static List<EObject> containedElements(Project project) {
		final List<EObject> elements = new ArrayList<EObject>();
		for (final EObject root : project.getModelElements()) {
			final Iterator<EObject> all = all(root);
			while (all.hasNext()) {
				elements.add(all.next());
			}
		}
		return elements;
	}

	/** The element and its contents, without contents of transient containment features. */
	private static Iterator<EObject> all(final EObject root) {
		final List<EObject> result = new ArrayList<EObject>();
		result.add(root);
		final TreeIterator<EObject> contents = root.eAllContents();
		while (contents.hasNext()) {
			final EObject next = contents.next();
			if (!FeatureMaps.isSavedInContainer(next)) {
				contents.prune();
				continue;
			}
			result.add(next);
		}
		return result.iterator();
	}

	@SuppressWarnings("unchecked")
	private static List<EObject> values(EObject element, EReference reference) {
		final Object value = element.eGet(reference, false);
		if (value == null) {
			return Collections.emptyList();
		}
		if (reference.isMany()) {
			return (List<EObject>) value;
		}
		return Collections.singletonList((EObject) value);
	}

	private static String describe(EObject element) {
		if (element == null) {
			return "nothing"; //$NON-NLS-1$
		}
		final StringBuilder description = new StringBuilder(element.eClass().getName());
		for (final EAttribute attribute : element.eClass().getEAllAttributes()) {
			if ("name".equals(attribute.getName()) && !attribute.isMany()) { //$NON-NLS-1$
				description.append(" '").append(element.eGet(attribute)).append('\''); //$NON-NLS-1$
			}
		}
		return description.append('@').append(Integer.toHexString(System.identityHashCode(element))).toString();
	}

	private static String first(Collection<String> values) {
		final Iterator<String> iterator = values.iterator();
		return iterator.hasNext() ? iterator.next() + (values.size() > 1 ? ", ..." : "") : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	private static void add(List<String> violations, String violation) {
		if (violations.size() < MAX_VIOLATIONS) {
			violations.add(violation);
		} else if (violations.size() == MAX_VIOLATIONS) {
			violations.add("..."); //$NON-NLS-1$
		}
	}
}
