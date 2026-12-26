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
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EStructuralFeature.Setting;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.emfstore.client.ESDuplicateKey;
import org.eclipse.emf.emfstore.client.observer.ESDuplicateKeyObserver;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.DuplicateKeyMode;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;

/**
 * Finds elements of one list that have the same key, and reports those that recent changes have a part in. It only
 * reads the lists that the changes touched, never changes the model, and never makes an update or commit fail.
 */
public final class KeyCheck {

	/** The list of an element that a reference stands for. */
	private record Place(EObject owner, EReference reference) {
	}

	/** Whose changes put elements into a list, or changed their keys there. */
	private static final class Touched {
		private final Set<EObject> mine = newIdentitySet();
		private final Set<EObject> theirs = newIdentitySet();
		private boolean isMine;
		private boolean isTheirs;

		boolean isTouched(EObject element) {
			return isMine(element) || isTheirs(element);
		}

		boolean isMine(EObject element) {
			return isMine || mine.contains(element);
		}

		boolean isTheirs(EObject element) {
			return isTheirs || theirs.contains(element);
		}

		void add(EObject element, boolean isIncoming) {
			(isIncoming ? theirs : mine).add(element);
		}

		/** The whole list is new. */
		void addAll(boolean isIncoming) {
			isMine |= !isIncoming;
			isTheirs |= isIncoming;
		}
	}

	private final ProjectSpaceBase projectSpace;
	private final KeyChanges incoming = new KeyChanges();
	/** The lists an element is in by references without an opposite; only used without the index of references. */
	private Map<EObject, List<Place>> oneWayPlaces;
	private List<ESDuplicateKey> reported = Collections.emptyList();

	/**
	 * @param projectSpace the project to check
	 */
	public KeyCheck(ProjectSpaceBase projectSpace) {
		this.projectSpace = projectSpace;
	}

	private static boolean isOff() {
		return Configuration.getClientBehavior().getDuplicateKeyMode() == DuplicateKeyMode.OFF;
	}

	private static Set<EObject> newIdentitySet() {
		return Collections.newSetFromMap(new IdentityHashMap<EObject, Boolean>());
	}

	/**
	 * Notes the changes an update has applied, for {@link #report}.
	 *
	 * @param changePackages the changes
	 */
	public void addIncoming(List<AbstractChangePackage> changePackages) {
		if (isOff()) {
			return;
		}
		try {
			if (new KeyedReferences(projectSpace.getProject()).isEmpty()) {
				return;
			}
			for (final AbstractChangePackage changePackage : changePackages) {
				incoming.add(changePackage);
			}
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			logFailure(e);
		}
	}

	/**
	 * Looks for duplicates that the incoming or the uncommitted changes have a part in, logs them and tells the
	 * observers. The same ones are only reported once.
	 *
	 * @param monitor passed to the observers
	 * @return the duplicates
	 */
	public List<ESDuplicateKey> report(IProgressMonitor monitor) {
		if (isOff()) {
			return Collections.emptyList();
		}
		try {
			final List<ESDuplicateKey> duplicates = find();
			final boolean isNew = !isSame(duplicates, reported);
			reported = duplicates;
			if (isNew && !duplicates.isEmpty()) {
				WorkspaceUtil.logWarning("Elements of one list have the same key: " + duplicates, null); //$NON-NLS-1$
				ESWorkspaceProviderImpl.getObserverBus().notify(ESDuplicateKeyObserver.class)
					.duplicateKeysFound(projectSpace.toAPI(), duplicates, monitor);
			}
			return duplicates;
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			logFailure(e);
			return Collections.emptyList();
		}
	}

	/**
	 * Looks for duplicates like {@link #report}, but tells no one and fails if it cannot look.
	 *
	 * @return the duplicates
	 */
	public List<ESDuplicateKey> find() {
		if (isOff()) {
			return Collections.emptyList();
		}
		return RunESCommand.runReadOnly(new Callable<List<ESDuplicateKey>>() {
			public List<ESDuplicateKey> call() {
				return findChanged();
			}
		});
	}

	private static void logFailure(RuntimeException failure) {
		WorkspaceUtil.logWarning("Looking for duplicate keys failed; nothing else is affected", failure); //$NON-NLS-1$
	}

