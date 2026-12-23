/*******************************************************************************
 * Copyright (c) 2011-2016 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Johannes Faltermeier - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.server.auth;

/**
 * A PasswordHash Generator is able to generate a hash using a newly created salt for a given password. Moreover it is
 * able to verify if a password matches a stored hash/salt.
 *
 * @author Johannes Faltermeier
 * @since 1.9
 *
 */
public interface ESPasswordHashGenerator {

	/**
	 * This method will hash the password using a newly generated salt. Hash and salt will be returned.
	 *
	 * @param password the password to hash
	 * @return a {@link ESHashAndSalt}
	 */
	ESHashAndSalt hashPassword(String password);

	/**
	 * Verifies if the given password matches the hash/salt.
	 *
	 * @param password the password to verify
	 * @param hash the saved hash
	 * @param salt the saved salt
	 * @return <code>true</code> if password matches, <code>false</code> otherwise
	 */
	boolean verifyPassword(String password, String hash, String salt);

	/**
	 * Whether a stored hash was made with an older, weaker function than {@link #hashPassword(String)} uses now. The
	 * server then replaces it the next time the user logs in, because only then does it know the password.
	 *
	 * @param hash the saved hash
	 * @return <code>true</code> if the hash should be replaced, by default <code>false</code>
	 * @since 2.0
	 */
	default boolean needsRehash(String hash) {
		return false;
	}

	/**
	 * Whether a value looks like a hash this generator made or can verify, rather than like a password. It keeps the
	 * server from hashing a hash when it replaces passwords stored as plain text.
	 *
	 * @param value the stored value
	 * @return <code>true</code> if it is a hash, by default <code>false</code>
	 * @since 2.0
	 */
	default boolean isHash(String value) {
		return false;
	}

	/**
	 * Wrapper interface for a hash/salt pair.
	 *
	 * @author Johannes Faltermeier
	 *
	 */
	interface ESHashAndSalt {
		/**
		 * A separator char helping to separate hashes and salts.
		 */
		String SEPARATOR = " "; //$NON-NLS-1$

		/**
		 * @return the hash
		 */
		String getHash();

		/**
		 *
		 * @return the salt
		 */
		String getSalt();
	}

}
