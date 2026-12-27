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
package org.eclipse.emf.emfstore.internal.common.model.impl;

import java.lang.ref.WeakReference;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.emfstore.internal.common.EMFStoreResource;

/**
 * Lets the resource of a collection use the ids of the collection. EMF gives a resource two maps of its own, from ids
 * to elements and back, which would hold every id of a project two more times.
 * <p>
 * The maps are views. The collection decides about its own elements, so changes to them through the resource have no
 * effect. Only ids of other elements are kept here. Once the collection has left the resource, the resource neither knows
 * its ids nor keeps it in memory.
 */
final class SharedResourceIds {

	private final Resource resource;
	private final WeakReference<IdEObjectCollectionImpl> reference;
	// ids the resource gave to elements that are not in the collection
	private final Map<EObject, String> otherIds = new IdentityHashMap<EObject, String>();
	private final Map<String, EObject> otherElements = new HashMap<String, EObject>();
	// whether the resource has been unloaded
	private boolean isUnloaded;

	private SharedResourceIds(Resource resource, IdEObjectCollectionImpl collection) {
		this.resource = resource;
		reference = new WeakReference<IdEObjectCollectionImpl>(collection);
	}

	/**
	 * Makes a resource use the ids of a collection it contains.
	 *
	 * @param resource the resource
	 * @param collection the collection, with its ids assigned
	 * @return whether the resource uses them; {@code false} if it is of a kind that needs maps of its own
	 */
	static boolean share(Resource resource, IdEObjectCollectionImpl collection) {
		if (!(resource instanceof EMFStoreResource)) {
			return false;
		}
		final EMFStoreResource target = (EMFStoreResource) resource;
		final Map<EObject, String> current = target.getEObjectToIDMap();
		if (current instanceof ByElement && ((ByElement) current).isOf(collection)) {
			return true;
		}
		final SharedResourceIds ids = new SharedResourceIds(resource, collection);
		for (final Map.Entry<EObject, String> entry : current.entrySet()) {
			if (collection.getCachedId(entry.getKey()) == null) {
				ids.otherIds.put(entry.getKey(), entry.getValue());
				ids.otherElements.put(entry.getValue(), entry.getKey());
			}
		}
		target.setIdToEObjectMap(ids.new ById(), ids.new ByElement());
		return true;
	}

	/** The collection, if it is still in the resource. */
	private IdEObjectCollectionImpl getCollection() {
		final IdEObjectCollectionImpl collection = isUnloaded ? null : reference.get();
		return collection != null && collection.eResource() == resource ? collection : null;
	}

	private String idInCollection(Object element) {
		final IdEObjectCollectionImpl collection = getCollection();
		if (collection == null || !(element instanceof EObject)) {
			return null;
		}
		// before the collection has its map, and after it is disposed, only the element knows its id
		return collection.isCacheInitialized() ? collection.getCachedId((EObject) element)
			: ModelElementIdAdapter.getId((EObject) element);
	}

	private void unload() {
		isUnloaded = true;
		otherIds.clear();
		otherElements.clear();
	}

	/** The id of each element. */
	private final class ByElement extends AbstractMap<EObject, String> {

		boolean isOf(IdEObjectCollectionImpl other) {
			return getCollection() == other;
		}

		@Override
		public String get(Object element) {
			final String id = idInCollection(element);
			return id != null ? id : otherIds.get(element);
		}

		@Override
		public boolean containsKey(Object element) {
			return get(element) != null;
		}

		@Override
		public String put(EObject element, String id) {
			return idInCollection(element) != null ? null : otherIds.put(element, id);
		}

		@Override
		public String remove(Object element) {
			return otherIds.remove(element);
		}

		@Override
		public void clear() {
			unload();
		}

		@Override
		public Set<Entry<EObject, String>> entrySet() {
			final List<Entry<EObject, String>> entries = new ArrayList<Entry<EObject, String>>();
			final IdEObjectCollectionImpl collection = getCollection();
			if (collection != null && collection.isCacheInitialized()) {
				for (final EObject element : collection.getEObjectsCache()) {
					entries.add(new SimpleImmutableEntry<EObject, String>(element, idInCollection(element)));
				}
			}
			for (final Entry<EObject, String> entry : otherIds.entrySet()) {
				if (idInCollection(entry.getKey()) == null) {
					entries.add(new SimpleImmutableEntry<EObject, String>(entry));
				}
			}
			return unmodifiable(entries);
		}
	}

	/** The element with each id. */
	private final class ById extends AbstractMap<String, EObject> {

		@Override
		public EObject get(Object id) {
			final EObject element = inCollection(id);
			return element != null ? element : otherElements.get(id);
		}

		private EObject inCollection(Object id) {
			final IdEObjectCollectionImpl collection = getCollection();
			return collection == null || !collection.isCacheInitialized() ? null
				: collection.getIdToEObjectMapping().get(id);
		}

		@Override
		public boolean containsKey(Object id) {
			return get(id) != null;
		}

		@Override
		public EObject put(String id, EObject element) {
			return idInCollection(element) != null ? null : otherElements.put(id, element);
		}

		@Override
		public EObject remove(Object id) {
			return otherElements.remove(id);
		}

		@Override
		public void clear() {
			unload();
		}

		@Override
		public Set<Entry<String, EObject>> entrySet() {
			final List<Entry<String, EObject>> entries = new ArrayList<Entry<String, EObject>>();
			final IdEObjectCollectionImpl collection = getCollection();
			if (collection != null && collection.isCacheInitialized()) {
				for (final Entry<String, EObject> entry : collection.getIdToEObjectMapping().entrySet()) {
					entries.add(new SimpleImmutableEntry<String, EObject>(entry));
				}
			}
			for (final Entry<String, EObject> entry : otherElements.entrySet()) {
				if (inCollection(entry.getKey()) == null) {
					entries.add(new SimpleImmutableEntry<String, EObject>(entry));
				}
			}
			return unmodifiable(entries);
		}
	}

	private static <K, V> Set<Map.Entry<K, V>> unmodifiable(final List<Map.Entry<K, V>> entries) {
		return new AbstractSet<Map.Entry<K, V>>() {
			@Override
			public Iterator<Map.Entry<K, V>> iterator() {
				return Collections.unmodifiableList(entries).iterator();
			}

			@Override
			public int size() {
				return entries.size();
			}
		};
	}
}
