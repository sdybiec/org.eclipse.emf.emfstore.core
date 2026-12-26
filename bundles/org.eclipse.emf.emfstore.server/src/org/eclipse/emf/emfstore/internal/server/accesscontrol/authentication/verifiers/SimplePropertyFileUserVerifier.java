/*******************************************************************************
 * Copyright (c) 2008-2015 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server.accesscontrol.authentication.verifiers;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.PropertiesFile;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.server.auth.ESPasswordHashGenerator;
import org.eclipse.emf.emfstore.server.auth.ESPasswordHashGenerator.ESHashAndSalt;
import org.eclipse.emf.emfstore.server.model.ESOrgUnitProvider;

/**
 * Verifies users against a properties file with one <code>name = password</code> entry per user.
 * <p>
 * The file never keeps a password for long: an administrator writes it as plain text, and the server replaces it with a
 * salted hash, <code>name = hashed:...</code>, when it next reads the file. It reads the file for each login, so that
 * edits count at once.
 *
 * @author wesendonk
 */
public class SimplePropertyFileUserVerifier extends UserVerifier {

	private static final String HASHED = "hashed:"; //$NON-NLS-1$

	private final File file;
	private boolean warnedUnwritable;

	/**
	 * Default constructor.
	 *
	 * @param orgUnitProvider
	 *            provides access to users and groups
	 * @param propertyFilePath
	 *            path to the properties file
	 */
	public SimplePropertyFileUserVerifier(ESOrgUnitProvider orgUnitProvider, String propertyFilePath) {
		super(orgUnitProvider);
		file = new File(propertyFilePath);
		readPasswords();
	}

	private synchronized Properties readPasswords() {
		// a new object each time, or a user removed from the file could still log in
		final Properties passwords = new Properties();
		if (!file.exists()) {
			ModelUtil.logInfo(Messages.SimplePropertyFileVerifier_CouldNotLoadPasswordFile + file);
			return passwords;
		}
		try (FileInputStream in = new FileInputStream(file)) {
			passwords.load(in);
		} catch (final IOException ex) {
			ModelUtil.logWarning(Messages.SimplePropertyFileVerifier_CouldNotLoadPasswordFile + file, ex);
			return new Properties();
		} catch (final IllegalArgumentException ex) {
			// a malformed escape
			ModelUtil.logWarning(Messages.SimplePropertyFileVerifier_CouldNotLoadPasswordFile + file, ex);
			return new Properties();
		}
		final Map<String, String> hashed = new LinkedHashMap<String, String>();
		for (final String name : passwords.stringPropertyNames()) {
			final String value = passwords.getProperty(name);
			if (!value.startsWith(HASHED) && !value.isEmpty()) {
				hashed.put(name, hash(value));
			}
		}
		if (store(hashed)) {
			passwords.putAll(hashed);
		}
		return passwords;
	}

	/**
	 * Returns the passwords as the server's data stores them.
	 *
	 * @return for each user in the file the hash, separator and salt
	 */
	public Map<String, String> getHashes() {
		final Properties passwords = readPasswords();
		final Map<String, String> result = new LinkedHashMap<String, String>();
		for (final String name : passwords.stringPropertyNames()) {
			final String value = passwords.getProperty(name);
			if (!value.isEmpty()) {
				// plain if the server can't write the file
				result.put(name, (value.startsWith(HASHED) ? value : hash(value)).substring(HASHED.length()));
			}
		}
		return result;
	}

	private static String hash(String password) {
		final ESHashAndSalt hashAndSalt = AccessControl.getESPasswordHashGenerator().hashPassword(password);
		return HASHED + hashAndSalt.getHash() + ESHashAndSalt.SEPARATOR + hashAndSalt.getSalt();
	}

	private boolean store(Map<String, String> hashed) {
		if (hashed.isEmpty()) {
			return true;
		}
		try {
			PropertiesFile.update(file, hashed);
			ModelUtil.logInfo("Replaced " + hashed.size() + " plain text passwords with hashes in " + file); //$NON-NLS-1$ //$NON-NLS-2$
			return true;
		} catch (final IOException ex) {
			if (!warnedUnwritable) {
				ModelUtil.logWarning("Passwords stay in plain text, because the server cannot write " + file, ex); //$NON-NLS-1$
				warnedUnwritable = true;
			}
			return false;
		}
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	protected boolean verifyPassword(String username, String password)
		throws AccessControlException {
		final String expected = readPasswords().getProperty(username);
		if (expected == null || expected.isEmpty()) {
			return false;
		}
		if (!expected.startsWith(HASHED)) {
			return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
				password.getBytes(StandardCharsets.UTF_8));
		}
		final String hashAndSalt = expected.substring(HASHED.length());
		final int separator = hashAndSalt.indexOf(ESHashAndSalt.SEPARATOR);
		if (separator < 0) {
			return false;
		}
		final String hash = hashAndSalt.substring(0, separator);
		final ESPasswordHashGenerator generator = AccessControl.getESPasswordHashGenerator();
		if (!generator.verifyPassword(password, hash, hashAndSalt.substring(separator + 1))) {
			return false;
		}
		if (generator.needsRehash(hash)) {
			synchronized (this) {
				store(Collections.singletonMap(username, hash(password)));
			}
		}
		return true;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.server.accesscontrol.authentication.UserVerifier#init(org.eclipse.emf.emfstore.server.auth.ESOrgUnitProvider)
	 */
	public void init(ESOrgUnitProvider orgUnitProvider) {
		// nothing to do, because orgUnitProvider is already passed via constructor
	}
}