	private static boolean isSame(List<ESDuplicateKey> some, List<ESDuplicateKey> others) {
		if (some.size() != others.size()) {
			return false;
		}
		for (int i = 0; i < some.size(); i++) {
			if (some.get(i).getOwner() != others.get(i).getOwner()
				|| some.get(i).getReference() != others.get(i).getReference()
				|| !some.get(i).getElements().equals(others.get(i).getElements())) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Finds all duplicates in a project.
	 *
	 * @param project the project
	 * @return the duplicates
	 */
	public static List<ESDuplicateKey> findAll(Project project) {
		final KeyedReferences references = new KeyedReferences(project);
		final List<ESDuplicateKey> duplicates = new ArrayList<ESDuplicateKey>();
		if (!references.isEmpty()) {
			for (final EObject element : project.getIdToEObjectMapping().values()) {
				for (final EReference reference : references.of(element.eClass())) {
					find(new Place(element, reference), null, duplicates);
				}
			}
		}
		return duplicates;
	}

	private List<ESDuplicateKey> findChanged() {
		final AbstractChangePackage localChanges = projectSpace.getLocalChangePackage();
		final boolean hasLocalChanges = localChanges != null && !localChanges.isEmpty();
		if (incoming.isEmpty() && !hasLocalChanges) {
			return Collections.emptyList();
		}
		final KeyedReferences references = new KeyedReferences(projectSpace.getProject());
		if (references.isEmpty()) {
			return Collections.emptyList();
		}
		final Map<Place, Touched> places = new LinkedHashMap<Place, Touched>();
		oneWayPlaces = null;
		addPlaces(incoming, true, references, places);
		if (hasLocalChanges) {
			final KeyChanges local = new KeyChanges();
			local.add(localChanges);
			addPlaces(local, false, references, places);
		}
		final List<ESDuplicateKey> duplicates = new ArrayList<ESDuplicateKey>();
		for (final Map.Entry<Place, Touched> place : places.entrySet()) {
			find(place.getKey(), place.getValue(), duplicates);
		}
		return duplicates;
	}

	private static Touched touched(Map<Place, Touched> places, Place place) {
		Touched touched = places.get(place);
		if (touched == null) {
			touched = new Touched();
			places.put(place, touched);
		}
		return touched;
	}

	private void addPlaces(KeyChanges changes, boolean isIncoming, KeyedReferences references,
		Map<Place, Touched> places) {
		final Map<String, EObject> elements = projectSpace.getProject().getIdToEObjectMapping();
		for (final KeyChanges.Link link : changes.getLinks()) {
			final EObject owner = elements.get(link.owner());
			final EObject element = elements.get(link.element());
			final EStructuralFeature feature = owner == null || element == null ? null
				: FeatureMaps.featureOf(owner.eClass(), link.feature());
			if (feature instanceof EReference) {
				// the operation can stand for either end
				addLink(owner, (EReference) feature, element, isIncoming, places);
				addLink(element, ((EReference) feature).getEOpposite(), owner, isIncoming, places);
			}
		}
		for (final String id : changes.getCreated()) {
			final EObject element = elements.get(id);
			if (element != null) {
				for (final EReference reference : references.of(element.eClass())) {
					touched(places, new Place(element, reference)).addAll(isIncoming);
				}
				for (final Place place : placesOf(element, references)) {
					touched(places, place).add(element, isIncoming);
				}
			}
		}
		for (final Map.Entry<String, Set<String>> entry : changes.getAttributes().entrySet()) {
			final EObject element = elements.get(entry.getKey());
			if (element != null) {
				for (final Place place : placesOf(element, references)) {
					for (final EAttribute key : place.reference().getEKeys()) {
						if (entry.getValue().contains(FeatureMaps.nameOf(element.eClass(), key))) {
							touched(places, place).add(element, isIncoming);
						}
					}
				}
			}
		}
	}

	private static void addLink(EObject owner, EReference reference, EObject element, boolean isIncoming,
		Map<Place, Touched> places) {
		if (KeyedReferences.isKeyed(reference)) {
			touched(places, new Place(owner, reference)).add(element, isIncoming);
		}
	}

	/** Finds the lists with keys that an element is in. */
	private List<Place> placesOf(EObject element, KeyedReferences references) {
		final List<Place> places = new ArrayList<Place>();
		if (element.eContainer() != null && KeyedReferences.isKeyed(element.eContainmentFeature())) {
			places.add(new Place(element.eContainer(), element.eContainmentFeature()));
		}
		for (final EReference reference : element.eClass().getEAllReferences()) {
			final EReference opposite = reference.getEOpposite();
			if (opposite != null && !opposite.isContainment() && KeyedReferences.isKeyed(opposite)) {
				for (final EObject owner : elementsOf(element, reference)) {
					places.add(new Place(owner, opposite));
				}
			}
		}
		if (references.hasOneWayLinks()) {
			places.addAll(oneWayPlacesOf(element, references));
		}
		return places;
	}

	private List<Place> oneWayPlacesOf(EObject element, KeyedReferences references) {
		if (projectSpace.hasInverseCrossReferenceCache()) {
			final List<Place> places = new ArrayList<Place>();
			for (final Setting setting : projectSpace.findInverseCrossReferences(element)) {
				final EStructuralFeature feature = setting.getEStructuralFeature();
				if (KeyedReferences.isKeyed(feature) && KeyedReferences.isOneWayLink((EReference) feature)) {
					places.add(new Place(setting.getEObject(), (EReference) feature));
				}
			}
			return places;
		}
		if (oneWayPlaces == null) {
			oneWayPlaces = new IdentityHashMap<EObject, List<Place>>();
			// without the index, one look at all lists is cheaper than one search for each element
			for (final EObject owner : projectSpace.getProject().getIdToEObjectMapping().values()) {
				for (final EReference reference : references.of(owner.eClass())) {
					if (KeyedReferences.isOneWayLink(reference)) {
						for (final EObject target : elementsOf(owner, reference)) {
							oneWayPlaces.computeIfAbsent(target, key -> new ArrayList<Place>())
								.add(new Place(owner, reference));
						}
					}
				}
			}
		}
		final List<Place> places = oneWayPlaces.get(element);
		return places == null ? Collections.<Place> emptyList() : places;
	}

	/** Returns the elements a feature refers to, without loading others. */
	private static List<EObject> elementsOf(EObject owner, EReference reference) {
		final Object value = owner.eGet(reference, false);
		final List<EObject> elements = new ArrayList<EObject>();
		final Set<EObject> seen = newIdentitySet();
		if (value instanceof List<?>) {
			final Iterator<?> iterator = value instanceof InternalEList<?> ? ((InternalEList<?>) value).basicIterator()
				: ((List<?>) value).iterator();
			while (iterator.hasNext()) {
				add(iterator.next(), elements, seen);
			}
		} else {
			add(value, elements, seen);
		}
		return elements;
	}

	/** A list that allows it can hold an element twice; that is no duplicate key. */
	private static void add(Object value, List<EObject> elements, Set<EObject> seen) {
		if (value instanceof EObject && !((EObject) value).eIsProxy() && seen.add((EObject) value)) {
			elements.add((EObject) value);
		}
	}

	private static void find(Place place, Touched touched, List<ESDuplicateKey> duplicates) {
		final List<EAttribute> keys = place.reference().getEKeys();
		final Map<List<Object>, List<EObject>> elementsByKey = new LinkedHashMap<List<Object>, List<EObject>>();
		for (final EObject element : elementsOf(place.owner(), place.reference())) {
			final List<Object> key = keyOf(element, keys);
			if (key != null) {
				elementsByKey.computeIfAbsent(key, k -> new ArrayList<EObject>(1)).add(element);
			}
		}
		for (final List<EObject> elements : elementsByKey.values()) {
			if (elements.size() > 1) {
				final List<EObject> mine = new ArrayList<EObject>();
				final List<EObject> theirs = new ArrayList<EObject>();
				boolean isTouched = touched == null;
				for (final EObject element : elements) {
					if (touched != null && touched.isTouched(element)) {
						isTouched = true;
						if (touched.isMine(element)) {
							mine.add(element);
						}
						if (touched.isTheirs(element)) {
							theirs.add(element);
						}
					}
				}
				if (isTouched) {
					final List<Object> values = new ArrayList<Object>();
					for (final EAttribute key : keys) {
						values.add(elements.get(0).eGet(key));
					}
					duplicates.add(new ESDuplicateKey(place.owner(), place.reference(), values, elements, mine, theirs));
				}
			}
		}
	}

	/** Returns an element's key in a form to compare, or {@code null} if no part of it is filled in. */
	private static List<Object> keyOf(EObject element, List<EAttribute> keys) {
		final List<Object> values = new ArrayList<Object>(keys.size());
		boolean isEmpty = true;
		for (final EAttribute key : keys) {
			final Object value = element.eGet(key);
			isEmpty &= value == null || !element.eIsSet(key)
				|| value instanceof String && ((String) value).trim().length() == 0;
			values.add(value != null && value.getClass().isArray() ? Arrays.deepToString(new Object[] { value })
				: value);
		}
		return isEmpty ? null : values;
	}
}
