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
package org.eclipse.emf.emfstore.internal.server;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;

/**
 * Settings from environment variables, which containers use. They win over <code>es.properties</code> and aren't written
 * into it. The variable for <code>emfstore.admin.backup.folder</code> is <code>EMFSTORE_ADMIN_BACKUP_FOLDER</code>. With
 * <code>_FILE</code> at the end it names a file with the value, which is how platforms hand out secrets.
 */
public final class EnvironmentSettings {

	private static final String PREFIX = "EMFSTORE_"; //$NON-NLS-1$
	private static final String FILE = "_FILE"; //$NON-NLS-1$
	/* for the command line */
	private static final Set<String> OTHER = Set.of("EMFSTORE_SERVER_HOME", "EMFSTORE_ADMIN_PASSWORD", //$NON-NLS-1$ //$NON-NLS-2$
		"EMFSTORE_NEW_PASSWORD"); //$NON-NLS-1$
	/* the server changes these itself, which would be lost with the next start */
	private static final Set<String> MANAGED = Set.of(ServerConfiguration.KEYSTORE_ALIAS,
		ServerConfiguration.KEYSTORE_NEXT_ALIAS, ServerConfiguration.KEYSTORE_PASSWORD,
		ServerConfiguration.SUPER_USER_PASSWORD_HASH, ServerConfiguration.SUPER_USER_PASSWORD_SALT);
	/* Kubernetes and Docker set these for a service with the name emfstore */
	private static final Pattern PLATFORM = Pattern
		.compile("EMFSTORE(_.*)?_(SERVICE_(HOST|PORT.*)|PORT(_\\d+_(TCP|UDP).*)?|NAME)"); //$NON-NLS-1$
	private static final Pattern LDAP = Pattern.compile(
		"EMFSTORE_ACCESSCONTROL_AUTHENTICATION_LDAP_([A-Z0-9]+)_(URL|BASE|SEARCHDN|AUTHUSER|AUTHPASS)"); //$NON-NLS-1$

	private static Map<String, String> applied = Collections.emptyMap();

	private EnvironmentSettings() {
	}

	/**
	 * Returns the variable that sets something.
	 *
	 * @param setting the name of a setting
	 * @return the name of the variable, or <code>null</code> if the setting doesn't come from the environment
	 */
	public static String getVariable(String setting) {
		return applied.get(setting);
	}

	/**
	 * Replaces settings with those from the environment.
	 *
	 * @param environment the environment variables
	 * @param properties the settings from the file
	 * @throws IOException if the file that a variable names can't be read
	 */
	public static void apply(Map<String, String> environment, Properties properties) throws IOException {
		final Map<String, String> settings = getSettings(properties);
		final Map<String, String> variables = new TreeMap<String, String>();
		for (final Map.Entry<String, String> entry : new TreeMap<String, String>(environment).entrySet()) {
			final String variable = entry.getKey();
			if (!variable.startsWith(PREFIX) || OTHER.contains(variable) || entry.getValue().isBlank()) {
				continue;
			}
			String setting = getSetting(settings, variable);
			final boolean file = setting == null && variable.endsWith(FILE);
			if (file) {
				setting = getSetting(settings, variable.substring(0, variable.length() - FILE.length()));
			}
			if (setting == null) {
				if (!PLATFORM.matcher(variable).matches()) {
					ModelUtil.logWarning("Ignoring the environment variable " + variable + ": there is no such setting."); //$NON-NLS-1$ //$NON-NLS-2$
				}
			} else if (MANAGED.contains(setting)) {
				ModelUtil.logWarning("Ignoring the environment variable " + variable + ": the server changes " + setting //$NON-NLS-1$ //$NON-NLS-2$
					+ " itself, so it has to be in its configuration file."); //$NON-NLS-1$
			} else {
				if (variables.containsKey(setting)) {
					throw new IOException("Set only one of the environment variables " + variables.get(setting) + " and " //$NON-NLS-1$ //$NON-NLS-2$
						+ variable + '.');
				}
				properties.setProperty(setting, file ? read(variable, entry.getValue()) : entry.getValue());
				variables.put(setting, variable);
			}
		}
		applied = variables;
		if (!variables.isEmpty()) {
			ModelUtil.logInfo("Settings from environment variables: " + String.join(", ", variables.keySet())); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	private static String read(String variable, String file) throws IOException {
		try {
			// editors and echo end the line
			return Files.readString(Path.of(file)).stripTrailing();
		} catch (final IOException ex) {
			throw new IOException("Can't read the file " + file + ", which the environment variable " + variable + " names.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				ex);
		}
	}

	private static String getSetting(Map<String, String> settings, String variable) {
		final String setting = settings.get(variable);
		if (setting != null) {
			return setting;
		}
		final Matcher matcher = LDAP.matcher(variable);
		return matcher.matches() ? ServerConfiguration.AUTHENTICATION_LDAP_PREFIX + '.'
			+ matcher.group(1).toLowerCase(Locale.ROOT) + '.' + matcher.group(2).toLowerCase(Locale.ROOT) : null;
	}

	/* all that the server knows, and what an application added to the file */
	private static Map<String, String> getSettings(Properties properties) {
		final Map<String, String> result = new HashMap<String, String>();
		for (final String setting : properties.stringPropertyNames()) {
			add(result, setting);
		}
		for (final Field field : ServerConfiguration.class.getFields()) {
			if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
				try {
					add(result, (String) field.get(null));
				} catch (final IllegalAccessException ex) {
					throw new IllegalStateException(ex);
				}
			}
		}
		return result;
	}

	private static void add(Map<String, String> settings, String setting) {
		if (setting != null && setting.startsWith("emfstore.")) { //$NON-NLS-1$
			settings.put(setting.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(Locale.ROOT), setting); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}
}
