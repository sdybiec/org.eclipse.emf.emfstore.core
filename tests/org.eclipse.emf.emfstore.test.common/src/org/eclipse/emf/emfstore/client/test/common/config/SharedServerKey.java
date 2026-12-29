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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.cert.Certificate;

import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager.KeyCreator;

/**
 * Gives all new servers of a test run the same key, because creating one takes about a second. Each server still has a
 * key store and a password of its own.
 */
public final class SharedServerKey implements KeyCreator {

	private static final String TYPE = "PKCS12"; //$NON-NLS-1$
	private static KeyCreator original;

	private Key key;
	private Certificate[] certificates;

	private SharedServerKey() {
	}

	/** Shares a key from now on. */
	public static synchronized void install() {
		if (original == null) {
			original = ServerKeyStoreManager.getInstance().setKeyCreator(new SharedServerKey());
		}
	}

	/** Lets each new server create its own key again, until the next {@link #install()}. */
	public static synchronized void uninstall() {
		if (original != null) {
			ServerKeyStoreManager.getInstance().setKeyCreator(original);
			original = null;
		}
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	public void create(File file, String password, String alias) throws IOException {
		try {
			final KeyStore store = KeyStore.getInstance(TYPE);
			if (key == null) {
				original.create(file, password, alias);
				try (InputStream in = new FileInputStream(file)) {
					store.load(in, password.toCharArray());
				}
				certificates = store.getCertificateChain(alias);
				key = store.getKey(alias, password.toCharArray());
				return;
			}
			store.load(null, null);
			store.setKeyEntry(alias, key, password.toCharArray(), certificates);
			try (OutputStream out = new FileOutputStream(file)) {
				store.store(out, password.toCharArray());
			}
		} catch (final GeneralSecurityException ex) {
			throw new IOException(ex);
		}
	}
}
