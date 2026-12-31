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
package org.eclipse.emf.emfstore.internal.server.web;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;

/**
 * Writes elements of a project as JSON. An element is written with everything it holds itself: the values of its
 * attributes, the ids of the elements it refers to and those of the elements it contains, all in their order. A changed
 * element is written in the same way as in the whole project, so a client only ever has to make an element look as
 * described.
 */
final class WebModel {

	private final Project project;

	WebModel(Project project) {
		this.project = project;
	}

	/**
	 * @return the ids of all elements
	 */
	Collection<String> getAllIds() {
		final Set<String> ids = new LinkedHashSet<String>();
		final TreeIterator<EObject> contents = project.eAllContents();
		while (contents.hasNext()) {
			final String id = getId(contents.next());
			if (id == null) {
				// neither it nor what it contains is part of the shared model
				contents.prune();
			} else {
				ids.add(id);
			}
		}
		return ids;
	}

	/**
	 * Names the elements that a client has to bring up to date after some changes.
	 *
	 * @param changes the changes that led to this state of the project
	 * @return the ids of the elements the changes name, whether they still exist or not, and of those that contain them
	 */
	Collection<String> getAffectedIds(List<AbstractChangePackage> changes) {
		final Set<String> ids = new LinkedHashSet<String>();
		for (final AbstractChangePackage changePackage : changes) {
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
		for (final String id : new ArrayList<String>(ids)) {
			final EObject element = getElement(id);
			// an operation that puts an element into its container may only name the element
			final EObject container = element == null ? null : element.eContainer();
			if (container != null && container != project && getId(container) != null) {
				ids.add(getId(container));
			}
		}
		return ids;
	}

	/**
	 * Writes elements, as the inside of a JSON object.
	 *
	 * @param ids the ids of the elements
	 * @param out where to write to
	 * @throws IOException if writing fails
	 */
	void write(Collection<String> ids, Writer out) throws IOException {
		final List<String> deleted = new ArrayList<String>();
		out.write("\"elements\":["); //$NON-NLS-1$
		String separator = "\n"; //$NON-NLS-1$
		for (final String id : ids) {
			final EObject element = getElement(id);
			if (element == null) {
				deleted.add(id);
				continue;
			}
			out.write(separator);
			out.write(Json.write(describe(id, element)));
			separator = ",\n"; //$NON-NLS-1$
		}
		out.write("],\"deleted\":"); //$NON-NLS-1$
		out.write(Json.write(deleted));
	}

	private EObject getElement(String id) {
		final EObject element = project.getIdToEObjectMapping().get(id);
		return element == null || !EcoreUtil.isAncestor(project, element) ? null : element;
	}

	private String getId(EObject element) {
		final ModelElementId id = project.getModelElementId(element);
		return id == null ? null : id.getId();
	}

	private Map<String, Object> describe(String id, EObject element) {
		final Map<String, Object> result = Json.object("id", id, "class", WebMetamodel.getAddress(element.eClass())); //$NON-NLS-1$ //$NON-NLS-2$
		if (element.eContainer() == project) {
			result.put("root", Boolean.TRUE); //$NON-NLS-1$
		}
		final Map<String, Object> values = new LinkedHashMap<String, Object>();
		for (final EStructuralFeature feature : element.eClass().getEAllStructuralFeatures()) {
			if (isWritten(feature) && element.eIsSet(feature)) {
				values.put(feature.getName(), describe(element, feature));
			}
		}
		result.put("values", values); //$NON-NLS-1$
		return result;
	}

	private static boolean isWritten(EStructuralFeature feature) {
		return !feature.isTransient() && !feature.isDerived() && feature.isChangeable()
			&& !(feature instanceof EReference && ((EReference) feature).isContainer());
	}

	private Object describe(EObject element, EStructuralFeature feature) {
		final Object value = element.eGet(feature);
		final List<Object> result = new ArrayList<Object>();
		if (FeatureMapUtil.isFeatureMap(feature)) {
			for (final FeatureMap.Entry entry : (FeatureMap) value) {
				final EStructuralFeature member = entry.getEStructuralFeature();
				final Object described = describeValue(member, entry.getValue());
				if (described != null || entry.getValue() == null) {
					result.add(List.of(getName(element, member), described == null ? Map.of() : described));
				}
			}
		} else if (feature.isMany()) {
			for (final Object member : (Collection<?>) value) {
				final Object described = describeValue(feature, member);
				if (described != null || member == null) {
					result.add(described);
				}
			}
		} else {
			return describeValue(feature, value);
		}
		return result;
	}

	/* The features in a feature map need not belong to the element's own class. */
	private static String getName(EObject owner, EStructuralFeature member) {
		return owner.eClass().getEStructuralFeature(member.getName()) == member ? member.getName()
			: WebMetamodel.getAddress(member);
	}

	private Object describeValue(EStructuralFeature feature, Object value) {
		if (value == null) {
			return null;
		} else if (feature instanceof EAttribute) {
			return EcoreUtil.convertToString((EDataType) feature.getEType(), value);
		}
		final EObject target = (EObject) value;
		final String id = target.eIsProxy() ? null : getId(target);
		if (id != null) {
			return id;
		}
		// contained elements without an id are not shared, and other targets are outside the project
		return ((EReference) feature).isContainment() ? null
			: Json.object("href", EcoreUtil.getURI(target).toString(), //$NON-NLS-1$
				"class", WebMetamodel.getAddress(target.eClass())); //$NON-NLS-1$
	}
}
