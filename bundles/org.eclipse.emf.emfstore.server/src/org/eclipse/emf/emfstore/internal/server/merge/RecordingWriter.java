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
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature.Setting;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.EcoreUtil.Copier;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.NotifiableIdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.IdEObjectCollectionChangeObserver;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.NotificationInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.ReferenceOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.impl.CreateDeleteOperationImpl;

/**
 * Writes a merged version to a project and says with which operations another copy gets there, as a client does that
 * records the changes of its user.
 */
public final class RecordingWriter extends ProjectWriter {

	private final Project project;
	private final SlotState from;
	private final SlotState to;
	private final Recorder recorder = new Recorder();
	private final NotificationToOperationConverter converter;
	/** What refers to the elements to delete, once the first of them is about to be. */
	private Map<EObject, Collection<Setting>> references;

	private List<AbstractOperation> operations = new ArrayList<AbstractOperation>();

	/**
	 * @param project the project to change
	 * @param features the features of the versions
	 * @param classes the classes of all elements of both versions
	 * @param from what the project holds
	 * @param to what it shall hold
	 */
	public RecordingWriter(Project project, SlotFeatures features, Map<String, EClass> classes, SlotState from,
		SlotState to) {
		super(project, features, classes, from, to);
		this.project = project;
		this.from = from;
		this.to = to;
		converter = new NotificationToOperationConverter((IdEObjectCollectionImpl) project);
	}

	/**
	 * Writes the version.
	 *
	 * @return the operations that make the same changes
	 */
	public List<AbstractOperation> record() {
		final IdEObjectCollectionImpl collection = (IdEObjectCollectionImpl) project;
		((NotifiableIdEObjectCollection) collection)
			.addIdEObjectCollectionChangeObserver(recorder);
		try {
			write();
			recorder.finish();
		} finally {
			((NotifiableIdEObjectCollection) collection)
				.removeIdEObjectCollectionChangeObserver(recorder);
			collection.clearAllocatedCaches();
		}
		return operations;
	}

	/* It comes to the top level first, as it does when the operation is applied, and then moves to its place. */
	@Override
	protected void created(final EObject element) {
		recorder.finish();
		recorder.pause(new Runnable() {
			public void run() {
				project.getModelElements().add(element);
			}
		});
		operations.add(createOperation(element, false));
	}

	@Override
	protected void delete(final EObject element) {
		recorder.finish();
		final Set<EObject> tree = tree(element);
		for (final EObject each : new ArrayList<EObject>(tree)) {
			// without its key, an entry of a map could not be read again
			if (each != element && tree.contains(each) && hasKeyOutside(each, tree)) {
				delete(each);
				tree.removeAll(tree(each));
			}
		}
		final List<AbstractOperation> before = operations;
		operations = new ArrayList<AbstractOperation>();
		for (final EObject each : tree) {
			cutOutgoing(each, tree);
		}
		for (final EObject each : tree) {
			final Collection<Setting> incoming = references().get(each);
			if (incoming != null) {
				ModelUtil.deleteIncomingCrossReferencesToElement(each, incoming, tree);
			}
		}
		if (element.eContainer() != project) {
			project.getModelElements().add(element);
		}
		recorder.finish();
		final CreateDeleteOperation operation = createOperation(element, true);
		for (final AbstractOperation cut : operations) {
			addCut(cut, operation.getSubOperations());
		}
		operations = before;
		operations.add(operation);
		recorder.pause(new Runnable() {
			public void run() {
				project.getModelElements().remove(element);
			}
		});
	}

	private static void addCut(AbstractOperation cut, List<ReferenceOperation> cuts) {
		if (cut instanceof CompositeOperation) {
			for (final AbstractOperation part : new ArrayList<AbstractOperation>(
				((CompositeOperation) cut).getSubOperations())) {
				addCut(part, cuts);
			}
		} else {
			cuts.add((ReferenceOperation) cut);
		}
	}

	private static Set<EObject> tree(EObject element) {
		final Set<EObject> tree = new LinkedHashSet<EObject>();
		tree.add(element);
		tree.addAll(ModelUtil.getAllContainedModelElements(element, false));
		return tree;
	}

	private static boolean hasKeyOutside(EObject element, Set<EObject> tree) {
		if (!(element instanceof Map.Entry<?, ?>)) {
			return false;
		}
		final Object key = ((Map.Entry<?, ?>) element).getKey();
		return key instanceof EObject && !tree.contains(key);
	}

