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
package org.eclipse.emf.emfstore.internal.admin;

import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Keeps secrets out of a diagnosis. */
public final class Secrets {

	private static final Pattern SECRET = Pattern.compile("(?i).*(pass|secret|token|credential|salt|hash).*"); //$NON-NLS-1$
	private static final Pattern CREDENTIALS_IN_URL = Pattern.compile("//[^/@\\s]*@"); //$NON-NLS-1$

	private Secrets() {
	}

	/**
	 * Lists settings without the values that nobody else may see. Settings that EMFStore doesn't know are treated like
	 * secrets, because an application may have added them.
	 *
	 * @param settings the settings
	 * @return a line for each setting
	 */
	public static String describe(Properties settings) {
		final Map<String, String> sorted = new TreeMap<String, String>();
		for (final String name : settings.stringPropertyNames()) {
			sorted.put(name, settings.getProperty(name));
		}
		final StringBuilder result = new StringBuilder();
		for (final Map.Entry<String, String> entry : sorted.entrySet()) {
			final String name = entry.getKey();
			final String value;
			if (entry.getValue().isBlank()) {
				value = ""; //$NON-NLS-1$
			} else if (SECRET.matcher(name).matches() || !name.startsWith("emfstore.")) { //$NON-NLS-1$
				value = "(not shown)"; //$NON-NLS-1$
			} else {
				value = CREDENTIALS_IN_URL.matcher(entry.getValue()).replaceAll("//(not shown)@"); //$NON-NLS-1$
			}
			result.append(name).append(" = ").append(value).append('\n'); //$NON-NLS-1$
		}
		return result.toString();
	}
}
