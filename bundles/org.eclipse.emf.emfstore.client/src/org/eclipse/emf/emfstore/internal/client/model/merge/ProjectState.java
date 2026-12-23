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
package org.eclipse.emf.emfstore.internal.client.model.merge;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeature;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState;

/**
 * A project's elements read into a {@link SlotState}.
 *
 * @param state the elements' places and values
 * @param objects the elements by id, containers before their contents
 * @param unsupported a feature with a value that the merge does not support, or {@code null}
 */
record ProjectState(SlotState state, Map<String, EObject> objects, String unsupported) {

	/** The value of a feature that is set to {@code null}, which is not the same as unset. */
	static final Object NULL = new Object() {
		@Override
		public String toString() {
			return "null"; //$NON-NLS-1$
		}
	};

	/** An array as an attribute value, compared by its content. */
	record ArrayValue(Object array) {
		@Override
		public boolean equals(Object other) {
			return other instanceof ArrayValue && Objects.deepEquals(array, ((ArrayValue) other).array);
		}

		@Override
		public int hashCode() {
			return array.getClass().hashCode();
		}
	}

	/** The target of a reference to something outside the project, compared by its address if it has one. */
	record OutsideTarget(EObject target) {
		@Override
		public boolean equals(Object other) {
			if (!(other instanceof OutsideTarget)) {
				return false;
			}
			final EObject otherTarget = ((OutsideTarget) other).target;
			return target == otherTarget || address() != null && address().equals(((OutsideTarget) other).address());
		}

		@Override
		public int hashCode() {
			final URI address = address();
			return address == null ? System.identityHashCode(target) : address.hashCode();
		}

		private URI address() {
			return target.eIsProxy() || target.eResource() != null ? EcoreUtil.getURI(target) : null;
		}
	}

	/**
	 * Reads a project.
	 *
	 * @param project the project
	 * @param features the features read
	 * @return its state
	 */
	static ProjectState of(Project project, SlotFeatures features) {
		final Reader reader = new Reader(project, features);
		final List<EObject> roots = new ArrayList<EObject>();
		for (final EObject root : project.getModelElements()) {
			if (reader.id(root) != null) {
				roots.add(root);
			}
		}
		// EMFStore does not record the order of the top-level elements, so clients may differ in it
		Collections.sort(roots, new Comparator<EObject>() {
			public int compare(EObject one, EObject other) {
				return reader.id(one).compareTo(reader.id(other));
			}
		});
		for (final EObject root : roots) {
			reader.builder.root(reader.id(root));
			reader.addWithContents(root);
		}
		for (final Map.Entry<String, EObject> entry : reader.objects.entrySet()) {
			reader.addValues(entry.getKey(), entry.getValue());
		}
		return new ProjectState(reader.builder.build(), reader.objects, reader.unsupported);
	}

	/** Shares the data of the elements that are the same in another version. */
	ProjectState sharedWith(ProjectState other) {
		return new ProjectState(state.sharedWith(other.state), objects, unsupported);
	}

	/**
	 * @param value a value from a state
	 * @return the attribute value it stands for
	 */
	static Object attributeValue(Object value) {
		return value == NULL ? null : value instanceof ArrayValue ? ((ArrayValue) value).array : value;
	}

	static Object fromAttribute(Object value) {
		return value == null ? NULL : value.getClass().isArray() ? new ArrayValue(value) : value;
	}

	/** Reads one project. */
	private static final class Reader {
		private final Project project;
		private final SlotFeatures features;
		private final Map<String, EObject> objects = new LinkedHashMap<String, EObject>();
		/** The ids of the project's elements. Asking the project for each one takes several times as long. */
		private final Map<EObject, String> ids = new IdentityHashMap<EObject, String>();
		private final SlotState.Builder builder = new SlotState.Builder();
		private String unsupported;

		Reader(Project project, SlotFeatures features) {
			this.project = project;
			this.features = features;
			for (final Map.Entry<String, EObject> entry : project.getIdToEObjectMapping().entrySet()) {
				ids.put(entry.getValue(), entry.getKey());
			}
		}

