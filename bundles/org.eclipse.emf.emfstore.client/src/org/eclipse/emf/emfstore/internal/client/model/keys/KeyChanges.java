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
package org.eclipse.emf.emfstore.internal.client.model.keys;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapValue;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceMoveOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceSetOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.SingleReferenceOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;

/**
 * What operations changed that can lead to a duplicate key, by element id and feature name. It needs no model, so the
 * elements may be gone.
 */
final class KeyChanges {

	/**
	 * An element was put into a feature of another.
	 *
	 * @param owner the id of the element with the feature
	 * @param feature the feature's name
	 * @param element the id of the element put there
	 */
	record Link(String owner, String feature, String element) {
	}

	private final Set<String> created = new LinkedHashSet<String>();
	private final Set<Link> links = new LinkedHashSet<Link>();
	private final Map<String, Set<String>> attributes = new LinkedHashMap<String, Set<String>>();

	/** @return the ids of the elements that were created, with their contents */
	Set<String> getCreated() {
		return created;
	}

	/** @return the elements that were put into a feature */
	Set<Link> getLinks() {
		return links;
	}

	/** @return the names of the features without references that were changed, by element id */
	Map<String, Set<String>> getAttributes() {
		return attributes;
	}

	boolean isEmpty() {
		return created.isEmpty() && links.isEmpty() && attributes.isEmpty();
	}

	void add(AbstractChangePackage changePackage) {
		final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				add(operation);
			}
		} finally {
			operations.close();
		}
	}

	private void add(AbstractOperation operation) {
		if (operation instanceof CompositeOperation) {
			for (final AbstractOperation subOperation : ((CompositeOperation) operation).getSubOperations()) {
				add(subOperation);
			}
		} else if (operation instanceof CreateDeleteOperation) {
			final CreateDeleteOperation createDelete = (CreateDeleteOperation) operation;
			if (!createDelete.isDelete()) {
				for (final ModelElementId id : createDelete.getEObjectToIdMap().values()) {
					created.add(id.getId());
				}
			}
			for (final AbstractOperation subOperation : createDelete.getSubOperations()) {
				add(subOperation);
			}
		} else if (operation instanceof FeatureOperation && operation.getModelElementId() != null) {
			addFeature((FeatureOperation) operation, operation.getModelElementId().getId());
		}
	}

	private void addFeature(FeatureOperation operation, String owner) {
		final String feature = operation.getFeatureName();
		if (operation instanceof MultiReferenceMoveOperation) {
			return;
		}
		if (operation instanceof FeatureMapOperation) {
			for (final FeatureMapValue value : ((FeatureMapOperation) operation).getNewValues()) {
				if (value.getElementId() == null) {
					addAttribute(owner, value.getEntryFeature());
				} else {
					links.add(new Link(owner, value.getEntryFeature(), value.getElementId()));
				}
			}
		} else if (operation instanceof MultiReferenceOperation) {
			addLinks(owner, feature, ((MultiReferenceOperation) operation).getReferencedModelElements());
		} else if (operation instanceof MultiReferenceSetOperation) {
			addLink(owner, feature, ((MultiReferenceSetOperation) operation).getNewValue());
		} else if (operation instanceof SingleReferenceOperation) {
			addLink(owner, feature, ((SingleReferenceOperation) operation).getNewValue());
		} else {
			addAttribute(owner, feature);
		}
	}

	private void addAttribute(String owner, String feature) {
		Set<String> features = attributes.get(owner);
		if (features == null) {
			features = new HashSet<String>();
			attributes.put(owner, features);
		}
		features.add(feature);
	}

	private void addLinks(String owner, String feature, Collection<ModelElementId> elements) {
		for (final ModelElementId element : new ArrayList<ModelElementId>(elements)) {
			addLink(owner, feature, element);
		}
	}

	private void addLink(String owner, String feature, ModelElementId element) {
		if (element != null) {
			links.add(new Link(owner, feature, element.getId()));
		}
	}
}
