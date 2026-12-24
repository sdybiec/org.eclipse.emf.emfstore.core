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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads and writes JSON with the classes of the JDK, so that the command line needs no libraries. Objects are maps,
 * arrays are lists, and numbers are {@link Long} or {@link Double}.
 */
public final class Json {

	private static final int MAX_DEPTH = 64;
	private static final int UNICODE_DIGITS = 4;
	private static final int HEX = 16;

	private final String text;
	private int position;

	private Json(String text) {
		this.text = text;
	}

	/**
	 * Creates an object.
	 *
	 * @param namesAndValues the names, each followed by its value
	 * @return the object
	 */
	public static Map<String, Object> object(Object... namesAndValues) {
		final Map<String, Object> result = new LinkedHashMap<String, Object>();
		for (int i = 0; i < namesAndValues.length; i += 2) {
			result.put((String) namesAndValues[i], namesAndValues[i + 1]);
		}
		return result;
	}

	/**
	 * Writes a value.
	 *
	 * @param value the value
	 * @return the text, on one line
	 */
	public static String write(Object value) {
		final StringBuilder out = new StringBuilder();
		write(out, value);
		return out.toString();
	}

	private static void write(StringBuilder out, Object value) {
		if (value instanceof Map) {
			out.append('{');
			String separator = ""; //$NON-NLS-1$
			for (final Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
				out.append(separator);
				writeString(out, String.valueOf(entry.getKey()));
				out.append(':');
				write(out, entry.getValue());
				separator = ","; //$NON-NLS-1$
			}
			out.append('}');
		} else if (value instanceof Collection) {
			out.append('[');
			String separator = ""; //$NON-NLS-1$
			for (final Object item : (Collection<?>) value) {
				out.append(separator);
				write(out, item);
				separator = ","; //$NON-NLS-1$
			}
			out.append(']');
		} else if (value == null || value instanceof Number || value instanceof Boolean) {
			out.append(value);
		} else {
			writeString(out, value.toString());
		}
	}

	private static void writeString(StringBuilder out, String value) {
		out.append('"');
		for (final char c : value.toCharArray()) {
			if (c == '"' || c == '\\') {
				out.append('\\').append(c);
			} else if (c < ' ' || c >= 0x7f && c < 0xa0 || c == '\u2028' || c == '\u2029') {
				out.append(String.format("\\u%04x", (int) c)); //$NON-NLS-1$
			} else {
				out.append(c);
			}
		}
		out.append('"');
	}

	/**
	 * Reads a value.
	 *
	 * @param text the text
	 * @return the value
	 * @throws IllegalArgumentException if the text is not JSON
	 */
	public static Object parse(String text) {
		final Json json = new Json(text);
		final Object result = json.readValue(0);
		json.skipSpace();
		if (json.position != text.length()) {
			throw json.error();
		}
		return result;
	}

	/**
	 * Reads an object.
	 *
	 * @param text the text
	 * @return the object
	 * @throws IllegalArgumentException if the text is not a JSON object
	 */
	@SuppressWarnings("unchecked")
	public static Map<String, Object> parseObject(String text) {
		final Object value = parse(text);
		if (!(value instanceof Map)) {
			throw new IllegalArgumentException("Expected a JSON object"); //$NON-NLS-1$
		}
		return (Map<String, Object>) value;
	}

	private IllegalArgumentException error() {
		return new IllegalArgumentException("Invalid JSON at character " + position); //$NON-NLS-1$
	}

	private void skipSpace() {
		while (position < text.length() && " \t\r\n".indexOf(text.charAt(position)) >= 0) { //$NON-NLS-1$
			position++;
		}
	}

	private char next() {
		if (position >= text.length()) {
			throw error();
		}
		return text.charAt(position++);
	}

	private boolean accept(char expected) {
		skipSpace();
		if (position < text.length() && text.charAt(position) == expected) {
			position++;
			return true;
		}
		return false;
	}

	private void expect(char expected) {
		if (!accept(expected)) {
			throw error();
		}
	}

	private Object readValue(int depth) {
		if (depth > MAX_DEPTH) {
			throw error();
		}
		if (accept('{')) {
			return readObject(depth);
		} else if (accept('[')) {
			return readArray(depth);
		} else if (accept('"')) {
			return readString();
		}
		final int start = position;
		while (position < text.length() && ",]} \t\r\n".indexOf(text.charAt(position)) < 0) { //$NON-NLS-1$
			position++;
		}
		final String word = text.substring(start, position);
		switch (word) {
		case "null": //$NON-NLS-1$
			return null;
		case "true": //$NON-NLS-1$
			return Boolean.TRUE;
		case "false": //$NON-NLS-1$
			return Boolean.FALSE;
		default:
			return readNumber(word);
		}
	}

	private Object readNumber(String word) {
		if (!word.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")) { //$NON-NLS-1$
			throw error();
		}
		try {
			return Long.valueOf(word);
		} catch (final NumberFormatException ex) {
			return Double.valueOf(word);
		}
	}

	private Map<String, Object> readObject(int depth) {
		final Map<String, Object> result = new LinkedHashMap<String, Object>();
		if (accept('}')) {
			return result;
		}
		do {
			expect('"');
			final String name = readString();
			expect(':');
			result.put(name, readValue(depth + 1));
		} while (accept(','));
		expect('}');
		return result;
	}

	private List<Object> readArray(int depth) {
		final List<Object> result = new ArrayList<Object>();
		if (accept(']')) {
			return result;
		}
		do {
			result.add(readValue(depth + 1));
		} while (accept(','));
		expect(']');
		return result;
	}

	private String readString() {
		final StringBuilder result = new StringBuilder();
		while (true) {
			final char c = next();
			if (c == '"') {
				return result.toString();
			} else if (c < ' ') {
				throw error();
			}
			result.append(c == '\\' ? readEscape() : c);
		}
	}

	private char readEscape() {
		final char c = next();
		switch (c) {
		case '"':
		case '\\':
		case '/':
			return c;
		case 'b':
			return '\b';
		case 'f':
			return '\f';
		case 'n':
			return '\n';
		case 'r':
			return '\r';
		case 't':
			return '\t';
		case 'u':
			if (position + UNICODE_DIGITS > text.length()) {
				throw error();
			}
			final String digits = text.substring(position, position + UNICODE_DIGITS);
			if (!digits.matches("[0-9a-fA-F]+")) { //$NON-NLS-1$
				throw error();
			}
			position += UNICODE_DIGITS;
			return (char) Integer.parseInt(digits, HEX);
		default:
			throw error();
		}
	}
}
