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
package org.eclipse.emf.emfstore.internal.client.model.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.util.EObjectChangeNotifier;

/**
 * Remembers the references that EMFStore cuts after a command that deleted elements, so that undo can restore them.
 * <p>
 * When a command has removed an element from a project, EMFStore cuts the references between the element or its
 * contents and the rest of the project. The command has finished by then and does not know about it. Its undo and redo
 * expect the model as the command left it, so the cuts are taken back right before either.
 * </p>
 */
public final class CutReferences {

	private static final Map<Command, List<Cut>> CUTS = Collections.synchronizedMap(new WeakHashMap<Command, List<Cut>>());

	private static final ThreadLocal<List<RestoredList>> RESTORED = new ThreadLocal<List<RestoredList>>();

	private static final Map<Command, List<Adoption>> ADOPTIONS = Collections
		.synchronizedMap(new WeakHashMap<Command, List<Adoption>>());

	private CutReferences() {
		// static only
	}

	/**
	 * Remembers the values of a reference that is about to be cut, for the running command. Does nothing if no command
	 * is running, or if the values are remembered already.
	 *
	 * @param projectSpace the project space that has the element, or had it before the command
	 * @param owner the element with the reference
	 * @param reference the reference
	 * @param referenced the elements that are cut from it, whose opposite references change too
	 */
	public static void beforeCut(ProjectSpace projectSpace, EObject owner, EReference reference,
		Iterable<? extends EObject> referenced) {
		final Command command = UndoHistory.getRunningCommand();
		if (command == null) {
			return;
		}
		List<Cut> cuts;
		synchronized (CUTS) {
			cuts = CUTS.get(command);
			if (cuts == null) {
				cuts = new ArrayList<Cut>();
				CUTS.put(command, cuts);
			}
		}
		remember(cuts, projectSpace, owner, reference);
		if (reference.getEOpposite() != null) {
			for (final EObject element : referenced) {
				remember(cuts, projectSpace, element, reference.getEOpposite());
			}
		}
	}

	private static void remember(List<Cut> cuts, ProjectSpace projectSpace, EObject owner, EReference reference) {
		// the references in a feature map have their places among its other entries
		final EAttribute map = FeatureMaps.getStore(owner, reference);
		final EStructuralFeature feature = map == null ? reference : map;
		for (final Cut cut : cuts) {
			if (cut.owner == owner && cut.feature == feature) {
				return;
			}
		}
		cuts.add(new Cut(projectSpace, owner, feature));
	}

	/**
	 * Remembers an element that EMFStore just added to the project because the running command refers to it.
	 *
	 * @param projectSpace the project space
	 * @param element the element
	 */
	public static void adopted(ProjectSpace projectSpace, EObject element) {
		final Command command = UndoHistory.getRunningCommand();
		if (command == null) {
			return;
		}
		List<Adoption> adoptions = ADOPTIONS.get(command);
		if (adoptions == null) {
			adoptions = new ArrayList<Adoption>();
			ADOPTIONS.put(command, adoptions);
		}
		adoptions.add(new Adoption(projectSpace, element));
	}

	/**
	 * Returns the elements that EMFStore has to add to a project again because the running command is being redone.
	 *
	 * @param projectSpace the project space
	 * @return the elements
	 */
	public static List<EObject> takeAdoptedAgain(ProjectSpace projectSpace) {
		final List<EObject> result = new ArrayList<EObject>();
		final Command command = UndoHistory.getRunningCommand();
		if (command != null) {
			for (final Adoption adoption : adoptionsOf(command)) {
				if (adoption.again && adoption.projectSpace == projectSpace) {
					adoption.again = false;
					result.add(adoption.element);
				}
			}
		}
		return result;
	}

	private static List<Adoption> adoptionsOf(Command command) {
		final List<Adoption> result = new ArrayList<Adoption>();
		for (final Command part : UndoHistory.partsOf(command)) {
			final List<Adoption> adoptions = ADOPTIONS.get(part);
			if (adoptions != null) {
				result.addAll(adoptions);
			}
		}
		return result;
	}

	/**
	 * Takes back what EMFStore did after a command was last executed or redone: it cut references to deleted elements,
	 * and added referenced elements to the project.
	 *
	 * @param command the command that is about to be undone
	 */
	public static void beforeUndo(Command command) {
		restore(command);
		for (final Adoption adoption : adoptionsOf(command)) {
			// recorded, as adding it was
			adoption.projectSpace.getProject().getModelElements().remove(adoption.element);
		}
	}

	/**
	 * Takes back what EMFStore did after a command was undone.
	 *
	 * @param command the command that is about to be redone
	 */
	public static void beforeRedo(Command command) {
		restore(command);
		for (final Adoption adoption : adoptionsOf(command)) {
			adoption.again = true;
		}
	}

