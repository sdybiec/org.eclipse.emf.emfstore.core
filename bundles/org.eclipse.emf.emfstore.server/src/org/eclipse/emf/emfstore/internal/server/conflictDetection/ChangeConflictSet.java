/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk, Edgar Mueller - initial API and implementation
 * Maximilian Koegel - Conflict Detection refactorings
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server.conflictDetection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.common.model.ESObjectContainer;
import org.eclipse.emf.emfstore.internal.common.api.APIDelegate;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.ProjectStateImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.impl.api.ESConflictSetImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESConflictSet;

/**
 * The actual implementation of an {@link ESConflictSetImpl} containing
 * the changes that caused the conflict.
 *
 * @author wesendon
 * @author emueller
 * @author mkoegel
 */
public class ChangeConflictSet implements APIDelegate<ESConflictSet> {

	private final ModelElementIdToEObjectMapping idToEObjectMapping;
	private ESConflictSetImpl apiImpl;
	private final Set<ConflictBucket> conflictBuckets;
	private final Set<AbstractOperation> notInvolvedInConflict;
	private final List<AbstractChangePackage> leftChanges;
	private final List<AbstractChangePackage> rightChanges;
	private Supplier<Project> remoteStateSource;
	private Function<String, EObject> remoteElements;
	private ESObjectContainer<ESModelElementId> remoteState;

	/**
	 * Constructor.
	 *
	 * @param conflictBuckets
	 *            a set of conflict candidates
	 * @param notInvolvedInConflict
	 *            a set of operations not involved in any conflict
	 * @param idToEObjectMapping
	 *            a mapping from IDs to EObjects and vice versa.<br/>
	 *            Contains all IDs of model elements involved in the {@link ChangePackage}s
	 *            as well as those contained by the project in the ProjectSpace
	 * @param leftChanges
	 *            a list of {@link ChangePackage}s representing one side of the conflict
	 * @param rightChanges
	 *            a list of {@link ChangePackage}s representing the other side of the conflict
	 */
	public ChangeConflictSet(Set<ConflictBucket> conflictBuckets, Set<AbstractOperation> notInvolvedInConflict,
		ModelElementIdToEObjectMapping idToEObjectMapping, List<AbstractChangePackage> leftChanges,
		List<AbstractChangePackage> rightChanges) {

		this.conflictBuckets = conflictBuckets;
		this.notInvolvedInConflict = notInvolvedInConflict;
		this.idToEObjectMapping = idToEObjectMapping;
		this.leftChanges = leftChanges;
		this.rightChanges = rightChanges;
	}

	/**
	 * Returns the mapping from IDs to EObjects and vice versa.<br/>
	 * The mapping contains all IDs of model elements involved in the {@link ChangePackage}s
	 * as well as those contained by the project in the ProjectSpace
	 *
	 * @return the mapping from IDs to EObjects and vice versa
	 */
	public ModelElementIdToEObjectMapping getIdToEObjectMapping() {
		return idToEObjectMapping;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.api.APIDelegate#toAPI()
	 */
	public ESConflictSet toAPI() {
		if (apiImpl == null) {
			apiImpl = createAPI();
		}
		return apiImpl;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.api.APIDelegate#createAPI()
	 */
	public ESConflictSetImpl createAPI() {
		return new ESConflictSetImpl(this);
	}

	/**
	 * Returns a set of operations not involved in any conflict.
	 *
	 * @return a set of operations not involved in any conflict
	 */
	public Set<AbstractOperation> getNotInvolvedInConflict() {
		return notInvolvedInConflict;
	}

	/**
	 * Returns a set of conflict candidates.
	 *
	 * @return a set of conflict candidates
	 */
	public Set<ConflictBucket> getConflictBuckets() {
		return conflictBuckets;
	}

	/**
	 * Returns a list of {@link ChangePackage}s representing one side of the conflict.
	 *
	 * @return a list of {@link ChangePackage}s representing one side of the conflict
	 */
	public List<AbstractChangePackage> getLeftChanges() {
		return leftChanges;
	}

	/**
	 * Returns a list of {@link ChangePackage}s representing the other side of the conflict.
	 *
	 * @return a list of {@link ChangePackage}s representing the other side of the conflict
	 */
	public List<AbstractChangePackage> getRightChanges() {
		return rightChanges;
	}

	/**
	 * Sets how to make a copy of the project in its remote state.
	 *
	 * @param source makes the copy, once it is asked for
	 */
	public void setRemoteState(Supplier<Project> source) {
		remoteStateSource = source;
		remoteState = null;
	}

	/**
	 * Sets how to find single elements in their remote state faster than through a copy of the whole project.
	 *
	 * @param source finds an element by its id, or returns {@code null} if the server does not have it. The elements it
	 *            refers to need no values.
	 */
	public void setRemoteElements(Function<String, EObject> source) {
		remoteElements = source;
	}

	/**
	 * Returns the remote value of a feature.
	 *
	 * @param id the element
	 * @param feature the feature
	 * @return the value, with ids for the elements of the project
	 */
	public synchronized Object getRemoteValue(ESModelElementId id, EStructuralFeature feature) {
		if (FeatureMapUtil.isFeatureMap(feature)) {
			throw new IllegalArgumentException(feature.getName() + " is a feature map; use getRemoteState instead"); //$NON-NLS-1$
		}
		final EObject element = remoteElements != null && remoteState == null ? remoteElements.apply(id.getId())
			: getRemoteState().getModelElement(id);
		if (element == null) {
			return null;
		}
		final Object value = element.eGet(feature);
		if (!(feature instanceof EReference)) {
			return feature.isMany() ? new ArrayList<Object>((Collection<?>) value) : value;
		}
		if (!feature.isMany()) {
			return toIdIfInProject((EObject) value);
		}
		final List<Object> result = new ArrayList<Object>();
		for (final Object target : (Collection<?>) value) {
			result.add(toIdIfInProject((EObject) target));
		}
		return result;
	}

	private static Object toIdIfInProject(EObject target) {
		final Project project = target == null ? null : ModelUtil.getProject(target);
		final ModelElementId id = project == null ? null : project.getModelElementId(target);
		return id == null ? target : id.toAPI();
	}

	/**
	 * Returns a copy of the project in its remote state.
	 *
	 * @return the remote state
	 */
	public synchronized ESObjectContainer<ESModelElementId> getRemoteState() {
		if (remoteState == null) {
			if (remoteStateSource == null) {
				throw new IllegalStateException("The remote state is not known for these conflicts"); //$NON-NLS-1$
			}
			remoteState = new ProjectStateImpl(remoteStateSource.get());
			remoteStateSource = null;
		}
		return remoteState;
	}
}
