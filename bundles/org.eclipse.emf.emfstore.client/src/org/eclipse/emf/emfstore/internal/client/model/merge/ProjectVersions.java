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
package org.eclipse.emf.emfstore.internal.client.model.merge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.server.merge.ProjectState;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeature;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeatures;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState.Element;

/**
 * The three versions of a project to merge, limited to the elements the merge needs. These are the ones that are not
 * the same in all three versions; the elements they contain or refer to in any of them; and all containers of these.
 * Each is read when it is first needed, so the cost depends on the size of the changes and not on that of the project.
 * <p>
 * All other elements are the same in every version and in the merged one, with one exception: when two elements want
 * one place, or contain each other, the merge puts one at the top level, which can change the lists of an unchanged
 * container. {@link #includeAll()} is for that.
 */
final class ProjectVersions {

	private final SlotFeatures features;
	private final Map<String, EClass> classes;
	/** The project and its elements read so far; {@code null} is an element that it does not have. */
	private Project project;
	private ProjectState.Reader reader;
	private final Map<String, Element> mine = new HashMap<String, Element>();
	/** The elements that reversing the local changes touched, in the base version. */
	private final Map<String, Element> changedByMe = new LinkedHashMap<String, Element>();
	/** The elements that the incoming changes touched, in their version. */
	private final Map<String, Element> changedByThem = new LinkedHashMap<String, Element>();
	private final Set<String> elements = new LinkedHashSet<String>();
	private boolean isAll;
	private String unsupported;
	private SlotState baseState;
	private SlotState myState;
	private SlotState theirState;

	/**
	 * @param project the project with the local changes
	 * @param features the features read
	 * @param classes takes the class of every element read, by id
	 */
	ProjectVersions(Project project, SlotFeatures features, Map<String, EClass> classes) {
		this.project = project;
		this.features = features;
		this.classes = classes;
		reader = new ProjectState.Reader(project, features);
	}

	/**
	 * Reads the base version of the elements the local changes touched.
	 *
	 * @param copy the project without the local changes
	 * @param ids the elements
	 */
	void readBase(Project copy, Collection<String> ids) {
		final ProjectState.Reader ofCopy = new ProjectState.Reader(copy, features);
		for (final String id : ids) {
			changedByMe.put(id, share(read(ofCopy, copy, id), mine(id)));
		}
		noteUnsupported(ofCopy);
	}

	/**
	 * Reads their version of the elements the incoming changes touched, and finds the elements to merge.
	 *
	 * @param copy the project with the incoming changes and without the local ones
	 * @param ids the elements
	 */
	void readTheirs(Project copy, Collection<String> ids) {
		final ProjectState.Reader ofCopy = new ProjectState.Reader(copy, features);
		for (final String id : ids) {
			changedByThem.put(id, share(read(ofCopy, copy, id), base(id)));
		}
		noteUnsupported(ofCopy);
		noteUnsupported(reader);
		update();
	}

	private void noteUnsupported(ProjectState.Reader ofChanged) {
		if (unsupported == null) {
			unsupported = ofChanged.unsupported();
		}
	}

	private Element read(ProjectState.Reader from, Project of, String id) {
		final Element element = from.read(id);
		if (element != null) {
			final EObject object = of.getIdToEObjectMapping().get(id);
			classes.put(id, object.eClass());
		}
		return element;
	}

	/** Uses the same object for an element that is the same in another version. */
	private static Element share(Element element, Element other) {
		return element != null && element.equals(other) ? other : element;
	}

	private Element mine(String id) {
		if (!mine.containsKey(id)) {
			mine.put(id, read(reader, project, id));
		}
		return mine.get(id);
	}

	private Element base(String id) {
		return changedByMe.containsKey(id) ? changedByMe.get(id) : mine(id);
	}

	private Element theirs(String id) {
		return changedByThem.containsKey(id) ? changedByThem.get(id) : base(id);
	}

	/**
	 * Compares the elements to merge with those in the project, which now has the incoming changes instead of the local
	 * ones. If any differs, for example because a listener changed it, their version becomes what the project has.
	 *
	 * @param changedProject the project
	 * @return the first difference, or {@code null}
	 */
	String replaceTheirs(Project changedProject) {
		// an element not read so far is outside the merge: what the project has now stays
		project = changedProject;
		reader = new ProjectState.Reader(changedProject, features);
		String difference = null;
		final Set<String> compared = new HashSet<String>();
		boolean again = true;
		while (again) {
			again = false;
			final ProjectState.Reader now = new ProjectState.Reader(changedProject, features);
			for (final String id : new ArrayList<String>(elements)) {
				if (!compared.add(id)) {
					continue;
				}
				final Element expected = theirs(id);
				final Element element = read(now, changedProject, id);
				if (element == null ? expected != null : !element.equals(expected)) {
					changedByThem.put(id, element);
					again = true;
					if (difference == null) {
						difference = id + " is " + element + " but not " + expected; //$NON-NLS-1$ //$NON-NLS-2$
					}
				}
			}
			if (again) {
				update();
			}
		}
		return difference;
	}

