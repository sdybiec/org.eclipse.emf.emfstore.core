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
package org.eclipse.emf.emfstore.internal.server.merge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;

import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.merge.ProjectState.OutsideTarget;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState.Place;

/**
 * Turns a project from one state into another, changing only what differs.
 */
public class ProjectWriter {

	private final Project project;
	private final SlotFeatures features;
	private final Map<String, EClass> classes;
	private final SlotState from;
	private final SlotState to;
	/** The elements created, by id. */
	private final Map<String, EObject> createdObjects = new HashMap<String, EObject>();
	/** The elements each element contains in the target state, by container and feature, in order. */
	private final Map<String, Map<SlotFeature, List<Object>>> contents = //
		new HashMap<String, Map<SlotFeature, List<Object>>>();

	/**
	 * @param project the project
	 * @param features the features
	 * @param classes the class of every element, by id
	 * @param from the project's state; elements left out here and in the target state stay as they are
	 * @param to the target state
	 */
	public ProjectWriter(Project project, SlotFeatures features, Map<String, EClass> classes, SlotState from,
		SlotState to) {
		this.project = project;
		this.features = features;
		this.classes = classes;
		this.from = from;
		this.to = to;
	}

	/** Changes the project. */
	public void write() {
		for (final String id : to.elements()) {
			final Place place = to.place(id);
			for (final SlotFeature feature : to.features(id)) {
				if (feature.kind() == SlotFeature.Kind.CONTAINS_MANY) {
					contents(id).put(feature, to.list(id, feature));
				} else if (feature.kind() == SlotFeature.Kind.ENTRIES) {
					contents(id).put(feature, to.list(id, feature));
				}
			}
			if (place.container() != null && place.feature().kind() == SlotFeature.Kind.CONTAINS_ONE) {
				contents(place.container()).put(place.feature(), Collections.<Object> singletonList(id));
			}
		}
		// From the top down: a container is where it belongs before its contents are put there, so no element is ever
		// put inside itself.
		for (final Object root : to.roots()) {
			place((String) root, null, null, null, null);
		}
		for (final String id : to.elements()) {
			if (!to.isSame(id, from)) {
				writeValues(id);
			}
		}
		for (final String id : to.elements()) {
			if (!to.isSame(id, from)) {
				writeOrders(id);
			}
		}
		// containers come first, and take their contents with them
		for (final String id : from.elements()) {
			final EObject element = object(id);
			if (!to.exists(id) && project.contains(element)) {
				delete(element);
			}
		}
	}

	/** Finds an element of the project, which may be one the states leave out because the merge does not change it. */
	/**
	 * Called for a new element that has its ids, attributes and new contents, before it is put into its place.
	 *
	 * @param element the element
	 */
	protected void created(EObject element) {
		// nothing to do
	}

	/**
	 * Deletes an element with its contents.
	 *
	 * @param element the element
	 */
	protected void delete(EObject element) {
		EcoreUtil.remove(element);
	}

	private EObject object(Object id) {
		final EObject element = createdObjects.get(id);
		return element != null ? element : project.getIdToEObjectMapping().get(id);
	}

	private boolean isPresent(Object id) {
		return object(id) != null;
	}

	private Map<SlotFeature, List<Object>> contents(String id) {
		Map<SlotFeature, List<Object>> result = contents.get(id);
		if (result == null) {
			result = new LinkedHashMap<SlotFeature, List<Object>>();
			contents.put(id, result);
		}
		return result;
	}

	// ---- places ----

	private void place(String id, EObject container, EStructuralFeature feature, EStructuralFeature store,
		EObject predecessor) {
		final EObject element = object(id);
		if (element == null) {
			final Map<EObject, ModelElementId> ids = new LinkedHashMap<EObject, ModelElementId>();
			final EObject created = create(id, ids);
			project.allocateModelElementIds(ids);
			created(created);
			put(created, container, feature, store, predecessor);
		} else if (container == null ? element.eContainer() != project
			: element.eContainer() != container || element.eContainingFeature() != feature) {
			put(element, container, feature, store, predecessor);
		}
		final Map<SlotFeature, List<Object>> children = contents.get(id);
		if (children == null) {
			return;
		}
		for (final Map.Entry<SlotFeature, List<Object>> entry : children.entrySet()) {
			EObject previous = null;
			for (final Object child : entry.getValue()) {
				final SlotFeature.Entry mapEntry = child instanceof SlotFeature.Entry ? (SlotFeature.Entry) child : null;
				if (mapEntry != null && !mapEntry.isContainment()) {
					continue;
				}
				final Object childId = mapEntry == null ? child : mapEntry.value();
				place((String) childId, object(id),
					features.feature(mapEntry == null ? entry.getKey() : mapEntry.feature()),
					mapEntry == null ? null : features.feature(entry.getKey()), previous);
				previous = object(childId);
			}
		}
	}

