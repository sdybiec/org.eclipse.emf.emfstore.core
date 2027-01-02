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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapValue;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.SingleReferenceOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;

/**
 * A model of what an update with "mine wins" must produce, independent of EMFStore's conflict detection and merge.
 * <p>
 * It looks at four properties of each element: whether it exists, its container (container and containment
 * feature), its description and its single {@code reference}. The client's local operations say which of these it
 * changed. The expected result of an update is the server's new version with the client's values for exactly those
 * properties put over it. An element is left out of the comparison when that rule does not say what must happen:
 * when the client changed an element the server no longer has, when the result would point to an element that is
 * missing, or when containers form a cycle; and so are the elements inside it.
 */
final class ReferenceModel {

	static final String EXISTS = "exists"; //$NON-NLS-1$
	static final String CONTAINER = "container"; //$NON-NLS-1$
	static final String DESCRIPTION = "description"; //$NON-NLS-1$
	static final String REFERENCE = "reference"; //$NON-NLS-1$
	/** Changed in a feature the model does not track; decides nothing but marks a change. */
	static final String OTHER = "other"; //$NON-NLS-1$
	static final String ROOT = "root"; //$NON-NLS-1$

	/** The properties of every element, by element id; each element's map has its container, description and reference. */
	private final Map<String, Map<String, String>> elements;
	/** Every element's cross-references, to any feature; not compared, only used to find undecided deletions. */
	private final Map<String, Set<String>> links;

	ReferenceModel(Map<String, Map<String, String>> elements, Map<String, Set<String>> links) {
		this.elements = elements;
		this.links = links;
	}

	/**
	 * @param project a project
	 * @return the properties of its elements
	 */
	static ReferenceModel of(Project project) {
		final Map<String, Map<String, String>> elements = new TreeMap<String, Map<String, String>>();
		final Map<String, Set<String>> links = new TreeMap<String, Set<String>>();
		for (final EObject root : project.getModelElements()) {
			add(project, root, elements, links);
			for (final Iterator<EObject> it = root.eAllContents(); it.hasNext();) {
				add(project, it.next(), elements, links);
			}
		}
		return new ReferenceModel(elements, links);
	}

	/** @return the properties of every element, by element id */
	Map<String, Map<String, String>> elements() {
		return Collections.unmodifiableMap(elements);
	}

	private static void add(Project project, EObject element, Map<String, Map<String, String>> elements,
		Map<String, Set<String>> links) {
		final ModelElementId id = project.getModelElementId(element);
		if (id == null || !(element instanceof TestElement)) {
			return;
		}
		final Set<String> targets = new TreeSet<String>();
		for (final EObject target : element.eCrossReferences()) {
			targets.add(idOf(project, target));
		}
		links.put(id.getId(), targets);
		final Map<String, String> properties = new TreeMap<String, String>();
		final EObject container = element.eContainer();
		properties.put(CONTAINER, container == null || container instanceof Project ? ROOT
			: idOf(project, container) + "." + element.eContainmentFeature().getName()); //$NON-NLS-1$
		final TestElement testElement = (TestElement) element;
		properties.put(DESCRIPTION, String.valueOf(testElement.getDescription()));
		properties.put(REFERENCE, testElement.getReference() == null ? "null" //$NON-NLS-1$
			: idOf(project, testElement.getReference()));
		elements.put(id.getId(), properties);
	}

	private static String idOf(Project project, EObject element) {
		final ModelElementId id = project.getModelElementId(element);
		return id == null ? "?" : id.getId(); //$NON-NLS-1$
	}