	/** Includes every element of any version. */
	void includeAll() {
		isAll = true;
		reader.indexIds();
		update();
	}

	/** @return whether every element is included */
	boolean isAll() {
		return isAll;
	}

	/**
	 * Reads the elements to merge from the project as it is now.
	 *
	 * @param changedProject the project
	 * @return their state
	 */
	SlotState read(Project changedProject) {
		final ProjectState.Reader now = new ProjectState.Reader(changedProject, features);
		final Map<String, Element> read = new HashMap<String, Element>();
		for (final String id : elements) {
			read.put(id, now.read(id));
		}
		return state(new Version() {
			public Element get(String id) {
				return read.get(id);
			}
		});
	}

	private void update() {
		elements.clear();
		final Set<String> candidates = new LinkedHashSet<String>();
		// the changes were reversed last to first
		final List<String> reversed = new ArrayList<String>(changedByMe.keySet());
		Collections.reverse(reversed);
		candidates.addAll(reversed);
		candidates.addAll(changedByThem.keySet());
		if (isAll) {
			elements.addAll(candidates);
			elements.addAll(project.getIdToEObjectMapping().keySet());
		} else {
			for (final String id : candidates) {
				if (mine(id) != base(id) || base(id) != theirs(id)) {
					elements.add(id);
				}
			}
			for (final String id : new ArrayList<String>(elements)) {
				addNeighbors(mine(id));
				addNeighbors(base(id));
				addNeighbors(theirs(id));
			}
			final Deque<String> open = new ArrayDeque<String>(elements);
			while (!open.isEmpty()) {
				final String id = open.remove();
				for (final Element element : new Element[] { mine(id), base(id), theirs(id) }) {
					if (element != null && element.place().container() != null
						&& elements.add(element.place().container())) {
						open.add(element.place().container());
					}
				}
			}
		}
		myState = state(new Version() {
			public Element get(String id) {
				return mine(id);
			}
		});
		baseState = state(new Version() {
			public Element get(String id) {
				return base(id);
			}
		});
		theirState = state(new Version() {
			public Element get(String id) {
				return theirs(id);
			}
		});
	}

	private void addNeighbors(Element element) {
		if (element == null) {
			return;
		}
		for (final Map.Entry<SlotFeature, Object> value : element.values().entrySet()) {
			addNeighbor(value.getKey(), value.getValue());
		}
		for (final Map.Entry<SlotFeature, List<Object>> list : element.lists().entrySet()) {
			for (final Object member : list.getValue()) {
				if (member instanceof SlotFeature.Entry) {
					addNeighbor(((SlotFeature.Entry) member).feature(), ((SlotFeature.Entry) member).value());
				} else {
					addNeighbor(list.getKey(), member);
				}
			}
		}
	}

	private void addNeighbor(SlotFeature feature, Object value) {
		if (feature.reference() && value instanceof String) {
			elements.add((String) value);
		}
	}

	private interface Version {
		Element get(String id);
	}

	/** Collects a version's elements, containers before their contents, and the top-level ones sorted. */
	private SlotState state(Version version) {
		final SlotState.Builder builder = new SlotState.Builder();
		final Set<String> roots = new TreeSet<String>();
		for (final String id : elements) {
			final Deque<String> path = new ArrayDeque<String>();
			for (String current = id; current != null && builder.get(current) == null;) {
				final Element element = version.get(current);
				if (element == null) {
					break;
				}
				path.push(current);
				current = element.place().container();
			}
			for (final String next : path) {
				final Element element = version.get(next);
				builder.element(next, element);
				if (element.place().container() == null) {
					roots.add(next);
				}
			}
		}
		return builder.roots(roots).build();
	}

	/** @return a feature with a value in an element that was changed that the merge does not support, or {@code null} */
	String unsupported() {
		return unsupported;
	}

	/** @return the version both sides started from */
	SlotState base() {
		return baseState;
	}

	/** @return this client's version */
	SlotState mine() {
		return myState;
	}

	/** @return the server's version */
	SlotState theirs() {
		return theirState;
	}
}
