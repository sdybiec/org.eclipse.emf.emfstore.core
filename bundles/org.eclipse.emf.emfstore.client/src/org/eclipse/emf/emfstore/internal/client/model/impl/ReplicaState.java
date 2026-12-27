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
package org.eclipse.emf.emfstore.internal.client.model.impl;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Collectors;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.util.ECollections;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.client.ESReplicaChange;
import org.eclipse.emf.emfstore.client.ESReplicaIndex;
import org.eclipse.emf.emfstore.client.ESReplicaModel;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.ModelElementIdAdapter;
import org.eclipse.emf.emfstore.internal.common.model.impl.ProjectStateImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.IdEObjectCollectionChangeObserver;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * One copy of the model of a replica, with its version and its indexes. It is only changed by {@link #apply}, while
 * nobody reads this copy.
 */
final class ReplicaState extends ProjectStateImpl implements ESReplicaModel {

	private final ReentrantReadWriteLock access = new ReentrantReadWriteLock();
	private final Project project;
	private final ReplicaIndexes indexes;
	private final Runnable editListener;
	private final Collector collector = new Collector();
	/** The references of each class that hold a map. */
	private final Map<EClass, List<EReference>> mapReferences = new HashMap<EClass, List<EReference>>();
	private volatile PrimaryVersionSpec version;
	/** See {@link ReplicaChanges}. */
	private volatile long stateNumber;
	/** Another thread than this one must not change the model. */
	private volatile Thread applying;
	private volatile boolean edited;

	/**
	 * @param project the model
	 * @param version its version
	 * @param indexes the application's indexes
	 * @param editListener called when something else than {@link #apply} has changed the model for the first time
	 */
	ReplicaState(Project project, PrimaryVersionSpec version, Collection<ESReplicaIndex<?, ?>> indexes,
		Runnable editListener) {
		super(project);
		this.project = project;
		this.version = version;
		this.indexes = new ReplicaIndexes(indexes);
		this.editListener = editListener;
		// done lazily otherwise, by whichever readers come first
		project.initMapping();
		final TreeIterator<EObject> contents = project.eAllContents();
		while (contents.hasNext()) {
			final EObject element = contents.next();
			prepareMaps(element);
			if (project.contains(element)) {
				this.indexes.put(element);
			}
		}
		project.addIdEObjectCollectionChangeObserver(collector);
	}

	/** Lets the current thread read this copy, once nobody changes it. */
	void enter() {
		access.readLock().lock();
	}

	/** @return whether the current thread can read this copy; <code>false</code> if it is being changed */
	boolean tryEnter() {
		return access.readLock().tryLock();
	}

	/** Ends what {@link #enter} or {@link #tryEnter} began. */
	void leave() {
		access.readLock().unlock();
	}

	/** Waits until nobody reads this copy, and keeps readers out. */
	void close() {
		access.writeLock().lock();
	}

	/** Lets readers in again. */
	void open() {
		access.writeLock().unlock();
	}

	Project getProject() {
		return project;
	}

	/** @return which state of the model this is, see {@link ReplicaChanges} */
	long getState() {
		return stateNumber;
	}

	/** Has to be called before readers see this state. */
	void setState(long number) {
		stateNumber = number;
	}

	PrimaryVersionSpec getInternalVersion() {
		return version;
	}

	/**
	 * {@inheritDoc}
	 */
	public ESPrimaryVersionSpec getVersion() {
		return version.toAPI();
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	public EList<EObject> getModelElements() {
		return ECollections.unmodifiableEList(super.getModelElements());
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	public <T extends EObject> Set<T> getAllModelElementsByClass(Class<T> modelElementClass) {
		return indexes.getInstances(modelElementClass);
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	public <T extends EObject> Set<T> getAllModelElementsByClass(Class<T> modelElementClass,
		Boolean includeSubclasses) {
		return includeSubclasses ? indexes.getInstances(modelElementClass)
			: super.getAllModelElementsByClass(modelElementClass, false);
	}

	/**
	 * {@inheritDoc}
	 */
	public <K, E extends EObject> List<E> find(ESReplicaIndex<K, E> index, K key) {
		return indexes.find(index, key);
	}

	/** @return whether something else than {@link #apply} changed the model, which nobody may do */
	boolean isEdited() {
		return edited;
	}

	/**
	 * Applies the changes that lead to another version, between {@link #close} and {@link #open}. If this fails, this copy
	 * is unusable.
	 *
	 * @param changes the changes, in order
	 * @param target the version they lead to
	 * @return what changed
	 */
	ESReplicaChange apply(List<AbstractChangePackage> changes, PrimaryVersionSpec target) {
		applying = Thread.currentThread();
		collector.clear();
		try {
			for (final AbstractChangePackage changePackage : changes) {
				final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
				try {
					for (final AbstractOperation operation : operations.iterable()) {
						operation.apply(project);
					}
				} finally {
					operations.close();
				}
			}
			project.clearAllocatedCaches();
			for (final EObject element : collector.elements) {
				if (project.contains(element)) {
					prepareMaps(element);
					indexes.put(element);
				} else {
					indexes.remove(element);
				}
			}
			final ESReplicaChange change = new Change(version, target, false, collector.ids, collector.types);
			version = target;
			return change;
		} finally {
			applying = null;
			collector.clear();
		}
	}

	/* A map builds its index when it is first asked for a key, which isn't safe if two threads ask at once. */
	private void prepareMaps(EObject element) {
		for (final EReference reference : mapReferences.computeIfAbsent(element.eClass(), ReplicaState::findMaps)) {
			if (element.eGet(reference) instanceof final EMap<?, ?> map) {
				map.containsKey(null);
			}
		}
	}

	private static List<EReference> findMaps(EClass eClass) {
		return eClass.getEAllReferences().stream()
			.filter(reference -> reference.isMany() && !reference.isDerived()
				&& Map.Entry.class.getName().equals(reference.getEReferenceType().getInstanceClassName()))
			.collect(Collectors.toList());
	}

	/** Remembers what an update touches, and notices any other change. */
	private final class Collector implements IdEObjectCollectionChangeObserver {

		private Set<String> ids = new LinkedHashSet<String>();
		private Set<EClass> types = new LinkedHashSet<EClass>();
		private final Set<EObject> elements = Collections.newSetFromMap(new IdentityHashMap<EObject, Boolean>());

		void clear() {
			// the last change keeps the old sets
			ids = new LinkedHashSet<String>();
			types = new LinkedHashSet<EClass>();
			elements.clear();
		}

		public void notify(Notification notification, IdEObjectCollection collection, EObject modelElement) {
			if (isUpdate()) {
				touched(modelElement);
			}
		}

		public void modelElementAdded(IdEObjectCollection collection, EObject eObject) {
			if (isUpdate()) {
				treeTouched(eObject);
			}
		}

		public void modelElementRemoved(IdEObjectCollection collection, EObject eObject) {
			if (isUpdate()) {
				treeTouched(eObject);
			}
		}

		public void collectionDeleted(IdEObjectCollection collection) {
			// nobody deletes it
		}

		private boolean isUpdate() {
			if (applying == Thread.currentThread()) {
				return true;
			}
			synchronized (this) {
				if (edited) {
					return false;
				}
				edited = true;
			}
			editListener.run();
			return false;
		}

		private void treeTouched(EObject root) {
			touched(root);
			final TreeIterator<EObject> contents = EcoreUtil.getAllContents(root, false);
			while (contents.hasNext()) {
				touched(contents.next());
			}
		}

		private void touched(EObject element) {
			if (element == project || !elements.add(element)) {
				return;
			}
			// a removed element keeps its id
			final String id = ModelElementIdAdapter.getId(element);
			if (id != null) {
				ids.add(id);
			}
			types.add(element.eClass());
			// for an application, the entry of a map is part of the element with the map
			if (Map.Entry.class.getName().equals(element.eClass().getInstanceClassName())
				&& element.eContainer() != null) {
				touched(element.eContainer());
			}
		}
	}

	/** What an update changed. */
	record Change(PrimaryVersionSpec from, PrimaryVersionSpec to, boolean isReloaded, Set<String> ids,
		Set<EClass> types) implements ESReplicaChange {

		/** A change that replaced the whole model. */
		static Change reloaded(PrimaryVersionSpec from, PrimaryVersionSpec to) {
			return new Change(from, to, true, Collections.emptySet(), Collections.emptySet());
		}

		public ESPrimaryVersionSpec getPreviousVersion() {
			return from.toAPI();
		}

		public ESPrimaryVersionSpec getVersion() {
			return to.toAPI();
		}

		public Set<ESModelElementId> getChangedElements() {
			final Set<ESModelElementId> result = new HashSet<ESModelElementId>();
			for (final String id : ids) {
				final ModelElementId elementId = ModelFactory.eINSTANCE.createModelElementId();
				elementId.setId(id);
				result.add(elementId.toAPI());
			}
			return result;
		}

		public Set<EClass> getChangedTypes() {
			return Collections.unmodifiableSet(types);
		}
	}
}
