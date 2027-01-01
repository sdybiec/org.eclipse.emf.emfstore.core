/*******************************************************************************
 * Copyright (c) 2027 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.impl;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.ContainmentType;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.ReferenceOperation;

/**
 * What a command changed after an operation. The operation can only move behind these changes, into the deletion at the
 * end of the command, if they have nothing in common. Otherwise it would undo them where the operations are applied.
 */
final class LaterChanges {

	/** The changed features, as the id of the element and the name of the feature. */
	private final Set<Object> features = new HashSet<Object>();
	/** The elements of all changes. */
	private final Set<ModelElementId> elements = new HashSet<ModelElementId>();
	/** The elements of changes that may have effects beyond the features they name. */
	private final Set<ModelElementId> elementsOfWideChanges = new HashSet<ModelElementId>();

	/**
	 * Adds an operation, which stays where it was recorded.
	 *
	 * @param operation the operation
	 */
	void add(AbstractOperation operation) {
		for (final AbstractOperation leaf : operation.getLeafOperations()) {
			final Set<ModelElementId> involved = leaf.getAllInvolvedModelElements();
			elements.addAll(involved);
			if (isWide(leaf)) {
				elementsOfWideChanges.addAll(involved);
			}
			addFeatures(leaf, features);
		}
	}

	/**
	 * Whether these changes have something in common with operations that were recorded before them.
	 *
	 * @param operations the operations
	 * @return {@code true} if the operations have to stay before these changes
	 */
	boolean affect(Collection<? extends AbstractOperation> operations) {
		for (final AbstractOperation operation : operations) {
			final Set<Object> changed = new HashSet<Object>();
			addFeatures(operation, changed);
			for (final Object feature : changed) {
				if (features.contains(feature)) {
					return true;
				}
			}
			final Set<ModelElementId> others = isWide(operation) ? elements : elementsOfWideChanges;
			for (final ModelElementId element : operation.getAllInvolvedModelElements()) {
				if (others.contains(element)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Creating, deleting and moving elements changes containers too, and a feature map has several references. */
	private static boolean isWide(AbstractOperation operation) {
		return !(operation instanceof FeatureOperation) || operation instanceof FeatureMapOperation
			|| operation instanceof ReferenceOperation
				&& ((ReferenceOperation) operation).getContainmentType() != ContainmentType.NONE;
	}

	private static void addFeatures(AbstractOperation operation, Set<Object> result) {
		if (!(operation instanceof FeatureOperation)) {
			return;
		}
		result.add(feature(operation.getModelElementId(), ((FeatureOperation) operation).getFeatureName()));
		if (operation instanceof ReferenceOperation && ((ReferenceOperation) operation).isBidirectional()) {
			final String opposite = ((ReferenceOperation) operation).getOppositeFeatureName();
			for (final ModelElementId element : operation.getOtherInvolvedModelElements()) {
				result.add(feature(element, opposite));
			}
		}
	}

	private static Object feature(ModelElementId element, String name) {
		return Arrays.asList(element, name);
	}
}
