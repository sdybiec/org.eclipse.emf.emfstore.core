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
package org.eclipse.emf.emfstore.internal.server.admin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import org.eclipse.emf.emfstore.internal.admin.BackupArchive;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;

/**
 * Records who administrated the server, one JSON object per line. A full file gets a new name; the latest
 * 20 of them are kept, because anybody who can reach the server can add lines by trying to log in.
 */
public final class AuditLog {

	private static final String FOLDER = "audit"; //$NON-NLS-1$
	private static final String FILE = "audit.log"; //$NON-NLS-1$
	private static final long MAX_SIZE = 10 * 1024 * 1024;
	private static final int KEPT_FILES = 20;
	private static final int MAX_LENGTH = 200;

	private final Path folder;

	/**
	 * Creates a log.
	 *
	 * @param home the server's folder
	 */
	public AuditLog(Path home) {
		folder = home.resolve(FOLDER);
	}

	/**
	 * Records an action. A failure to do so goes to the server's log and doesn't fail the action.
	 *
	 * @param user who did it
	 * @param action what was done
	 * @param target to what
	 * @param result how it went
	 */
	public synchronized void record(String user, String action, String target, String result) {
		try {
			final Path file = folder.resolve(FILE);
			if (!Files.exists(file)) {
				Files.createDirectories(folder);
				Files.createFile(file);
				BackupArchive.restrict(file, false);
			} else if (Files.size(file) > MAX_SIZE) {
				Files.move(file, folder.resolve("audit-" //$NON-NLS-1$
					+ DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC).format(Instant.now()) //$NON-NLS-1$
					+ ".log")); //$NON-NLS-1$
				final List<Path> files = files();
				for (final Path old : files.subList(Math.min(KEPT_FILES, files.size()), files.size())) {
					Files.delete(old);
				}
				Files.createFile(file);
				BackupArchive.restrict(file, false);
			}
			final String line = Json.write(Json.object(
				"time", Instant.now().truncatedTo(ChronoUnit.MILLIS), //$NON-NLS-1$
				"user", shorten(user), "action", action, "target", shorten(target), "result", shorten(result))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			Files.write(file, (line + '\n').getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
		} catch (final IOException ex) {
			ModelUtil.logException("Could not record " + action + " in the audit log", ex); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	private static String shorten(String text) {
		return text == null || text.length() <= MAX_LENGTH ? text : text.substring(0, MAX_LENGTH) + '\u2026';
	}

	/**
	 * Returns the latest entries.
	 *
	 * @param limit how many
	 * @return the entries, the latest first
	 * @throws IOException if reading fails
	 */
	public synchronized List<Object> latest(int limit) throws IOException {
		if (!Files.isDirectory(folder)) {
			return Collections.emptyList();
		}
		final List<Object> result = new ArrayList<Object>();
		for (final Path file : files()) {
			final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
			for (int i = lines.size() - 1; i >= 0 && result.size() < limit; i--) {
				try {
					result.add(Json.parse(lines.get(i)));
				} catch (final IllegalArgumentException ex) {
					// a crash cut this line off
					continue;
				}
			}
			if (result.size() >= limit) {
				break;
			}
		}
		return result;
	}

	/* the latest first: audit-<time>.log sorts before audit.log */
	private List<Path> files() throws IOException {
		try (Stream<Path> stream = Files.list(folder)) {
			return stream.filter(file -> file.toString().endsWith(".log")) //$NON-NLS-1$
				.sorted(Collections.reverseOrder()).toList();
		}
	}
}