	private void put(EObject element, EObject container, EStructuralFeature feature, EStructuralFeature store,
		EObject predecessor) {
		if (container == null) {
			project.getModelElements().add(element);
		} else if (store != null) {
			if (element.eContainer() == container) {
				// it changes its feature, maybe within the same map
				project.getModelElements().add(element);
			}
			final FeatureMap map = (FeatureMap) container.eGet(store);
			int index = 0;
			for (int i = 0; i < map.size(); i++) {
				if (predecessor != null && map.getValue(i) == predecessor) {
					index = i + 1;
				}
			}
			map.add(index, FeatureMapUtil.createEntry(feature, element));
		} else if (feature.isMany()) {
			insert(list(container, feature), element, predecessor);
		} else {
			final EObject occupant = (EObject) container.eGet(feature);
			if (occupant != null) {
				// it has its own place, which it gets later, or is deleted at the end
				project.getModelElements().add(occupant);
			}
			container.eSet(feature, element);
		}
	}

	/** Creates an element that the project lacks, with its attributes and those of its contents that it lacks too. */
	private EObject create(String id, Map<EObject, ModelElementId> ids) {
		final EObject element = EcoreUtil.create(classes.get(id));
		createdObjects.put(id, element);
		ids.put(element, ModelUtil.createModelElementId(id));
		for (final SlotFeature slotFeature : to.features(id)) {
			if (slotFeature.reference()) {
				continue;
			}
			if (slotFeature.kind() == SlotFeature.Kind.ENTRIES) {
				final FeatureMap map = (FeatureMap) element.eGet(features.feature(slotFeature));
				for (final Object member : to.list(id, slotFeature)) {
					final SlotFeature.Entry entry = (SlotFeature.Entry) member;
					if (!entry.feature().reference()) {
						map.add(createEntry(entry));
					}
				}
				continue;
			}
			final EStructuralFeature feature = features.feature(slotFeature);
			if (slotFeature.kind() == SlotFeature.Kind.VALUE) {
				element.eSet(feature, ProjectState.attributeValue(to.value(id, slotFeature)));
			} else {
				for (final Object value : to.list(id, slotFeature)) {
					list(element, feature).add(ProjectState.attributeValue(value));
				}
			}
		}
		final Map<SlotFeature, List<Object>> children = contents.get(id);
		if (children != null) {
			for (final Map.Entry<SlotFeature, List<Object>> entry : children.entrySet()) {
				final EStructuralFeature feature = features.feature(entry.getKey());
				for (final Object child : entry.getValue()) {
					if (child instanceof SlotFeature.Entry) {
						final SlotFeature.Entry mapEntry = (SlotFeature.Entry) child;
						if (mapEntry.isContainment() && !isPresent(mapEntry.value())) {
							create((String) mapEntry.value(), ids);
							((FeatureMap) element.eGet(feature)).add(createEntry(mapEntry));
						}
						continue;
					}
					if (isPresent(child)) {
						continue;
					}
					final EObject created = create((String) child, ids);
					if (feature.isMany()) {
						list(element, feature).add(created);
					} else {
						element.eSet(feature, created);
					}
				}
			}
		}
		return element;
	}

	// ---- values ----

