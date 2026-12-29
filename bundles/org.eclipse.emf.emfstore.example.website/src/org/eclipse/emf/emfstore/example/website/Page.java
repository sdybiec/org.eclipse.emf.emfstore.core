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
package org.eclipse.emf.emfstore.example.website;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * A finished page. Several readers get the same one.
 *
 * @param body the HTML document
 * @param tag changes whenever the document does, so that a browser needn't load the same one twice
 */
public record Page(byte[] body, String tag) {

	private static final int TAG_LENGTH = 20;

	/**
	 * @param html an HTML document
	 * @return the page
	 */
	static Page of(String html) {
		final byte[] body = html.getBytes(StandardCharsets.UTF_8);
		try {
			final String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)); //$NON-NLS-1$
			return new Page(body, '"' + hash.substring(0, TAG_LENGTH) + '"');
		} catch (final NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	// the views compare their results in tests, see ESReplicaViewCache.setCheckResults
	@Override
	public boolean equals(Object other) {
		return other instanceof final Page page && page.tag.equals(tag);
	}

	@Override
	public int hashCode() {
		return tag.hashCode();
	}
}