	/**
	 * The properties each of a project space's local operations changes: operation identifier to element id to
	 * property names.
	 *
	 * @param projectSpace the project space
	 * @return the changed properties, in the order of the operations
	 */
	static Map<String, Map<String, Set<String>>> changedLocally(ProjectSpace projectSpace) {
		final Map<String, Map<String, Set<String>>> byOperation = new LinkedHashMap<String, Map<String, Set<String>>>();
		final ESCloseableIterable<AbstractOperation> operations = projectSpace.getLocalChangePackage().operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				final Map<String, Set<String>> changed = new TreeMap<String, Set<String>>();
				collect(operation, changed);
				byOperation.put(operation.getIdentifier(), changed);
			}
		} finally {
			operations.close();
		}
		return byOperation;
	}

	/**
	 * Joins the properties changed by local operations, leaving out operations the server already has: a commit
	 * whose answer was lost, or that a crash kept from being saved, leaves them both local and on the server.
	 *
	 * @param byOperation the result of {@link #changedLocally(ProjectSpace)}
	 * @param onServer identifiers of operations the server has
	 * @return element id to changed property names
	 */
	static Map<String, Set<String>> join(Map<String, Map<String, Set<String>>> byOperation, Set<String> onServer) {
		final Map<String, Set<String>> joined = new TreeMap<String, Set<String>>();
		for (final Map.Entry<String, Map<String, Set<String>>> entry : byOperation.entrySet()) {
			if (onServer.contains(entry.getKey())) {
				continue;
			}
			for (final Map.Entry<String, Set<String>> element : entry.getValue().entrySet()) {
				Set<String> properties = joined.get(element.getKey());
				if (properties == null) {
					properties = new TreeSet<String>();
					joined.put(element.getKey(), properties);
				}
				properties.addAll(element.getValue());
			}
		}
		return joined;
	}

	private static void collect(AbstractOperation operation, Map<String, Set<String>> changed) {
		if (operation instanceof CompositeOperation) {
			for (final AbstractOperation sub : ((CompositeOperation) operation).getSubOperations()) {
				collect(sub, changed);
			}
			return;
		}
		if (operation instanceof CreateDeleteOperation) {
			final CreateDeleteOperation createDelete = (CreateDeleteOperation) operation;
			mark(changed, createDelete.getModelElementId(), EXISTS);
			mark(changed, createDelete.getModelElementId(), CONTAINER);
			for (final ModelElementId id : createDelete.getEObjectToIdMap().values()) {
				mark(changed, id, EXISTS);
				mark(changed, id, CONTAINER);
			}
			for (final AbstractOperation sub : createDelete.getSubOperations()) {
				collect(sub, changed);
			}
			return;
		}
		if (!(operation instanceof FeatureOperation)) {
			return;
		}
		final String featureName = ((FeatureOperation) operation).getFeatureName();
		// any change to an element, or to a reference to it, counts when the other side deleted it
		mark(changed, operation.getModelElementId(), OTHER);
		for (final ModelElementId id : referenced(operation)) {
			mark(changed, id, OTHER);
		}
		if ("modelElements".equals(featureName)) { //$NON-NLS-1$
			// the project's top level
			for (final ModelElementId id : referenced(operation)) {
				mark(changed, id, CONTAINER);
			}
			return;
		}
		if (operation instanceof FeatureMapOperation) {
			final FeatureMapOperation map = (FeatureMapOperation) operation;
			final List<FeatureMapValue> values = new ArrayList<FeatureMapValue>(map.getOldValues());
			values.addAll(map.getNewValues());
			for (final FeatureMapValue value : values) {
				if (value.getElementId() != null) {
					mark(changed, value.getElementId(), value.isContainment() ? CONTAINER : OTHER);
				}
			}
			return;
		}
		final EStructuralFeature feature = TestmodelPackage.Literals.TEST_ELEMENT.getEStructuralFeature(featureName);
		if (DESCRIPTION.equals(featureName)) {
			mark(changed, operation.getModelElementId(), DESCRIPTION);
		} else if (REFERENCE.equals(featureName)) {
			mark(changed, operation.getModelElementId(), REFERENCE);
		} else if (feature instanceof EReference && ((EReference) feature).isContainment()) {
			// the elements put into or taken out of the container
			for (final ModelElementId id : referenced(operation)) {
				mark(changed, id, CONTAINER);
			}
		} else if (feature instanceof EReference && ((EReference) feature).isContainer()) {
			mark(changed, operation.getModelElementId(), CONTAINER);
		}
	}

	private static List<ModelElementId> referenced(AbstractOperation operation) {
		final List<ModelElementId> ids = new ArrayList<ModelElementId>();
		if (operation instanceof SingleReferenceOperation) {
			final SingleReferenceOperation single = (SingleReferenceOperation) operation;
			if (single.getOldValue() != null) {
				ids.add(single.getOldValue());
			}
			if (single.getNewValue() != null) {
				ids.add(single.getNewValue());
			}
		} else if (operation instanceof MultiReferenceOperation) {
			ids.addAll(((MultiReferenceOperation) operation).getReferencedModelElements());
		}
		return ids;
	}

	private static void mark(Map<String, Set<String>> changed, ModelElementId id, String property) {
		if (id != null) {
			mark(changed, id.getId(), property);
		}
	}

	private static void mark(Map<String, Set<String>> changed, String id, String property) {
		Set<String> properties = changed.get(id);
		if (properties == null) {
			properties = new TreeSet<String>();
			changed.put(id, properties);
		}
		properties.add(property);
	}

	/**
	 * Leaves out the properties that local operations changed and changed back. Merging by property compares versions,
	 * so such a property is not changed.
	 *
	 * @param changed the properties changed by local operations
	 * @param base the version the client started from
	 * @param local the client's version
	 * @return the properties that differ between the two versions, and changes to features not tracked
	 */
	static Map<String, Set<String>> netChanges(Map<String, Set<String>> changed, ReferenceModel base,
		ReferenceModel local) {
		final Map<String, Set<String>> result = new TreeMap<String, Set<String>>();
		for (final Map.Entry<String, Set<String>> entry : changed.entrySet()) {
			final Map<String, String> before = base.elements.get(entry.getKey());
			final Map<String, String> after = local.elements.get(entry.getKey());
			final Set<String> properties = new TreeSet<String>();
			if (before == null != (after == null)) {
				properties.addAll(entry.getValue());
			} else if (before != null) {
				for (final String property : after.keySet()) {
					if (!String.valueOf(before.get(property)).equals(String.valueOf(after.get(property)))) {
						properties.add(property);
					}
				}
				if (entry.getValue().contains(OTHER)) {
					properties.add(OTHER);
				}
			}
			if (!properties.isEmpty()) {
				result.put(entry.getKey(), properties);
			}
		}
		return result;
	}

	/** Whether an element is at the top level because an undecided one kept its place, which has room for one. */
	private static boolean isPlaceKept(Map<String, String> wanted, Map<String, String> got, ReferenceModel actual,
		Set<String> undecided) {
		if (wanted == null || got == null || !ROOT.equals(got.get(CONTAINER))) {
			return false;
		}
		final String place = wanted.get(CONTAINER);
		final int dot = place.indexOf('.');
		final EStructuralFeature feature = dot < 0 ? null
			: TestmodelPackage.Literals.TEST_ELEMENT.getEStructuralFeature(place.substring(dot + 1));
		// a feature of no TestElement is one of a feature map, which has room for many
		if (feature == null || feature.isMany()) {
			return false;
		}
		for (final String id : undecided) {
			final Map<String, String> occupant = actual.elements.get(id);
			if (occupant != null && place.equals(occupant.get(CONTAINER))) {
				final Map<String, String> placed = new TreeMap<String, String>(got);
				placed.put(CONTAINER, place);
				return placed.equals(wanted);
			}
		}
		return false;
	}

	/**
	 * Puts the client's values for the properties it changed over this model, the server's new version.
	 *
	 * @param local the client's model before the update
	 * @param changed the properties the client changed
	 * @param unclear receives the elements whose result the rule does not decide
	 * @return the expected result of the update
	 */
	ReferenceModel withLocalChanges(ReferenceModel local, Map<String, Set<String>> changed, Set<String> unclear) {
		final Map<String, Map<String, String>> result = new TreeMap<String, Map<String, String>>();
		for (final Map.Entry<String, Map<String, String>> entry : elements.entrySet()) {
			result.put(entry.getKey(), new TreeMap<String, String>(entry.getValue()));
		}
		for (final Map.Entry<String, Set<String>> entry : changed.entrySet()) {
			final String id = entry.getKey();
			final Map<String, String> mine = local.elements.get(id);
			if (entry.getValue().contains(EXISTS)) {
				if (mine == null) {
					result.remove(id);
				} else {
					result.put(id, new TreeMap<String, String>(mine));
				}
				continue;
			}
			final Map<String, String> theirs = result.get(id);
			if (mine == null || theirs == null) {
				// changed here and gone there, or the other way round
				unclear.add(id);
				continue;
			}
			for (final String property : entry.getValue()) {
				if (!OTHER.equals(property)) {
					theirs.put(property, mine.get(property));
				}
			}
		}
		final ReferenceModel expected = new ReferenceModel(result, links);
		expected.markDangling(unclear);
		local.markKeptDeletions(this, changed, unclear);
		return expected;
	}

	/**
	 * EMFStore decides conflicts between whole operations: an incoming deletion is one operation for the deleted
	 * element, its contents and the references to and from them. When a local change touches any element of it,
	 * "mine wins" rejects the whole deletion. Which elements then survive is EMFStore's choice, not this model's, so
	 * every element of such a deletion is undecided.
	 *
	 * @param theirs the server's version
	 */
	private void markKeptDeletions(ReferenceModel theirs, Map<String, Set<String>> changed, Set<String> unclear) {
		for (final String id : elements.keySet()) {
			if (theirs.elements.containsKey(id) || changed.containsKey(id)) {
				continue;
			}
			// deleted there and not changed here: undecided if a change here touches it or what it links to
			final Set<String> deleted = new HashSet<String>(inside(Collections.singleton(id)));
			deleted.add(id);
			for (final String member : deleted) {
				final Set<String> targets = links.get(member);
				if (changed.containsKey(member) || targets != null && !Collections.disjoint(targets,
					changed.keySet())) {
					unclear.addAll(deleted);
					break;
				}
			}
		}
	}

	/**
	 * Marks elements whose container or reference is missing, elements on a container cycle, and elements that share
	 * a single-valued containment: putting both values over each other cannot decide which one stays.
	 */
	private void markDangling(Set<String> unclear) {
		final Map<String, List<String>> slots = new TreeMap<String, List<String>>();
		for (final Map.Entry<String, Map<String, String>> entry : elements.entrySet()) {
			final String container = entry.getValue().get(CONTAINER);
			final int dot = container.indexOf('.');
			final EStructuralFeature feature = dot < 0 ? null
				: TestmodelPackage.Literals.TEST_ELEMENT.getEStructuralFeature(container.substring(dot + 1));
			if (feature != null && !feature.isMany()) {
				List<String> occupants = slots.get(container);
				if (occupants == null) {
					occupants = new ArrayList<String>();
					slots.put(container, occupants);
				}
				occupants.add(entry.getKey());
			}
		}
		for (final List<String> occupants : slots.values()) {
			if (occupants.size() > 1) {
				unclear.addAll(occupants);
			}
		}
		for (final Map.Entry<String, Map<String, String>> entry : elements.entrySet()) {
			final String container = entry.getValue().get(CONTAINER);
			final String reference = entry.getValue().get(REFERENCE);
			if (!ROOT.equals(container) && !elements.containsKey(containerId(container))
				|| !"null".equals(reference) && !elements.containsKey(reference)) { //$NON-NLS-1$
				unclear.add(entry.getKey());
			}
			final Set<String> seen = new HashSet<String>();
			String current = entry.getKey();
			while (current != null && seen.add(current)) {
				final Map<String, String> properties = elements.get(current);
				current = properties == null || ROOT.equals(properties.get(CONTAINER)) ? null
					: containerId(properties.get(CONTAINER));
			}
			if (current != null && elements.containsKey(current)) {
				unclear.addAll(seen);
			}
		}
	}

	private static String containerId(String container) {
		final int dot = container.indexOf('.');
		return dot < 0 ? container : container.substring(0, dot);
	}

	/**
	 * Compares this expected model with the actual one, leaving out unclear elements and the elements inside them,
	 * in either model.
	 * <p>
	 * EMFStore decides conflicts between whole operations, and an operation involves more than one element: its
	 * element and the elements it refers to. So "mine wins" may also keep the local value of a property this client
	 * did not change, when the incoming change to it conflicts with a local change to an element involved in it.
	 * Where an element, or an element its values point to, was changed locally, the local value is accepted too. A
	 * property this client changed must always have the local value, and every other property the server's.
	 *
	 * @param actual the client's model after the update
	 * @param unclear the elements to leave out
	 * @param local the client's model before the update
	 * @param changed the properties the client changed
	 * @return the differences, or {@code null}
	 */
	String compare(ReferenceModel actual, Set<String> unclear, ReferenceModel local, Map<String, Set<String>> changed) {
		final Set<String> skipped = new HashSet<String>(unclear);
		skipped.addAll(inside(unclear));
		skipped.addAll(actual.inside(unclear));
		final Set<String> ids = new TreeSet<String>(elements.keySet());
		ids.addAll(actual.elements.keySet());
		// pointing to an undecided element, as to a changed one, lets a value stay local
		final Set<String> involvedIds = new HashSet<String>(changed.keySet());
		involvedIds.addAll(skipped);
		final StringBuilder differences = new StringBuilder();
		int count = 0;
		for (final String id : ids) {
			if (skipped.contains(id)) {
				continue;
			}
			final Map<String, String> wanted = elements.get(id);
			final Map<String, String> got = actual.elements.get(id);
			final Map<String, String> mine = local.elements.get(id);
			if (accepted(id, wanted, got, mine, changed, involvedIds)
				|| isPlaceKept(wanted, got, actual, skipped)) {
				continue;
			}
			if (count++ < 5) {
				differences.append("\n  ").append(id).append(": expected ") //$NON-NLS-1$ //$NON-NLS-2$
					.append(wanted == null ? "absent" : wanted).append(", got ") //$NON-NLS-1$ //$NON-NLS-2$
					.append(got == null ? "absent" : got).append(", local ") //$NON-NLS-1$ //$NON-NLS-2$
					.append(mine == null ? "absent" : mine); //$NON-NLS-1$
			}
		}
		return count == 0 ? null : count + " element(s) differ from the reference model" + differences; //$NON-NLS-1$
	}

	private static boolean accepted(String id, Map<String, String> wanted, Map<String, String> got,
		Map<String, String> mine, Map<String, Set<String>> changedHere, Set<String> involvedIds) {
		if (wanted == null ? got == null : wanted.equals(got)) {
			return true;
		}
		final boolean involved = involvedIds.contains(id) || involves(wanted, involvedIds)
			|| involves(got, involvedIds) || involves(mine, involvedIds);
		if (wanted == null || got == null) {
			// existence differs: only acceptable as the local state of an involved element
			return involved && (got == null ? mine == null : got.equals(mine));
		}
		final Set<String> mineChanged = changedHere.containsKey(id) ? changedHere.get(id)
			: Collections.<String> emptySet();
		for (final String property : wanted.keySet()) {
			final String value = got.get(property);
			if (value == null ? wanted.get(property) == null : value.equals(wanted.get(property))) {
				continue;
			}
			if (mineChanged.contains(property) || !involved) {
				return false;
			}
			// a new element from another client has no local value: it must go where its creator put it
			if (mine == null || !value.equals(mine.get(property))) {
				return false;
			}
		}
		return true;
	}

	/** @return whether a value of these properties points to one of the given elements */
	private static boolean involves(Map<String, String> properties, Set<String> ids) {
		if (properties == null) {
			return false;
		}
		return ids.contains(properties.get(REFERENCE)) || ids.contains(containerId(properties.get(CONTAINER)));
	}

	/** @return the elements contained, at any depth, in the given ones */
	Set<String> inside(Set<String> containers) {
		final Set<String> result = new HashSet<String>();
		for (final String id : elements.keySet()) {
			final Set<String> seen = new HashSet<String>();
			String current = id;
			while (current != null && seen.add(current)) {
				final Map<String, String> properties = elements.get(current);
				current = properties == null || ROOT.equals(properties.get(CONTAINER)) ? null
					: containerId(properties.get(CONTAINER));
				if (current != null && containers.contains(current)) {
					result.add(id);
					break;
				}
			}
		}
		return result;
	}
}
