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

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.eclipse.emf.emfstore.internal.common.model.util.FileUtil;

/**
 * Changes single entries of a properties file that people also edit by hand: comments, order and all other lines stay
 * as they are, which {@link Properties#store(java.io.Writer, String)} doesn't do.
 */
public final class PropertiesFile {

	private PropertiesFile() {
	}

	/**
	 * Sets or removes entries. The file holds secrets, so afterwards only its owner can read it, where the file system
	 * supports that. It is replaced at once: a crash leaves the old or the new content.
	 *
	 * @param file
	 *            the file, created if it does not exist
	 * @param changes
	 *            the new values; <code>null</code> removes an entry
	 * @throws IOException if the file could not be read or written
	 */
	public static void update(File file, Map<String, String> changes) throws IOException {
		final List<String> lines = file.exists()
			? Files.readAllLines(file.toPath(), StandardCharsets.ISO_8859_1)
			: new ArrayList<String>();
		final Map<String, String> open = new LinkedHashMap<String, String>(changes);
		final List<String> result = new ArrayList<String>();
		int next = 0;
		while (next < lines.size()) {
			// an entry can continue on the following lines
			final int first = next;
			final StringBuilder entry = new StringBuilder(lines.get(next++));
			while (!isCommentOrBlank(lines.get(first)) && isContinued(lines.get(next - 1)) && next < lines.size()) {
				entry.append('\n').append(lines.get(next++));
			}
			final String key = getKey(entry.toString());
			if (key == null || !changes.containsKey(key)) {
				result.addAll(lines.subList(first, next));
			} else if (open.containsKey(key)) {
				addEntry(result, key, open.remove(key));
			}
			// else a second entry for the key, which would win over the new value
		}
		for (final Map.Entry<String, String> entry : open.entrySet()) {
			addEntry(result, entry.getKey(), entry.getValue());
		}
		write(file, result);
	}

	private static boolean isCommentOrBlank(String line) {
		final String text = line.trim();
		return text.isEmpty() || text.charAt(0) == '#' || text.charAt(0) == '!';
	}

	private static boolean isContinued(String line) {
		int backslashes = 0;
		while (backslashes < line.length() && line.charAt(line.length() - 1 - backslashes) == '\\') {
			backslashes++;
		}
		return backslashes % 2 == 1;
	}

	private static String getKey(String entry) throws IOException {
		final Properties properties = new Properties();
		properties.load(new StringReader(entry));
		return properties.isEmpty() ? null : (String) properties.keySet().iterator().next();
	}

	private static void addEntry(List<String> lines, String key, String value) throws IOException {
		if (value == null) {
			return;
		}
		// let the JDK escape the key and the value
		final Properties properties = new Properties();
		properties.setProperty(key, value);
		final StringWriter text = new StringWriter();
		properties.store(text, null);
		for (final String line : text.toString().split("\\R")) { //$NON-NLS-1$
			if (!line.startsWith("#")) { //$NON-NLS-1$
				lines.add(line);
			}
		}
	}

	private static void write(File file, List<String> lines) throws IOException {
		final Path target = file.toPath().toAbsolutePath();
		Files.createDirectories(target.getParent());
		final Path temporary = Files.createTempFile(target.getParent(), file.getName(), ".tmp"); //$NON-NLS-1$
		try {
			FileUtil.restrictToOwner(temporary.toFile());
			// Writer.store leaves characters outside ISO-8859-1 as they are; Properties reads their escapes
			final List<String> escaped = new ArrayList<String>();
			for (final String line : lines) {
				escaped.add(escape(line));
			}
			Files.write(temporary, escaped, StandardCharsets.ISO_8859_1);
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
			} catch (final AtomicMoveNotSupportedException ex) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	private static String escape(String line) {
		final StringBuilder result = new StringBuilder(line.length());
		for (final char c : line.toCharArray()) {
			if (c > 0xff) {
				result.append(String.format("\\u%04X", (int) c)); //$NON-NLS-1$
			} else {
				result.append(c);
			}
		}
		return result.toString();
	}
}
