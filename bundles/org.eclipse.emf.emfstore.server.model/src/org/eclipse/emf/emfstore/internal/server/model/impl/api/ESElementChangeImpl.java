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
package org.eclipse.emf.emfstore.internal.server.model.impl.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureOperation;
import org.eclipse.emf.emfstore.server.model.ESElementChange;

/**
 * Describes operations by the elements they change.
 */
public final class ESElementChangeImpl implements ESElementChange {

	private final Kind kind;
	private final ESModelElementId elementId;
	private final String featureName;
	private final ESModelElementId cause;

	private ESElementChangeImpl(Kind kind, ESModelElementId elementId, String featureName, ESModelElementId cause) {
		this.kind = kind;
		this.elementId = elementId;
		this.featureName = featureName;
		this.cause = cause;
	}

	/**
	 * Describes operations.
	 *
	 * @param operations the operations
	 * @return the changes, in the order of the operations
	 */
	public static List<ESElementChange> of(Iterable<AbstractOperation> operations) {
		final List<ESElementChange> changes = new ArrayList<ESElementChange>();
		for (final AbstractOperation operation : operations) {
			add(operation, null, changes);
		}
		return Collections.unmodifiableList(changes);
	}

	private static void add(AbstractOperation operation, ESModelElementId cause, List<ESElementChange> changes) {
		if (operation instanceof CompositeOperation) {
			for (final AbstractOperation subOperation : ((CompositeOperation) operation).getSubOperations()) {
				add(subOperation, cause, changes);
			}
			return;
		}
		if (operation.getModelElementId() == null) {
			return;
		}
		final ESModelElementId id = operation.getModelElementId().toAPI();
		if (operation instanceof CreateDeleteOperation) {
			add((CreateDeleteOperation) operation, id, cause, changes);
		} else {
			final String feature = operation instanceof FeatureOperation
				? ((FeatureOperation) operation).getFeatureName()
				: null;
			changes.add(new ESElementChangeImpl(Kind.CHANGED, id, feature, cause));
		}
	}

	private static void add(CreateDeleteOperation operation, ESModelElementId id, ESModelElementId cause,
		List<ESElementChange> changes) {
		final Kind kind = operation.isDelete() ? Kind.DELETED : Kind.CREATED;
		changes.add(new ESElementChangeImpl(kind, id, null, cause));
		final ESModelElementId causeOfOthers = cause == null ? id : cause;
		final Set<ModelElementId> contained = new LinkedHashSet<ModelElementId>(operation.getEObjectToIdMap().values());
		contained.remove(operation.getModelElementId());
		for (final ModelElementId other : contained) {
			changes.add(new ESElementChangeImpl(kind, other.toAPI(), null, causeOfOthers));
		}
		for (final AbstractOperation subOperation : operation.getSubOperations()) {
			add(subOperation, causeOfOthers, changes);
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.server.model.ESElementChange#getKind()
	 */
	public Kind getKind() {
		return kind;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.server.model.ESElementChange#getElementId()
	 */
	public ESModelElementId getElementId() {
		return elementId;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.server.model.ESElementChange#getFeatureName()
	 */
	public String getFeatureName() {
		return featureName;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.server.model.ESElementChange#getCause()
	 */
	public ESModelElementId getCause() {
		return cause;
	}

	@Override
	public String toString() {
		return kind + " " + elementId.getId() + (featureName == null ? "" : "." + featureName) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			+ (cause == null ? "" : " because of " + cause.getId()); //$NON-NLS-1$ //$NON-NLS-2$
	}
}
