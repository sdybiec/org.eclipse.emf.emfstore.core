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
package org.eclipse.emf.emfstore.client;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

/**
 * Two or more elements in one list that have the same key. A key is the values of the attributes that the list's
 * reference names in its {@link EReference#getEKeys() eKeys}. EMF expects a key to be unique within the list, but two
 * users who edit at the same time can use the same one, and a merge keeps both elements.
 *
 * @see ESLocalProject#findDuplicateKeys()
 * @see org.eclipse.emf.emfstore.client.observer.ESDuplicateKeyObserver
 * @since 2.1
 * @noextend This class is not intended to be subclassed by clients.
 */
public final class ESDuplicateKey {

	private final EObject owner;
	private final EReference reference;
	private final List<Object> values;
	private final List<EObject> elements;
	private final List<EObject> localElements;
	private final List<EObject> incomingElements;

	/**
	 * @param owner the element with the list
	 * @param reference the reference whose list it is
	 * @param values the key's values, in the order of the reference's key attributes
	 * @param elements the elements with this key, in the order of the list
	 * @param localElements those that got into the list, or got their key, by changes not committed yet
	 * @param incomingElements those that got into the list, or got their key, by changes just received
	 */
	public ESDuplicateKey(EObject owner, EReference reference, List<?> values, Collection<? extends EObject> elements,
		Collection<? extends EObject> localElements, Collection<? extends EObject> incomingElements) {
		this.owner = owner;
		this.reference = reference;
		this.values = Collections.unmodifiableList(new ArrayList<Object>(values));
		this.elements = Collections.unmodifiableList(new ArrayList<EObject>(elements));
		this.localElements = Collections.unmodifiableList(new ArrayList<EObject>(localElements));
		this.incomingElements = Collections.unmodifiableList(new ArrayList<EObject>(incomingElements));
	}

	/**
	 * @return the element with the list
	 */
	public EObject getOwner() {
		return owner;
	}

	/**
	 * @return the reference whose list it is
	 */
	public EReference getReference() {
		return reference;
	}

	/**
	 * @return the attributes that make up the key
	 */
	public List<EAttribute> getKeys() {
		return Collections.unmodifiableList(reference.getEKeys());
	}

	/**
	 * @return the key's values, in the order of {@link #getKeys()}; a value can be {@code null}
	 */
	public List<Object> getValues() {
		return values;
	}

	/**
	 * @return all elements in the list that have this key, in the order of the list; at least two
	 */
	public List<EObject> getElements() {
		return elements;
	}

	/**
	 * @return those of the {@link #getElements() elements} that were added to the list, or whose key was changed, by
	 *         local changes that are not committed yet. An element that both sides changed is in
	 *         {@link #getIncomingElements()} too. Empty in the result of {@link ESLocalProject#findDuplicateKeys()}.
	 */
	public List<EObject> getLocalElements() {
		return localElements;
	}

	/**
	 * @return those of the {@link #getElements() elements} that were added to the list, or whose key was changed, by
	 *         the changes that the update or sync received. Empty before a commit and in the result of
	 *         {@link ESLocalProject#findDuplicateKeys()}.
	 */
	public List<EObject> getIncomingElements() {
		return incomingElements;
	}

	@Override
	public String toString() {
		final StringBuilder key = new StringBuilder();
		for (int i = 0; i < values.size(); i++) {
			key.append(i == 0 ? "" : ", ").append(reference.getEKeys().get(i).getName()).append('=') //$NON-NLS-1$ //$NON-NLS-2$
				.append(values.get(i));
		}
		return "ESDuplicateKey[" + owner.eClass().getName() + "." + reference.getName() + ": " + key + ", " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			+ elements.size() + " elements]"; //$NON-NLS-1$
	}
}
