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

import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.emf.common.notify.Adapter;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;

/**
 * Holds a model element's id on the element itself.
 * <p>
 * The id travels with the element through removal, rollback and undo, and a copy of the element does not get it,
 * because EMF does not copy adapters. Adding the adapter is not a change to the model, so it needs no write
 * transaction and is never recorded or undone.
 * <p>
 * For now the collection's id maps stay authoritative and the adapter shadows them: every id the maps assign is
 * also put here, and {@link #verify(EObject, String)} reports where the two disagree. The system property
 * {@value #VERIFY_PROPERTY} chooses what a disagreement does: {@code log} (the default), {@code fail} or
 * {@code off}.
 */
public final class ModelElementIdAdapter extends AdapterImpl {

	/** The system property choosing what a disagreement between the adapter and the id maps does. */
	public static final String VERIFY_PROPERTY = "emfstore.ids.verify"; //$NON-NLS-1$

	private static final AtomicLong MISMATCHES = new AtomicLong();

	private String id;

	// the collection that holds this element's id while the element is not in it, and in which of its commands
	private Object holder;
	private long holdGeneration;

	private ModelElementIdAdapter(String id) {
		this.id = id;
	}

	/**
	 * Marks the id an element holds as held for it by a collection the element is not in, until the collection's
	 * generation changes.
	 *
	 * @param element the element, which must hold an id
	 * @param holder the collection
	 * @param generation the collection's current generation
	 */
	public static void hold(EObject element, Object holder, long generation) {
		final ModelElementIdAdapter adapter = find(element);
		if (adapter != null) {
			adapter.holder = holder;
			adapter.holdGeneration = generation;
		}
	}

	/**
	 * Returns whether a collection holds the element's id for it in the given generation.
	 *
	 * @param element the element
	 * @param holder the collection
	 * @param generation the collection's current generation
	 * @return whether the id is held
	 */
	public static boolean isHeld(EObject element, Object holder, long generation) {
		final ModelElementIdAdapter adapter = find(element);
		return adapter != null && adapter.holder == holder && adapter.holdGeneration == generation;
	}

	/**
	 * Stops holding an element's id.
	 *
	 * @param element the element
	 */
	public static void release(EObject element) {
		final ModelElementIdAdapter adapter = find(element);
		if (adapter != null) {
			adapter.holder = null;
		}
	}

	/**
	 * Returns the id held on an element.
	 *
	 * @param element the element
	 * @return its id, or {@code null} if it has none
	 */
	public static String getId(EObject element) {
		final ModelElementIdAdapter adapter = find(element);
		return adapter == null ? null : adapter.id;
	}

	/**
	 * Puts an id on an element, replacing any id it had.
	 *
	 * @param element the element
	 * @param id the id; {@code null} removes the element's id
	 */
	public static void setId(EObject element, String id) {
		if (element == null) {
			// ids are allocated for elements an operation has not created yet
			return;
		}
		final ModelElementIdAdapter adapter = find(element);
		if (adapter != null) {
			if (id == null) {
				element.eAdapters().remove(adapter);
			} else {
				adapter.id = id;
			}
		} else if (id != null) {
			element.eAdapters().add(new ModelElementIdAdapter(id));
		}
	}

	/**
	 * Checks the id held on an element against the id the collection's maps give it, and reports a disagreement
	 * as {@value #VERIFY_PROPERTY} says. An element without an id on it is not a disagreement: the maps may have
	 * assigned the id where nothing put it on the element yet.
	 *
	 * @param element the element
	 * @param mappedId the id the maps give the element
	 * @return whether the two agree
	 */
	public static boolean verify(EObject element, String mappedId) {
		final String held = getId(element);
		if (held == null || mappedId == null || held.equals(mappedId)) {
			return true;
		}
		if (isVerifyOff()) {
			return true;
		}
		reportDisagreement("Element id maps disagree with the element: " + element.eClass().getName() //$NON-NLS-1$
			+ " holds id " + held + " but the maps give it " + mappedId); //$NON-NLS-1$ //$NON-NLS-2$
		return false;
	}

	/**
	 * Returns whether {@value #VERIFY_PROPERTY} turns the checks off.
	 *
	 * @return whether ids are not checked
	 */
	public static boolean isVerifyOff() {
		return "off".equals(System.getProperty(VERIFY_PROPERTY, "log")); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * Reports a disagreement about ids as {@value #VERIFY_PROPERTY} says: logs it (the default), throws, or, with
	 * {@code off}, ignores it.
	 *
	 * @param message what disagrees
	 */
	public static void reportDisagreement(String message) {
		final String mode = System.getProperty(VERIFY_PROPERTY, "log"); //$NON-NLS-1$
		if ("off".equals(mode)) { //$NON-NLS-1$
			return;
		}
		MISMATCHES.incrementAndGet();
		if ("fail".equals(mode)) { //$NON-NLS-1$
			throw new IllegalStateException(message);
		}
		ModelUtil.logWarning(message);
	}

	/**
	 * Returns how many disagreements {@link #verify(EObject, String)} has found in this JVM.
	 *
	 * @return the number of disagreements
	 */
	public static long getMismatchCount() {
		return MISMATCHES.get();
	}

	private static ModelElementIdAdapter find(EObject element) {
		if (element == null) {
			return null;
		}
		final EList<Adapter> adapters = element.eAdapters();
		for (int i = 0; i < adapters.size(); i++) {
			final Adapter adapter = adapters.get(i);
			if (adapter instanceof ModelElementIdAdapter) {
				return (ModelElementIdAdapter) adapter;
			}
		}
		return null;
	}

	@Override
	public boolean isAdapterForType(Object type) {
		return type == ModelElementIdAdapter.class;
	}
}
