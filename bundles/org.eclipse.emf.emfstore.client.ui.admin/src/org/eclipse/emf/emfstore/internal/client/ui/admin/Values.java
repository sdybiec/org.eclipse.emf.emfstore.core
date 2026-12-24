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
package org.eclipse.emf.emfstore.internal.client.ui.admin;

import java.text.MessageFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.FormatStyle;
import java.util.Collection;
import java.util.Locale;
import java.util.stream.Collectors;

/** Writes the values of the administration interface for people. */
public final class Values {

	private static final long KIBI = 1024;
	private static final int TENTHS = 10;

	private Values() {
	}

	/**
	 * Writes a value.
	 *
	 * @param name the name of the value in the interface
	 * @param value the value
	 * @return the text
	 */
	public static String format(String name, Object value) {
		if (value == null) {
			return ""; //$NON-NLS-1$
		} else if (value instanceof Collection) {
			return ((Collection<?>) value).stream().map(String::valueOf).collect(Collectors.joining(", ")); //$NON-NLS-1$
		} else if (value instanceof Boolean) {
			return (Boolean) value ? Messages.Values_Yes : Messages.Values_No;
		} else if (value instanceof Long && name.toLowerCase(Locale.ROOT).endsWith("bytes")) { //$NON-NLS-1$
			return formatBytes((Long) value);
		} else if (value instanceof Long && name.endsWith("Seconds")) { //$NON-NLS-1$
			return formatDuration(Duration.ofSeconds((Long) value));
		} else if (value instanceof Long && name.endsWith("Ms")) { //$NON-NLS-1$
			return formatDuration(Duration.ofMillis((Long) value));
		}
		return formatTime(value.toString());
	}

	private static String formatBytes(long bytes) {
		final String[] units = { "B", "KB", "MB", "GB", "TB" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
		double amount = bytes;
		int unit = 0;
		while (amount >= KIBI && unit < units.length - 1) {
			amount /= KIBI;
			unit++;
		}
		return (unit == 0 || amount >= TENTHS ? MessageFormat.format("{0,number,0}", amount) //$NON-NLS-1$
			: MessageFormat.format("{0,number,0.0}", amount)) + ' ' + units[unit]; //$NON-NLS-1$
	}

	private static String formatDuration(Duration duration) {
		if (duration.toDays() > 0) {
			return MessageFormat.format(Messages.Values_Days, duration.toDays(), duration.toHoursPart());
		} else if (duration.toHours() > 0) {
			return MessageFormat.format(Messages.Values_Hours, duration.toHours(), duration.toMinutesPart());
		} else if (duration.toMinutes() > 0) {
			return MessageFormat.format(Messages.Values_Minutes, duration.toMinutes(), duration.toSecondsPart());
		}
		return MessageFormat.format(Messages.Values_Seconds, duration.toSeconds());
	}

	/* times arrive in UTC and are shown in the time zone of the reader */
	private static String formatTime(String text) {
		if (!text.matches("\\d{4}-\\d\\d-\\d\\dT[\\d:.]+Z")) { //$NON-NLS-1$
			return text;
		}
		try {
			return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())
				.format(Instant.parse(text));
		} catch (final DateTimeParseException ex) {
			return text;
		}
	}
}