	private void writeValues(String id) {
		final EObject element = object(id);
		final Set<SlotFeature> changed = new LinkedHashSet<SlotFeature>(to.features(id));
		if (from.exists(id)) {
			changed.addAll(from.features(id));
		}
		for (final SlotFeature slotFeature : changed) {
			final EStructuralFeature feature = features.feature(slotFeature);
			switch (slotFeature.kind()) {
			case VALUE:
				if (slotFeature.reference()) {
					writeReference(element, feature, to.value(id, slotFeature));
				} else if (from.exists(id)
					&& !Objects.equals(from.value(id, slotFeature), to.value(id, slotFeature))) {
					final Object value = to.value(id, slotFeature);
					if (value == null) {
						element.eUnset(feature);
					} else {
						element.eSet(feature, ProjectState.attributeValue(value));
					}
				}
				break;
			case MEMBERS:
				writeMembers(list(element, feature), values(id, slotFeature));
				break;
			case LIST:
				writeList(list(element, feature), values(id, slotFeature));
				break;
			case ENTRIES:
				writeEntries(element, feature, slotFeature, to.list(id, slotFeature));
				break;
			default:
				// contents are in place, and opposites follow the references
				break;
			}
		}
	}

	private void writeReference(EObject element, EStructuralFeature feature, Object value) {
		final Object current = element.eGet(feature);
		final Object target = value(value, true);
		if (current != target && !(target == null && isToBeDeleted(current))) {
			if (target == null) {
				element.eUnset(feature);
			} else {
				element.eSet(feature, target);
			}
		}
	}

	private void writeMembers(EList<Object> list, List<Object> members) {
		final Set<Object> wanted = new HashSet<Object>(members);
		for (final Object member : new ArrayList<Object>(list)) {
			if (!wanted.contains(member) && !isToBeDeleted(member)) {
				list.remove(member);
			}
		}
		final Set<Object> present = new HashSet<Object>(list);
		Object predecessor = null;
		for (final Object member : members) {
			if (present.add(member)) {
				insert(list, member, predecessor);
			}
			predecessor = member;
		}
	}

	private static void writeList(EList<Object> list, List<Object> values) {
		int start = 0;
		while (start < list.size() && start < values.size() && Objects.equals(list.get(start), values.get(start))) {
			start++;
		}
		int end = 0;
		while (end < list.size() - start && end < values.size() - start
			&& Objects.equals(list.get(list.size() - 1 - end), values.get(values.size() - 1 - end))) {
			end++;
		}
		for (int i = list.size() - end - 1; i >= start; i--) {
			list.remove(i);
		}
		for (int i = start; i < values.size() - end; i++) {
			list.add(i, values.get(i));
		}
	}

	/** The references to an element that is deleted at the end go away, and are recorded, with its deletion. */
	/** Removes and adds entries; those that contain elements are in place. */
	private void writeEntries(EObject element, EStructuralFeature feature, SlotFeature slotFeature,
		List<Object> entries) {
		final FeatureMap map = (FeatureMap) element.eGet(feature);
		final List<Object> current = entries(element, feature, slotFeature);
		final Set<Object> wanted = new HashSet<Object>(entries);
		for (int i = current.size() - 1; i >= 0; i--) {
			if (!((SlotFeature.Entry) current.get(i)).isContainment() && !wanted.contains(current.get(i))
				&& !isToBeDeleted(map.getValue(i))) {
				map.remove(i);
				current.remove(i);
			}
		}
		Object predecessor = null;
		for (final Object member : entries) {
			final SlotFeature.Entry entry = (SlotFeature.Entry) member;
			if (!entry.isContainment() && !current.contains(entry)) {
				final int index = predecessor == null ? 0 : current.indexOf(predecessor) + 1;
				map.add(index, createEntry(entry));
				current.add(index, entry);
			}
			predecessor = entry;
		}
	}

	private List<Object> entries(EObject element, EStructuralFeature feature, SlotFeature slotFeature) {
		return features.mapEntries(element, feature, slotFeature, new BiFunction<EStructuralFeature, Object, Object>() {
			public Object apply(EStructuralFeature entryFeature, Object value) {
				if (!(entryFeature instanceof EReference) || value == null) {
					return ProjectState.fromAttribute(value);
				}
				final EObject target = (EObject) value;
				final ModelElementId id = project.contains(target) ? project.getModelElementId(target) : null;
				return id == null ? new OutsideTarget(target) : id.getId();
			}
		});
	}

