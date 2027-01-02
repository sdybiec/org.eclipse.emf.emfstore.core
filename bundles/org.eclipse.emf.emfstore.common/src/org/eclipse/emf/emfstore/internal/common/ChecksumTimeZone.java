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
package org.eclipse.emf.emfstore.internal.common;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.TimeZone;

import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * The time zone in which dates are written while a checksum is computed.
 * <p>
 * A checksum is that of a project's text, and EMF writes a date in the time zone of the computer: the same project has
 * another checksum in Paris than in New York. So a server tells its clients the time zone of its checksums, and a local
 * copy keeps it in a file, for an upgrade without a connection. Everything else that is written keeps EMF's form, which
 * names its offset from UTC and is read the same everywhere.
 */
public final class ChecksumTimeZone {

	/** The file in the folder of a local copy or a replica. */
	public static final String FILE = "checksum-timezone.txt"; //$NON-NLS-1$

	private static final String DATE_PATTERN = "yyyy-MM-dd'T'HH:mm:ss'.'SSSZ"; //$NON-NLS-1$

	private static final ThreadLocal<SimpleDateFormat> CURRENT = new ThreadLocal<SimpleDateFormat>();

	/** Ends the use of a time zone. */
	public interface Scope extends AutoCloseable {
		@Override
		void close();
	}

	private ChecksumTimeZone() {
	}

	/**
	 * Lets this thread write dates in a time zone.
	 *
	 * @param zone the time zone, or {@code null} for that of the computer
	 * @return to close when the checksum is computed
	 */
	public static Scope use(TimeZone zone) {
		final SimpleDateFormat before = CURRENT.get();
		if (zone == null) {
			CURRENT.remove();
		} else {
			final SimpleDateFormat format = new SimpleDateFormat(DATE_PATTERN);
			format.setTimeZone(zone);
			CURRENT.set(format);
		}
		return () -> {
			if (before == null) {
				CURRENT.remove();
			} else {
				CURRENT.set(before);
			}
		};
	}

	/**
	 * Changes a date's text to the time zone in use.
	 *
	 * @param value a value of any type
	 * @param text the text that EMF writes for it
	 * @return the text, changed if the value is a date in EMF's own form and a time zone is in use
	 */
	static String convert(Object value, String text) {
		final SimpleDateFormat format = CURRENT.get();
		// a data type can have a form of its own for dates, which is left alone
		if (format == null || !(value instanceof Date)
			|| !EcoreUtil.convertToString(EcorePackage.Literals.EDATE, value).equals(text)) {
			return text;
		}
		return format.format((Date) value);
	}

	/**
	 * Finds a time zone.
	 *
	 * @param id its id, such as {@code America/New_York}
	 * @return the time zone, or {@code null} if this Java doesn't know it
	 */
	public static TimeZone find(String id) {
		if (id == null) {
			return null;
		}
		final TimeZone zone = TimeZone.getTimeZone(id);
		// Java gives GMT for anything it doesn't know
		return zone.getID().equals(id) ? zone : null;
	}

	/**
	 * Reads the time zone that a local copy keeps.
	 *
	 * @param folder the folder of the copy
	 * @return the time zone, or {@code null} if it isn't known, which means that of the computer
	 */
	public static TimeZone read(Path folder) {
		try {
			return find(Files.readString(folder.resolve(FILE)).trim());
		} catch (final NoSuchFileException ex) {
			return null;
		} catch (final IOException ex) {
			throw new IllegalStateException("The time zone of the checksums in " + folder + " can't be read", ex); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/**
	 * Keeps the time zone with a local copy.
	 *
	 * @param folder the folder of the copy
	 * @param zone the time zone
	 * @throws IOException if that fails
	 */
	public static void write(Path folder, TimeZone zone) throws IOException {
		if (Files.exists(folder.resolve(FILE)) && zone.equals(read(folder))) {
			return;
		}
		final Path written = folder.resolve(FILE + ".new"); //$NON-NLS-1$
		Files.write(written, zone.getID().getBytes(StandardCharsets.UTF_8));
		Files.move(written, folder.resolve(FILE), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}
}
