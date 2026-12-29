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
package org.eclipse.emf.emfstore.example.website;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;

/**
 * Tells all open pages about the state of the replica. An open page costs a connection, but no thread.
 */
@SuppressWarnings("nls")
final class Events {

	private final List<Stream> streams = new CopyOnWriteArrayList<Stream>();
	private final Supplier<String> state;

	/**
	 * @param state returns the current state as JSON
	 */
	Events(Supplier<String> state) {
		this.state = state;
	}

	/** Sends the current state to all pages. This also shows them, and the proxies in between, that the server lives. */
	void announce() {
		final ByteBuffer event = event();
		for (final Stream stream : streams) {
			stream.offer(event);
		}
	}

	int getCount() {
		return streams.size();
	}

	void open(Request request, Response response, Callback callback) {
		response.getHeaders().put(HttpHeader.CONTENT_TYPE, "text/event-stream; charset=utf-8");
		response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
		// nginx collects answers otherwise
		response.getHeaders().put("X-Accel-Buffering", "no");
		final Stream stream = new Stream(response, callback);
		// first, so that no version is missed in between
		streams.add(stream);
		stream.offer(event());
	}

	void end() {
		for (final Stream stream : streams) {
			stream.end();
		}
	}

	private ByteBuffer event() {
		return ByteBuffer.wrap(("event: state\ndata: " + state.get() + "\n\n").getBytes(StandardCharsets.UTF_8))
			.asReadOnlyBuffer();
	}

	/** One open page. It gets the newest state only: a slow reader skips those in between. */
	private final class Stream implements Callback {

		private final Response response;
		private final Callback callback;
		private ByteBuffer waiting;
		private boolean writing;
		private boolean ended;

		Stream(Response response, Callback callback) {
			this.response = response;
			this.callback = callback;
		}

		void offer(ByteBuffer event) {
			synchronized (this) {
				if (ended) {
					return;
				}
				if (writing) {
					waiting = event;
					return;
				}
				writing = true;
			}
			response.write(false, event.slice(), this);
		}

		@Override
		public void succeeded() {
			final ByteBuffer next;
			final boolean last;
			synchronized (this) {
				next = waiting;
				waiting = null;
				writing = next != null && !ended;
				last = ended;
			}
			if (last) {
				callback.succeeded();
			} else if (next != null) {
				response.write(false, next.slice(), this);
			}
		}

		@Override
		public void failed(Throwable failure) {
			// the reader has closed the page
			synchronized (this) {
				ended = true;
			}
			streams.remove(this);
			callback.failed(failure);
		}

		void end() {
			streams.remove(this);
			synchronized (this) {
				if (ended) {
					return;
				}
				ended = true;
				if (writing) {
					return;
				}
			}
			callback.succeeded();
		}
	}
}
