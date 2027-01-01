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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.emfstore.internal.server.merge.ProjectState;
import org.eclipse.emf.emfstore.internal.server.merge.ProjectState.OutsideTarget;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeature;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeatures;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState.Element;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState.Place;

/**
 * The version of a project a web client has: the version it loaded, with the elements it changed. Nothing a client sends
 * is trusted: a version that could not come from editing the model is refused.
 */
final class WebVersion {

	/** What can be an id in a document. */
	private static final Pattern ID = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]{0,99}"); //$NON-NLS-1$

	/** What a client sent makes no sense for the project. */
	static class InvalidEditException extends Exception {
		private static final long serialVersionUID = 1L;

		InvalidEditException(String message) {
			super(message);
		}
	}

	/** The client made its edits with another version of the model than the project has now. */
	static final class OtherModelException extends InvalidEditException {
		private static final long serialVersionUID = 1L;

		OtherModelException(String namespace) {
			super("The edits were made with the model " + namespace //$NON-NLS-1$
				+ ", and the project has another version of it now."); //$NON-NLS-1$
		}
	}

	/** An element as it is put together. */
	private static final class Draft {
		private final EClass eClass;
		private final Map<SlotFeature, Object> values = new LinkedHashMap<SlotFeature, Object>();
		private final Map<SlotFeature, List<Object>> lists = new LinkedHashMap<SlotFeature, List<Object>>();
		/** The contents of features with room for one element, which a state only knows by the element's place. */
		private final Map<SlotFeature, String> children = new LinkedHashMap<SlotFeature, String>();
		private boolean isRoot;

		Draft(EClass eClass) {
			this.eClass = eClass;
		}
	}

	private final SlotState base;
	private final SlotFeatures features;
	private final Map<String, EClass> classes;
	private final Map<String, Draft> drafts = new LinkedHashMap<String, Draft>();
	private final Set<String> deleted = new LinkedHashSet<String>();
	private final Set<String> sent = new LinkedHashSet<String>();

	/**
	 * @param base the version the client loaded
	 * @param features the features of the versions
	 * @param classes the classes of the elements, to which those of new ones are added
	 */
	WebVersion(SlotState base, SlotFeatures features, Map<String, EClass> classes) {
		this.base = base;
		this.features = features;
		this.classes = classes;
	}

	/**
	 * Puts the client's version together.
	 *
	 * @param elements the new and changed elements, each with its changed features
	 * @param deletedIds the ids of the elements the client deleted
	 * @return the version
	 * @throws InvalidEditException if this is not a version of the model
	 */
	SlotState read(Collection<?> elements, Collection<?> deletedIds) throws InvalidEditException {
		for (final Object id : deletedIds) {
			deleted.add(requireText(id, "deleted")); //$NON-NLS-1$
		}
		sent.addAll(deleted);
		copyBase();
		final List<Map<String, Object>> changes = new ArrayList<Map<String, Object>>();
		for (final Object each : elements) {
			final Map<String, Object> change = object(each);
			declare(change);
			changes.add(change);
		}
		for (final Map<String, Object> change : changes) {
			final String id = (String) change.get("id"); //$NON-NLS-1$
			for (final Object name : list(change.get("unset"))) { //$NON-NLS-1$
				clear(drafts.get(id), feature(id, requireText(name, "unset"))); //$NON-NLS-1$
			}
			final Object values = change.get("values"); //$NON-NLS-1$
			for (final Map.Entry<String, Object> value : object(values == null ? Map.of() : values).entrySet()) {
				set(id, feature(id, value.getKey()), value.getValue());
			}
		}
		return build();
	}

	private void copyBase() {
		for (final String id : base.elements()) {
			if (!deleted.contains(id)) {
				drafts.put(id, new Draft(classes.get(id)));
			}
		}
		for (final Map.Entry<String, Draft> entry : drafts.entrySet()) {
			final String id = entry.getKey();
			for (final SlotFeature feature : base.features(id)) {
				if (feature.kind() == SlotFeature.Kind.VALUE) {
					if (isKept(feature, base.value(id, feature))) {
						entry.getValue().values.put(feature, base.value(id, feature));
					}
				} else {
					final List<Object> kept = new ArrayList<Object>();
					for (final Object member : base.list(id, feature)) {
						if (isKept(feature, member)) {
							kept.add(member);
						}
					}
					entry.getValue().lists.put(feature, kept);
				}
			}
			final Place place = base.place(id);
			entry.getValue().isRoot = place.container() == null;
			if (place.container() != null && place.feature().kind() == SlotFeature.Kind.CONTAINS_ONE
				&& drafts.containsKey(place.container())) {
				drafts.get(place.container()).children.put(place.feature(), id);
			}
		}
	}

	/* What refers to a deleted element loses it, whether the client says so or not. */
	private boolean isKept(SlotFeature feature, Object value) {
		if (value instanceof SlotFeature.Entry) {
			return isKept(((SlotFeature.Entry) value).feature(), ((SlotFeature.Entry) value).value());
		}
		return !feature.reference() || !deleted.contains(value);
	}

	private void declare(Map<String, Object> change) throws InvalidEditException {
		final String id = requireText(change.get("id"), "id"); //$NON-NLS-1$ //$NON-NLS-2$
		if (!sent.add(id)) {
			throw new InvalidEditException("The element " + id + " is named twice."); //$NON-NLS-1$ //$NON-NLS-2$
		}
		final boolean isRoot = Boolean.TRUE.equals(change.get("root")); //$NON-NLS-1$
		if (!base.exists(id)) {
			if (!ID.matcher(id).matches()) {
				throw new InvalidEditException("The id " + id + " is not allowed."); //$NON-NLS-1$ //$NON-NLS-2$
			}
			final EClass eClass = eClass(requireText(change.get("class"), "class")); //$NON-NLS-1$ //$NON-NLS-2$
			if (classes.containsKey(id) && classes.get(id) != eClass) {
				throw new InvalidEditException("The element " + id + " exists and is no " + eClass.getName() + '.'); //$NON-NLS-1$ //$NON-NLS-2$
			}
			drafts.put(id, new Draft(eClass));
			classes.put(id, eClass);
		} else if (change.get("class") instanceof String) { //$NON-NLS-1$
			// features of the same name may mean something else now
			final String namespace = namespace((String) change.get("class")); //$NON-NLS-1$
			if (!namespace.equals(namespace(WebMetamodel.getAddress(drafts.get(id).eClass)))) {
				throw new OtherModelException(namespace);
			}
		}
		drafts.get(id).isRoot = isRoot;
	}

	private static String namespace(String address) {
		final int hash = address.indexOf("#//"); //$NON-NLS-1$
		return hash < 0 ? address : address.substring(0, hash);
	}

	private static EClass eClass(String address) throws InvalidEditException {
		final String namespace = namespace(address);
		final EPackage ePackage = EPackage.Registry.INSTANCE.getEPackage(namespace);
		if (ePackage == null) {
			throw new OtherModelException(namespace);
		}
		final Object found = address.length() < namespace.length() + 3 ? null
			: ePackage.getEClassifier(address.substring(namespace.length() + 3));
		if (!(found instanceof EClass) || ((EClass) found).isAbstract() || ((EClass) found).isInterface()) {
			throw new InvalidEditException("There are no elements of the class " + address + '.'); //$NON-NLS-1$
		}
		return (EClass) found;
	}

	private EStructuralFeature feature(String id, String name) throws InvalidEditException {
		final EStructuralFeature feature = drafts.get(id).eClass.getEStructuralFeature(name);
		if (feature == null || !WebModel.isWritten(feature)) {
			throw new InvalidEditException(drafts.get(id).eClass.getName() + " has no feature " + name //$NON-NLS-1$
				+ " that can be edited."); //$NON-NLS-1$
		}
		if (features.unsupported(drafts.get(id).eClass).contains(feature)) {
			throw new InvalidEditException("Changes to " + drafts.get(id).eClass.getName() + '.' + name //$NON-NLS-1$
				+ " can't be merged, because it may refer to the same element more than once."); //$NON-NLS-1$
		}
		return feature;
	}

	private void clear(Draft draft, EStructuralFeature feature) {
		final SlotFeature slotFeature = features.of(feature);
		if (slotFeature != null) {
			draft.values.remove(slotFeature);
			draft.lists.remove(slotFeature);
			draft.children.remove(slotFeature);
		}
	}

	private void set(String id, EStructuralFeature feature, Object value) throws InvalidEditException {
		final Draft draft = drafts.get(id);
		clear(draft, feature);
		final SlotFeature slotFeature = features.of(feature);
		if (slotFeature == null) {
			// the other end of the reference says the same
			return;
		}
		switch (slotFeature.kind()) {
		case VALUE:
			final Object read = value(id, slotFeature, feature, value);
			if (read != null) {
				draft.values.put(slotFeature, read);
			}
			break;
		case CONTAINS_ONE:
			if (value != null) {
				draft.children.put(slotFeature, element(feature, value));
			}
			break;
		case ENTRIES:
			draft.lists.put(slotFeature, entries(id, slotFeature, feature, list(value)));
			break;
		default:
			final Collection<Object> members = new ArrayList<Object>();
			for (final Object member : list(value)) {
				final Object readMember = value(id, slotFeature, feature, member);
				if (readMember == null) {
					throw new InvalidEditException(name(feature) + " can't refer to nothing."); //$NON-NLS-1$
				}
				members.add(readMember);
			}
			if (slotFeature.kind() != SlotFeature.Kind.LIST && new LinkedHashSet<Object>(members).size() < members.size()) {
				throw new InvalidEditException(name(feature) + " holds a value twice."); //$NON-NLS-1$
			}
			draft.lists.put(slotFeature, new ArrayList<Object>(members));
			break;
		}
	}

	private List<Object> entries(String id, SlotFeature map, EStructuralFeature feature, List<?> sentEntries)
		throws InvalidEditException {
		final Draft draft = drafts.get(id);
		final EObject owner = EcoreUtil.create(draft.eClass);
		final Map<SlotFeature.Entry, Integer> numbers = new HashMap<SlotFeature.Entry, Integer>();
		final List<Object> result = new ArrayList<Object>();
		for (final Object each : sentEntries) {
			final List<?> pair = list(each);
			if (pair.size() != 2) {
				throw new InvalidEditException("An entry of " + name(feature) + " needs a feature and a value."); //$NON-NLS-1$ //$NON-NLS-2$
			}
			final EStructuralFeature member = member(draft.eClass, requireText(pair.get(0), name(feature)));
			if (!FeatureMapUtil.getValidator(draft.eClass, feature).isValid(member)) {
				throw new InvalidEditException(name(feature) + " has no entries for " + name(member) + '.'); //$NON-NLS-1$
			}
			if (!SlotFeatures.isSupportedEntry(owner, member)) {
				throw new InvalidEditException("Changes to entries for " + name(member) + " can't be merged."); //$NON-NLS-1$ //$NON-NLS-2$
			}
			final SlotFeature entryFeature = features.entry(map, member);
			final SlotFeature.Entry first = new SlotFeature.Entry(entryFeature,
				value(id, map, member, pair.get(1)), 0);
			if (first.value() == null) {
				throw new InvalidEditException(name(member) + " can't refer to nothing."); //$NON-NLS-1$
			}
			final Integer before = numbers.get(first);
			final int number = before == null ? 0 : before.intValue() + 1;
			numbers.put(first, Integer.valueOf(number));
			result.add(new SlotFeature.Entry(entryFeature, first.value(), number));
		}
		return result;
	}

	private static EStructuralFeature member(EClass owner, String name) throws InvalidEditException {
		final int hash = name.indexOf("#//"); //$NON-NLS-1$
		EStructuralFeature result = null;
		if (hash < 0) {
			result = owner.getEStructuralFeature(name);
		} else {
			final String[] path = name.substring(hash + 3).split("/"); //$NON-NLS-1$
			final EPackage ePackage = EPackage.Registry.INSTANCE.getEPackage(name.substring(0, hash));
			if (ePackage != null && path.length == 2 && ePackage.getEClassifier(path[0]) instanceof EClass) {
				result = ((EClass) ePackage.getEClassifier(path[0])).getEStructuralFeature(path[1]);
			}
		}
		if (result == null) {
			throw new InvalidEditException("There is no feature " + name + '.'); //$NON-NLS-1$
		}
		return result;
	}

	private Object value(String id, SlotFeature slotFeature, EStructuralFeature feature, Object value)
		throws InvalidEditException {
		if (feature instanceof EReference) {
			return value == null ? null : value instanceof Map<?, ?> ? outside(id, slotFeature, feature, object(value))
				: element(feature, value);
		}
		if (value == null) {
			return ProjectState.fromAttribute(null);
		}
		final EDataType type = ((EAttribute) feature).getEAttributeType();
		final String text = requireText(value, name(feature));
		if (!type.isSerializable()) {
			throw new InvalidEditException(name(feature) + " can't be edited."); //$NON-NLS-1$
		}
		// BEGIN SUPRESS CATCH EXCEPTION
		try {
			return ProjectState.fromAttribute(EcoreUtil.createFromString(type, text));
		} catch (final RuntimeException ex) {
			// END SUPRESS CATCH EXCEPTION
			throw new InvalidEditException("The value for " + name(feature) + " is no " + type.getName() + '.'); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/* The id of an element that exists in the client's version. */
	private String element(EStructuralFeature feature, Object value) throws InvalidEditException {
		final String id = requireText(value, name(feature));
		final Draft target = drafts.get(id);
		if (target == null) {
			throw new InvalidEditException(name(feature) + " refers to " + id + ", which doesn't exist."); //$NON-NLS-1$ //$NON-NLS-2$
		}
		final EClass type = ((EReference) feature).getEReferenceType();
		if (type != EcorePackage.Literals.EOBJECT && !type.isSuperTypeOf(target.eClass)) {
			throw new InvalidEditException(
				name(feature) + " can't refer to a " + target.eClass.getName() + '.'); //$NON-NLS-1$
		}
		return id;
	}

	/* EMFStore does not share changes to references out of the project, so only those from before can be named. */
	private Object outside(String id, SlotFeature slotFeature, EStructuralFeature feature, Map<String, Object> value)
		throws InvalidEditException {
		final List<Object> before = new ArrayList<Object>();
		if (base.exists(id)) {
			if (slotFeature.kind() == SlotFeature.Kind.VALUE) {
				before.add(base.value(id, slotFeature));
			} else {
				before.addAll(base.list(id, slotFeature));
			}
		}
		for (final Object each : before) {
			final Object target = each instanceof SlotFeature.Entry ? ((SlotFeature.Entry) each).value() : each;
			if (target instanceof OutsideTarget && EcoreUtil.getURI(((OutsideTarget) target).target()).toString()
				.equals(value.get("href"))) { //$NON-NLS-1$
				return target;
			}
		}
		throw new InvalidEditException(
			name(feature) + " refers to something outside the project, which can't be shared."); //$NON-NLS-1$
	}

	// ---- places

	private SlotState build() throws InvalidEditException {
		final Map<String, Place> places = new HashMap<String, Place>();
		for (final Map.Entry<String, Draft> entry : drafts.entrySet()) {
			for (final Map.Entry<SlotFeature, String> child : entry.getValue().children.entrySet()) {
				place(places, child.getValue(), new Place(entry.getKey(), child.getKey()));
			}
			for (final Map.Entry<SlotFeature, List<Object>> list : entry.getValue().lists.entrySet()) {
				for (final Object member : list.getValue()) {
					if (list.getKey().kind() == SlotFeature.Kind.CONTAINS_MANY) {
						place(places, (String) member, new Place(entry.getKey(), list.getKey()));
					} else if (member instanceof SlotFeature.Entry && ((SlotFeature.Entry) member).isContainment()) {
						place(places, (String) ((SlotFeature.Entry) member).value(),
							new Place(entry.getKey(), ((SlotFeature.Entry) member).feature()));
					}
				}
			}
		}
		final Map<String, List<String>> contents = new HashMap<String, List<String>>();
		for (final Map.Entry<String, Place> place : places.entrySet()) {
			contents.computeIfAbsent(place.getValue().container(), key -> new ArrayList<String>()).add(place.getKey());
		}
		final Set<String> roots = new TreeSet<String>();
		for (final Map.Entry<String, Draft> entry : drafts.entrySet()) {
			if (!places.containsKey(entry.getKey())) {
				if (!entry.getValue().isRoot) {
					throw new InvalidEditException("The element " + entry.getKey() + " has no place."); //$NON-NLS-1$ //$NON-NLS-2$
				}
				roots.add(entry.getKey());
			}
		}
		final SlotState.Builder builder = new SlotState.Builder();
		int count = 0;
		final Deque<String> open = new ArrayDeque<String>(roots);
		while (!open.isEmpty()) {
			final String id = open.remove();
			count++;
			add(builder, id, places.getOrDefault(id, Place.ROOT));
			open.addAll(contents.getOrDefault(id, Collections.<String> emptyList()));
		}
		if (count < drafts.size()) {
			throw new InvalidEditException("Some elements contain each other."); //$NON-NLS-1$
		}
		return builder.roots(roots).build();
	}

	private static void place(Map<String, Place> places, String id, Place place) throws InvalidEditException {
		if (places.put(id, place) != null) {
			throw new InvalidEditException("The element " + id + " is in two places."); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	private void add(SlotState.Builder builder, String id, Place place) {
		final Draft draft = drafts.get(id);
		final Map<SlotFeature, List<Object>> lists = new LinkedHashMap<SlotFeature, List<Object>>(draft.lists);
		lists.values().removeIf(List::isEmpty);
		builder.element(id, new Element(place, draft.values, lists));
	}

	// ---- what was sent

	private static String name(EStructuralFeature feature) {
		return feature.getEContainingClass().getName() + '.' + feature.getName();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> object(Object value) throws InvalidEditException {
		if (!(value instanceof Map<?, ?>)) {
			throw new InvalidEditException("An object is missing."); //$NON-NLS-1$
		}
		return (Map<String, Object>) value;
	}

	private static List<?> list(Object value) throws InvalidEditException {
		if (value == null) {
			return Collections.emptyList();
		} else if (!(value instanceof List<?>)) {
			throw new InvalidEditException("A list is missing."); //$NON-NLS-1$
		}
		return (List<?>) value;
	}

	private static String requireText(Object value, String what) throws InvalidEditException {
		if (!(value instanceof String)) {
			throw new InvalidEditException("The text for " + what + " is missing."); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return (String) value;
	}
}
