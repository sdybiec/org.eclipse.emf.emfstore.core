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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EStructuralFeature.Setting;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;

/**
 * A copy of the part of a project that some changes involve, to replay these changes on. Copying the whole project takes
 * most of the time of an update of a large project.
 * <p>
 * The elements that the operations name, and their containers, are complete. The elements next to them are placeholders:
 * they have the class and the id, but no values. A change that reaches a placeholder needs a larger copy, see
 * {@link #getMissed(Collection)}.
 * </p>
 */
final class PartialCopy {

	private final Project project;
	private final Project copy;
	private final Set<String> complete;

	private PartialCopy(Project project, Project copy, Set<String> complete) {
		this.project = project;
		this.copy = copy;
		this.complete = complete;
	}

	/**
	 * Copies the part of a project that some elements need.
	 *
	 * @param project the project
	 * @param ids the elements to copy completely; those not in the project are skipped
	 * @return the copy, or {@code null} if the project cannot be copied in part
	 */
	static PartialCopy of(Project project, Collection<String> ids) {
		if (!(project instanceof IdEObjectCollectionImpl) || !project.getCutElements().isEmpty()) {
			return null;
		}
		final Copier copier = new Copier(project);
		for (final String id : ids) {
			final EObject element = project.getIdToEObjectMapping().get(id);
			if (element != null) {
				copier.addComplete(element);
				// taking an element out of its container changes the container, which the operation need not name
				if (element.eContainer() != null && element.eContainer() != project) {
					copier.addComplete(element.eContainer());
				}
			}
		}
		final Project copy = copier.copyAll();
		final Set<String> complete = new HashSet<String>(ids);
		for (final EObject element : copier.complete) {
			complete.add(copier.id(element));
		}
		return new PartialCopy(project, copy, complete);
	}

	/**
	 * Finds the elements that operations name.
	 *
	 * @param changePackages the operations
	 * @return the ids
	 */
	static Set<String> involved(Collection<AbstractChangePackage> changePackages) {
		final Set<String> ids = new LinkedHashSet<String>();
		for (final AbstractChangePackage changePackage : changePackages) {
			final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
			try {
				for (final AbstractOperation operation : operations.iterable()) {
					for (final ModelElementId id : operation.getAllInvolvedModelElements()) {
						if (id != null) {
							ids.add(id.getId());
						}
					}
				}
			} finally {
				operations.close();
			}
		}
		return ids;
	}

	/** @return the project with only the copied elements */
	Project getProject() {
		return copy;
	}

	/**
	 * @param id an element
	 * @return whether the copy tells how the element is after the changes, if it has it at all
	 */
	boolean isComplete(String id) {
		return complete.contains(id) || !project.getIdToEObjectMapping().containsKey(id);
	}

	/**
	 * Finds the changed elements that were not copied completely, so what became of them cannot be told.
	 *
	 * @param changed the ids of the elements that changed in the copy
	 * @return those to copy completely as well; if there are none, the changes had the same effect as on a complete copy
	 */
	Set<String> getMissed(Collection<String> changed) {
		final Set<String> missed = new LinkedHashSet<String>();
		for (final String id : changed) {
			if (!isComplete(id)) {
				missed.add(id);
			}
		}
		return missed;
	}

	/** Copies some elements completely and makes placeholders for the others that it meets. */
	private static final class Copier extends EcoreUtil.Copier {
		private static final long serialVersionUID = 1L;

		private final transient Project project;
		private final transient Set<EObject> complete = new LinkedHashSet<EObject>();

		Copier(Project project) {
			this.project = project;
		}

		String id(EObject element) {
			return ((IdEObjectCollectionImpl) project).getCachedId(element);
		}

		void addComplete(EObject element) {
			if (!complete.add(element)) {
				return;
			}
			for (final EReference reference : element.eClass().getEAllContainments()) {
				// a map finds its entries by their keys
				if (Map.Entry.class.getName().equals(reference.getEReferenceType().getInstanceClassName())
					&& reference.isMany() && element.eIsSet(reference)) {
					for (final Object entry : (Collection<?>) element.eGet(reference)) {
						addComplete((EObject) entry);
					}
				}
			}
		}

