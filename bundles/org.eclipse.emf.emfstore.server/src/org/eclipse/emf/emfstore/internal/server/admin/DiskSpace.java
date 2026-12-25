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
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;

/**
 * Knows when the disk is too full to accept changes. A disk that fills up in the middle of a commit does no harm to the
 * stored data, but other programs and the log need space, too.
 */
final class DiskSpace {

	private static final long MEGABYTE = 1024 * 1024;

	private DiskSpace() {
	}

	/* how much has to stay free; 0 if it doesn't matter */
	static long getMinimum() {
		final String value = ServerConfiguration.getAdminSetting(ServerConfiguration.DISK_MIN_FREE,
			ServerConfiguration.DISK_MIN_FREE_DEFAULT);
		try {
			final long megabytes = Long.parseLong(value);
			if (megabytes >= 0) {
				return Math.multiplyExact(megabytes, MEGABYTE);
			}
		} catch (final NumberFormatException | ArithmeticException ex) {
			// reported below
		}
		ModelUtil.logWarning(ServerConfiguration.DISK_MIN_FREE + " has to be a number of megabytes, not " + value); //$NON-NLS-1$
		return Long.parseLong(ServerConfiguration.DISK_MIN_FREE_DEFAULT) * MEGABYTE;
	}

	static long getFree(Path folder) throws IOException {
		return Files.getFileStore(folder).getUsableSpace();
	}

	static boolean isLow(Path folder) {
		final long minimum = getMinimum();
		try {
			return minimum > 0 && getFree(folder) < minimum;
		} catch (final IOException ex) {
			// then the change itself will fail, if there is a reason
			ModelUtil.logException("Could not find out how much space is free", ex); //$NON-NLS-1$
			return false;
		}
	}
}
