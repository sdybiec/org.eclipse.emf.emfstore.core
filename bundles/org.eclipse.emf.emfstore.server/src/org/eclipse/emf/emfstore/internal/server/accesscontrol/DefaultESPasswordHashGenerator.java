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
package org.eclipse.emf.emfstore.internal.server.accesscontrol;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.apache.commons.codec.digest.DigestUtils;
import org.eclipse.emf.emfstore.server.auth.ESPasswordHashGenerator;

/**
 * Hashes passwords with PBKDF2 and a random salt. A hash names its function and its number of rounds, as in
 * <code>pbkdf2-sha512$210000$...</code>, so both can change without invalidating stored passwords. Hashes of EMFStore
 * 1.x, 129 rounds of SHA-512, are still verified; see {@link #needsRehash(String)}.
 *
 * @author Johannes Faltermeier
 */
public class DefaultESPasswordHashGenerator implements ESPasswordHashGenerator {

	/** The number of rounds of new hashes: OWASP's recommendation for PBKDF2 with HMAC-SHA512. */
	protected static final int DEFAULT_ROUNDS = 210000;

	private static final String PREFIX = "pbkdf2-sha512$"; //$NON-NLS-1$
	private static final String FUNCTION = "PBKDF2WithHmacSHA512"; //$NON-NLS-1$
	/* a stored hash must not make a login take minutes */
	private static final int MAX_ROUNDS = 10000000;
	private static final int HASH_BITS = 512;
	private static final int SALT_BYTES = 16;
	private static final Pattern LEGACY_HASH = Pattern.compile("[0-9a-f]{128}"); //$NON-NLS-1$
	private static final SecureRandom RANDOM = new SecureRandom();

	private final int rounds;

	/** Hashes with the recommended number of rounds. */
	public DefaultESPasswordHashGenerator() {
		this(DEFAULT_ROUNDS);
	}

	/**
	 * For tests, which log in all the time and don't need strong hashes.
	 *
	 * @param rounds the number of rounds of new hashes
	 */
	protected DefaultESPasswordHashGenerator(int rounds) {
		this.rounds = rounds;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.server.auth.ESPasswordHashGenerator#hashPassword(java.lang.String)
	 */
	public ESHashAndSalt hashPassword(String password) {
		final String salt = generateSalt();
		return org.eclipse.emf.emfstore.server.auth.ESHashAndSalt.create(
			PREFIX + rounds + '$' + derive(password, salt, rounds), salt);
	}

	/**
	 * Generates a random salt.
	 *
	 * @return the salt, which must not contain a blank
	 */
	protected String generateSalt() {
		final byte[] salt = new byte[SALT_BYTES];
		RANDOM.nextBytes(salt);
		return Base64.getEncoder().encodeToString(salt);
	}

	private static String derive(String password, String salt, int iterations) {
		final PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt.getBytes(StandardCharsets.UTF_8), iterations,
			HASH_BITS);
		try {
			return Base64.getEncoder()
				.encodeToString(SecretKeyFactory.getInstance(FUNCTION).generateSecret(spec).getEncoded());
		} catch (final GeneralSecurityException ex) {
			throw new IllegalStateException("This Java runtime lacks " + FUNCTION, ex); //$NON-NLS-1$
		} finally {
			spec.clearPassword();
		}
	}

	/* the function of EMFStore 1.x */
	private static String createLegacyHash(String password, String salt) {
		String hash = DigestUtils.sha512Hex(password + salt);
		for (int i = 0; i < 128; i++) {
			if (i % 2 == 0) {
				hash = DigestUtils.sha512Hex(hash + salt);
			} else {
				hash = DigestUtils.sha512Hex(salt + hash);
			}
		}
		return hash;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.server.auth.ESPasswordHashGenerator#verifyPassword(java.lang.String,
	 *      java.lang.String, java.lang.String)
	 */
	public boolean verifyPassword(String password, String hash, String salt) {
		if (password == null || hash == null || salt == null) {
			return false;
		}
		if (!hash.startsWith(PREFIX)) {
			return areEqual(hash, createLegacyHash(password, salt));
		}
		final int hashRounds = getRounds(hash);
		return hashRounds > 0 && areEqual(hash, PREFIX + hashRounds + '$' + derive(password, salt, hashRounds));
	}

	/* takes the same time wherever the difference is */
	private static boolean areEqual(String expected, String actual) {
		return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
	}

	private static int getRounds(String hash) {
		final int end = hash.indexOf('$', PREFIX.length());
		if (end < 0) {
			return -1;
		}
		try {
			final int result = Integer.parseInt(hash.substring(PREFIX.length(), end));
			return result > MAX_ROUNDS ? -1 : result;
		} catch (final NumberFormatException ex) {
			return -1;
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.server.auth.ESPasswordHashGenerator#needsRehash(java.lang.String)
	 */
	@Override
	public boolean needsRehash(String hash) {
		return !hash.startsWith(PREFIX) || getRounds(hash) < rounds;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.server.auth.ESPasswordHashGenerator#isHash(java.lang.String)
	 */
	@Override
	public boolean isHash(String value) {
		return value.startsWith(PREFIX) && getRounds(value) > 0 || LEGACY_HASH.matcher(value).matches();
	}
}