		Project copyAll() {
			for (final EObject element : complete) {
				copy(element);
			}
			for (final EObject element : complete) {
				copyTargets(element);
				copyContainer(element);
			}
			copyReferences();
			final List<EObject> roots = new ArrayList<EObject>();
			final Map<EObject, String> eObjectToId = new LinkedHashMap<EObject, String>();
			final Map<String, EObject> idToEObject = new LinkedHashMap<String, EObject>();
			for (final Map.Entry<EObject, EObject> entry : entrySet()) {
				final EObject element = entry.getKey();
				final EObject copied = entry.getValue();
				if (copied.eContainer() == null) {
					place(element, copied);
				}
				if (copied.eContainer() == null) {
					roots.add(copied);
				}
				final String id = id(element);
				if (id != null) {
					eObjectToId.put(copied, id);
					idToEObject.put(id, copied);
				}
			}
			final Project result = ModelFactory.eINSTANCE.createProject();
			result.getModelElements().addAll(roots);
			result.initMapping(eObjectToId, idToEObject);
			return result;
		}

		/** {@inheritDoc} */
		@Override
		public EObject copy(EObject element) {
			if (element == null || containsKey(element)) {
				return get(element);
			}
			final EObject copied = createCopy(element);
			put(element, copied);
			if (complete.contains(element)) {
				for (final EStructuralFeature feature : element.eClass().getEAllStructuralFeatures()) {
					if (!feature.isChangeable() || feature.isDerived()) {
						continue;
					}
					if (feature instanceof EAttribute) {
						copyAttribute((EAttribute) feature, element, copied);
					} else if (((EReference) feature).isContainment()) {
						copyContainment((EReference) feature, element, copied);
					}
				}
			}
			copyProxyURI(element, copied);
			return copied;
		}

		/** {@inheritDoc} A placeholder gets no values. */
		@Override
		protected Setting getTarget(EStructuralFeature feature, EObject element, EObject copied) {
			return complete.contains(element) ? super.getTarget(feature, element, copied) : null;
		}

		private void copyTargets(EObject element) {
			for (final EStructuralFeature feature : element.eClass().getEAllStructuralFeatures()) {
				if (!feature.isChangeable() || feature.isDerived() || !element.eIsSet(feature)) {
					continue;
				}
				if (FeatureMapUtil.isFeatureMap(feature)) {
					for (final FeatureMap.Entry entry : (FeatureMap) element.eGet(feature)) {
						if (entry.getEStructuralFeature() instanceof EReference) {
							copyTarget(entry.getValue());
						}
					}
				} else if (feature instanceof EReference && !((EReference) feature).isContainment()
					&& !((EReference) feature).isContainer()) {
					final Object value = element.eGet(feature);
					if (feature.isMany()) {
						for (final Object target : (Collection<?>) value) {
							copyTarget(target);
						}
					} else {
						copyTarget(value);
					}
				}
			}
		}

		private void copyTarget(Object target) {
			// a target outside the project is not copied, as in a complete copy
			if (target != null && (id((EObject) target) != null || EcoreUtil.isAncestor(project, (EObject) target))) {
				copy((EObject) target);
			}
		}

		private void copyContainer(EObject element) {
			if (element.eContainer() != null && element.eContainer() != project) {
				copy(element.eContainer());
			}
		}

		/** Puts an element into the placeholder of its container. */
		@SuppressWarnings("unchecked")
		private void place(EObject element, EObject copied) {
			final EObject container = element.eContainer() == null ? null : get(element.eContainer());
			if (container == null) {
				return;
			}
			final EReference reference = element.eContainmentFeature();
			if (FeatureMapUtil.isMany(container, reference)) {
				((Collection<EObject>) container.eGet(reference)).add(copied);
			} else {
				container.eSet(reference, copied);
			}
		}
	}
}
