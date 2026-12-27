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
package org.eclipse.emf.emfstore.server.exceptions;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/**
 * The model on the server uses a metamodel that the application doesn't accept, for example because the project was
 * upgraded to a newer version of its metamodel.
 *
 * @since 2.9
 */
public class ESPackageNotAcceptedException extends ESException {

	private static final long serialVersionUID = 1L;

	private final TreeSet<String> nsURIs;

	/**
	 * Constructor.
	 *
	 * @param message the message
	 * @param nsURIs the namespace URIs of the packages that are not accepted
	 */
	public ESPackageNotAcceptedException(String message, Set<String> nsURIs) {
		super(message);
		this.nsURIs = new TreeSet<String>(nsURIs);
	}

	/**
	 * @return the namespace URIs of the packages that are not accepted, in alphabetical order
	 */
	public Set<String> getNsURIs() {
		return Collections.unmodifiableSet(nsURIs);
	}
}
