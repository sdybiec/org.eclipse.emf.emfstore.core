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
package org.eclipse.emf.emfstore.internal.server.connection.http;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Fails when more than a given number of bytes are read.
 */
final class LimitedInputStream extends FilterInputStream {

	private final long limit;
	private long remaining;

	/**
	 * Constructor.
	 *
	 * @param in
	 *            the stream to read
	 * @param limit
	 *            the number of bytes that may be read; 0 for no limit
	 */
	LimitedInputStream(InputStream in, long limit) {
		super(in);
		this.limit = limit;
		remaining = limit > 0 ? limit : Long.MAX_VALUE;
	}

	private void count(long read) throws IOException {
		if (read > 0) {
			remaining -= read;
			if (remaining < 0) {
				throw new IOException("The request is larger than the " + limit + " bytes allowed"); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
	}

	@Override
	public int read() throws IOException {
		final int value = super.read();
		count(value < 0 ? 0 : 1);
		return value;
	}

	@Override
	public int read(byte[] bytes, int offset, int length) throws IOException {
		final int read = super.read(bytes, offset, length);
		count(read);
		return read;
	}

	@Override
	public long skip(long number) throws IOException {
		final long skipped = super.skip(number);
		count(skipped);
		return skipped;
	}

	@Override
	public boolean markSupported() {
		return false;
	}
}