		String id(EObject element) {
			final String known = ids.get(element);
			if (known != null) {
				return known;
			}
			final ModelElementId id = project.contains(element) ? project.getModelElementId(element) : null;
			return id == null ? null : id.getId();
		}

		void addWithContents(EObject element) {
			final String id = id(element);
			objects.put(id, element);
			for (final SlotFeatures.Entry entry : features.entries(element.eClass())) {
				final SlotFeature feature = entry.slotFeature();
				if (feature.kind() == SlotFeature.Kind.CONTAINS_MANY) {
					if (!element.eIsSet(entry.feature())) {
						continue;
					}
					for (final Object child : (Collection<?>) element.eGet(entry.feature())) {
						addContained((EObject) child, id, feature);
					}
				} else if (feature.kind() == SlotFeature.Kind.CONTAINS_ONE) {
					final Object child = element.eGet(entry.feature());
					if (child != null) {
						addContained((EObject) child, id, feature);
					}
				} else if (feature.kind() == SlotFeature.Kind.ENTRIES && element.eIsSet(entry.feature())) {
					for (final FeatureMap.Entry mapEntry : (FeatureMap) element.eGet(entry.feature())) {
						if (FeatureMaps.isContainment(mapEntry) && mapEntry.getValue() != null) {
							addContained((EObject) mapEntry.getValue(), id,
								features.entry(feature, mapEntry.getEStructuralFeature()));
						}
					}
				}
			}
		}

		private void addContained(EObject child, String container, SlotFeature feature) {
			final String id = id(child);
			if (id != null) {
				builder.contained(id, container, feature);
				addWithContents(child);
			}
		}

		void addValues(String id, EObject element) {
			for (final EStructuralFeature feature : features.unsupported(element.eClass())) {
				if (element.eIsSet(feature)) {
					unsupported = element.eClass().getName() + "." + feature.getName(); //$NON-NLS-1$
				}
			}
			for (final SlotFeatures.Entry entry : features.entries(element.eClass())) {
				final SlotFeature slotFeature = entry.slotFeature();
				final EStructuralFeature feature = entry.feature();
				switch (slotFeature.kind()) {
				case VALUE:
					if (element.eIsSet(feature)) {
						final Object value = element.eGet(feature);
						if (!slotFeature.reference()) {
							builder.value(id, slotFeature, fromAttribute(value));
						} else if (value != null) {
							builder.value(id, slotFeature, fromReference((EObject) value));
						}
					}
					break;
				case MEMBERS:
				case LIST:
				case OPPOSITE_MANY:
					if (!element.eIsSet(feature)) {
						break;
					}
					final List<Object> members = new ArrayList<Object>();
					for (final Object member : (Collection<?>) element.eGet(feature)) {
						final Object value = slotFeature.reference() ? fromReference((EObject) member)
							: fromAttribute(member);
						// only elements of the project can refer back
						if (slotFeature.kind() != SlotFeature.Kind.OPPOSITE_MANY || value instanceof String) {
							members.add(value);
						}
					}
					builder.list(id, slotFeature, members);
					break;
				case ENTRIES:
					if (element.eIsSet(feature)) {
						addEntries(id, element, slotFeature, feature);
					}
					break;
				default:
					break;
				}
			}
		}

		private void addEntries(String id, EObject element, SlotFeature slotFeature, EStructuralFeature map) {
			for (final FeatureMap.Entry entry : (FeatureMap) element.eGet(map)) {
				if (!SlotFeatures.isSupportedEntry(element, entry.getEStructuralFeature())) {
					unsupported = element.eClass().getName() + "." + entry.getEStructuralFeature().getName(); //$NON-NLS-1$
				}
			}
			builder.list(id, slotFeature, features.mapEntries(element, map, slotFeature,
				new BiFunction<EStructuralFeature, Object, Object>() {
					public Object apply(EStructuralFeature feature, Object value) {
						return feature instanceof EReference && value != null ? fromReference((EObject) value)
							: fromAttribute(value);
					}
				}));
		}

		private Object fromReference(EObject target) {
			final String id = id(target);
			return id == null ? new OutsideTarget(target) : id;
		}
	}
}