	private Map<EObject, Collection<Setting>> references() {
		if (references == null) {
			final Set<EObject> deleted = new LinkedHashSet<EObject>();
			for (final String id : from.elements()) {
				final EObject element = to.exists(id) ? null : project.getIdToEObjectMapping().get(id);
				if (element != null) {
					deleted.add(element);
				}
			}
			references = EcoreUtil.UsageCrossReferencer.findAll(deleted, project);
		}
		return references;
	}

	private static void cutOutgoing(EObject element, Set<EObject> tree) {
		for (final EReference reference : new ArrayList<EReference>(FeatureMaps.getReferences(element))) {
			if (reference.isContainment() || reference.isContainer() || !reference.isChangeable()
				|| !FeatureMaps.isSaved(reference)) {
				continue;
			}
			if (reference.isMany()) {
				final EList<?> targets = (EList<?>) element.eGet(reference);
				final List<Object> outside = new ArrayList<Object>(targets);
				outside.removeAll(tree);
				targets.removeAll(outside);
			} else if (element.eGet(reference) != null && !tree.contains(element.eGet(reference))) {
				element.eSet(reference, null);
			}
		}
	}

	private CreateDeleteOperation createOperation(EObject element, boolean delete) {
		// references within the copy only; the others are operations of their own
		final Copier copier = new Copier(true, false);
		final CreateDeleteOperation operation = OperationsFactory.eINSTANCE.createCreateDeleteOperation();
		operation.setDelete(delete);
		operation.setClientDate(new Date());
		operation.setModelElement(copier.copy(element));
		copier.copyReferences();
		operation.setModelElementId(project.getModelElementId(element));
		for (final EObject each : tree(element)) {
			((CreateDeleteOperationImpl) operation).getEObjectToIdMap().put(copier.get(each),
				project.getModelElementId(each));
		}
		return operation;
	}

	/** Turns what happens to the project into operations. */
	private final class Recorder implements IdEObjectCollectionChangeObserver {

		private final List<NotificationInfo> chain = new ArrayList<NotificationInfo>();
		private boolean isPaused;
		private RuntimeException failure;

		void pause(Runnable change) {
			isPaused = true;
			try {
				change.run();
			} finally {
				isPaused = false;
			}
		}

		/** Records what is still open, and fails if anything could not be recorded. */
		void finish() {
			convert();
			if (failure != null) {
				throw failure;
			}
		}

		public void notify(Notification notification, IdEObjectCollection collection, EObject modelElement) {
			if (isPaused || isIgnored(notification)) {
				return;
			}
			final NotificationInfo info = new NotificationInfo(notification);
			chain.add(info);
			if (!info.hasNext()) {
				// the project would only log what an observer throws
				// BEGIN SUPRESS CATCH EXCEPTION
				try {
					convert();
				} catch (final RuntimeException ex) {
					// END SUPRESS CATCH EXCEPTION
					failure = failure == null ? ex : failure;
				}
			}
		}

		private boolean isIgnored(Notification notification) {
			final NotificationInfo info = new NotificationInfo(notification);
			return info.isTouch() || info.isTransient() || info.getFeature() == null
				|| info.getEventType() >= Notification.EVENT_TYPE_COUNT
				|| notification.getNotifier() == project;
		}

		private void convert() {
			final List<AbstractOperation> converted = new ArrayList<AbstractOperation>();
			for (final NotificationInfo each : chain) {
				final AbstractOperation operation = each.isValid() ? converter.convert(each) : null;
				if (operation != null) {
					converted.add(operation);
				}
			}
			chain.clear();
			if (converted.size() == 1) {
				operations.addAll(converted);
			} else if (!converted.isEmpty()) {
				final CompositeOperation composite = OperationsFactory.eINSTANCE.createCompositeOperation();
				final AbstractOperation main = converted.get(converted.size() - 1);
				composite.getSubOperations().addAll(converted);
				composite.setMainOperation(main);
				composite.setModelElementId(ModelUtil.clone(main.getModelElementId()));
				operations.add(composite);
			}
		}

		public void modelElementAdded(IdEObjectCollection collection, EObject eObject) {
			// new elements are recorded when they are created
		}

		public void modelElementRemoved(IdEObjectCollection collection, EObject eObject) {
			// deleted elements are recorded before they go
		}

		public void collectionDeleted(IdEObjectCollection collection) {
			// does not happen
		}
	}
}