	private FeatureMap.Entry createEntry(SlotFeature.Entry entry) {
		return FeatureMapUtil.createEntry(features.feature(entry.feature()),
			value(entry.value(), entry.feature().reference()));
	}

	private boolean isToBeDeleted(Object target) {
		if (!(target instanceof EObject) || !project.contains((EObject) target)) {
			return false;
		}
		final String id = project.getModelElementId((EObject) target).getId();
		return from.exists(id) && !to.exists(id);
	}

	private List<Object> values(String id, SlotFeature feature) {
		final List<Object> values = new ArrayList<Object>();
		for (final Object value : to.list(id, feature)) {
			values.add(value(value, feature.reference()));
		}
		return values;
	}

	private Object value(Object value, boolean isReference) {
		if (!isReference) {
			return ProjectState.attributeValue(value);
		}
		return value instanceof OutsideTarget ? ((OutsideTarget) value).target() : object(value);
	}

	// ---- orders ----

	private void writeOrders(String id) {
		final EObject element = object(id);
		for (final SlotFeature feature : to.features(id)) {
			if (feature.kind() == SlotFeature.Kind.ENTRIES) {
				final EStructuralFeature mapFeature = features.feature(feature);
				arrange(new Entries((FeatureMap) element.eGet(mapFeature), entries(element, mapFeature, feature)),
					to.list(id, feature));
			} else if (feature.kind() != SlotFeature.Kind.VALUE && feature.kind() != SlotFeature.Kind.LIST) {
				arrange(list(element, features.feature(feature)), values(id, feature));
			}
		}
	}

	/** Puts the members of a list in order with the fewest moves. Other members stay where they are. */
	/** The entries of a feature map in the form the merge knows them. Moving one moves the one in the map. */
	private static final class Entries extends BasicEList<Object> {
		private static final long serialVersionUID = 1L;
		private final transient FeatureMap map;

		Entries(FeatureMap map, List<Object> entries) {
			super(entries);
			this.map = map;
		}

		@Override
		public Object move(int targetIndex, int sourceIndex) {
			map.move(targetIndex, sourceIndex);
			return super.move(targetIndex, sourceIndex);
		}
	}

	static void arrange(EList<Object> list, List<Object> order) {
		final Map<Object, Integer> positions = new HashMap<Object, Integer>();
		for (int i = 0; i < list.size(); i++) {
			positions.put(list.get(i), Integer.valueOf(i));
		}
		final List<Object> present = new ArrayList<Object>(order);
		present.retainAll(positions.keySet());
		final Set<Object> inOrder = longestInOrder(present, positions);
		if (inOrder.size() == present.size()) {
			return;
		}
		Object predecessor = null;
		for (final Object member : present) {
			if (!inOrder.contains(member)) {
				final int index = list.indexOf(member);
				final int previous = predecessor == null ? -1 : list.indexOf(predecessor);
				list.move(index < previous ? previous : previous + 1, index);
			}
			predecessor = member;
		}
	}

	/** Finds the most members whose positions already increase. */
	private static Set<Object> longestInOrder(List<Object> members, Map<Object, Integer> positions) {
		final int[] ends = new int[members.size()];
		final int[] previous = new int[members.size()];
		int length = 0;
		for (int i = 0; i < members.size(); i++) {
			final int position = positions.get(members.get(i)).intValue();
			int low = 0;
			int high = length;
			while (low < high) {
				final int middle = (low + high) / 2;
				if (positions.get(members.get(ends[middle])).intValue() < position) {
					low = middle + 1;
				} else {
					high = middle;
				}
			}
			previous[i] = low == 0 ? -1 : ends[low - 1];
			ends[low] = i;
			length = Math.max(length, low + 1);
		}
		final Set<Object> result = new HashSet<Object>();
		for (int i = length == 0 ? -1 : ends[length - 1]; i >= 0; i = previous[i]) {
			result.add(members.get(i));
		}
		return result;
	}

	private static void insert(EList<Object> list, Object member, Object predecessor) {
		final int index = predecessor == null ? 0 : list.indexOf(predecessor) + 1;
		list.add(index, member);
	}

	@SuppressWarnings("unchecked")
	private static EList<Object> list(EObject element, EStructuralFeature feature) {
		return (EList<Object>) element.eGet(feature);
	}
}