	/** Nothing is recorded, because the operation that brings the deleted elements back has their references. */
	private static void restore(Command command) {
		final List<Cut> toRestore = new ArrayList<Cut>();
		final List<RestoredList> restored = new ArrayList<RestoredList>();
		for (final Command part : UndoHistory.partsOf(command)) {
			final List<Cut> cuts = CUTS.get(part);
			if (cuts == null) {
				continue;
			}
			for (final Cut cut : new ArrayList<Cut>(cuts)) {
				if (!cut.undoneByCommand) {
					toRestore.add(cut);
					cuts.remove(cut);
				}
				if (cut.isOrdered()) {
					restored.add(new RestoredList(cut));
				}
			}
		}
		RESTORED.set(restored);
		// the second round puts entries in order that the first added to opposite references
		EObjectChangeNotifier.restoreReferences(new Runnable() {
			public void run() {
				for (int round = 0; round < 2; round++) {
					for (final Cut cut : toRestore) {
						cut.restore();
					}
				}
			}
		});
	}

	/**
	 * Notes that the undo of a command takes back itself what was cut and added after it.
	 *
	 * @param command a command that was just executed
	 */
	public static void undoneByCommand(Command command) {
		ADOPTIONS.remove(command);
		final List<Cut> cuts = CUTS.get(command);
		if (cuts != null) {
			for (final Cut cut : cuts) {
				cut.undoneByCommand = true;
			}
		}
	}

	/**
	 * Returns the lists of references of a project that the command being undone or redone gets back, once.
	 *
	 * @param projectSpace the project space
	 * @return the lists
	 */
	public static List<RestoredList> takeRestored(ProjectSpace projectSpace) {
		final List<RestoredList> result = new ArrayList<RestoredList>();
		final List<RestoredList> restored = RESTORED.get();
		if (restored != null) {
			for (final RestoredList list : new ArrayList<RestoredList>(restored)) {
				if (list.projectSpace == projectSpace) {
					result.add(list);
					restored.remove(list);
				}
			}
			if (restored.isEmpty()) {
				RESTORED.remove();
			}
		}
		return result;
	}

	/** A list of references that is restored, as it was before. */
	public static final class RestoredList {

		private final ProjectSpace projectSpace;
		private final EObject owner;
		private final EReference reference;
		private final List<EObject> before;

		@SuppressWarnings("unchecked")
		private RestoredList(Cut cut) {
			projectSpace = cut.projectSpace;
			owner = cut.owner;
			reference = (EReference) cut.feature;
			before = new ArrayList<EObject>((List<EObject>) owner.eGet(reference));
		}

		/**
		 * Returns the element with the list.
		 *
		 * @return the element
		 */
		public EObject getOwner() {
			return owner;
		}

		/**
		 * Returns the reference with the list.
		 *
		 * @return the reference
		 */
		public EReference getReference() {
			return reference;
		}

		/**
		 * Returns what was in the list before it was restored.
		 *
		 * @return the referenced elements
		 */
		public List<EObject> getBefore() {
			return before;
		}
	}

	/** An element that was added to the project because a command refers to it. */
	private static final class Adoption {

		private final ProjectSpace projectSpace;
		private final EObject element;
		private boolean again;

		Adoption(ProjectSpace projectSpace, EObject element) {
			this.projectSpace = projectSpace;
			this.element = element;
		}
	}

	/** The value of a feature before it was cut. */
	private static final class Cut {

		private final ProjectSpace projectSpace;
		private final EObject owner;
		private final EStructuralFeature feature;
		private final Object value;
		private boolean undoneByCommand;

		Cut(ProjectSpace projectSpace, EObject owner, EStructuralFeature feature) {
			this.projectSpace = projectSpace;
			this.owner = owner;
			this.feature = feature;
			final Object current = owner.eGet(feature);
			value = feature.isMany() ? new ArrayList<Object>((List<?>) current) : current;
		}

		boolean isOrdered() {
			return feature instanceof EReference && feature.isMany() && feature.isUnique()
				&& !((EReference) feature).isContainment();
		}

		void restore() {
			projectSpace.getOperationManager().stopChangeRecording();
			try {
				if (feature.isMany()) {
					@SuppressWarnings("unchecked")
					final EList<Object> list = (EList<Object>) owner.eGet(feature);
					restore(list, (List<?>) value);
				} else if (owner.eGet(feature) != value) {
					owner.eSet(feature, value);
				}
			} finally {
				projectSpace.getOperationManager().startChangeRecording();
			}
		}

		private static void restore(EList<Object> list, List<?> values) {
			for (int i = 0; i < values.size(); i++) {
				final Object wanted = values.get(i);
				if (i < list.size() && same(list.get(i), wanted)) {
					continue;
				}
				int from = i + 1;
				while (from < list.size() && !same(list.get(from), wanted)) {
					from++;
				}
				if (from < list.size()) {
					list.move(i, from);
				} else {
					list.add(Math.min(i, list.size()), wanted);
				}
			}
		}

		private static boolean same(Object one, Object other) {
			return one == null ? other == null : one.equals(other);
		}
	}
}
