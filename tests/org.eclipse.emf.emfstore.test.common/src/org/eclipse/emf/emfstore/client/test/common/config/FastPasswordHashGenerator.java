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
package org.eclipse.emf.emfstore.client.test.common.config;

import org.eclipse.emf.emfstore.internal.server.accesscontrol.DefaultESPasswordHashGenerator;

/**
 * Hashes passwords as a real server does, but with few rounds: tests log in so often that the rounds of a real server
 * took up to half of their time. <code>-Demfstore.test.realPasswordHashes=true</code> uses the real number, which the
 * performance scenarios need.
 */
public class FastPasswordHashGenerator extends DefaultESPasswordHashGenerator {

	private static final int ROUNDS = 1000;

	/** Creates the generator. */
	public FastPasswordHashGenerator() {
		super(Boolean.getBoolean("emfstore.test.realPasswordHashes") ? DEFAULT_ROUNDS : ROUNDS); //$NON-NLS-1$
	}
}
