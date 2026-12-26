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
package org.eclipse.emf.emfstore.internal.client.model.connectionmanager;

import java.io.Closeable;
import java.io.IOException;

/**
 * The events of one project that the server sends while the stream is open.
 */
public interface ProjectEventStream extends Closeable {

	/**
	 * Something the server sent.
	 *
	 * @param kind what it means
	 * @param branch the branch of a new version
	 * @param version the number of a new version
	 * @param author the user who made a new version, may be <code>null</code>
	 */
	record Event(Kind kind, String branch, int version, String author) {
	}

	/** The meaning of an event. */
	enum Kind {
		/** The connection works, and nothing happened. */
		HEARTBEAT,
		/** The project has a new version. */
		VERSION,
		/** The project was deleted. */
		DELETED
	}

	/** The server does not offer events, for example because it is older. */
	final class NotOfferedException extends IOException {
		private static final long serialVersionUID = 1L;

		/**
		 * @param message what the server answered
		 */
		public NotOfferedException(String message) {
			super(message);
		}
	}

	/**
	 * Waits for the next event.
	 *
	 * @return the event, or <code>null</code> if the server ended the stream
	 * @throws IOException if the connection was lost or the stream was closed
	 */
	Event next() throws IOException;

	/**
	 * Ends the stream, also while another thread waits for an event.
	 */
	void close();
}
