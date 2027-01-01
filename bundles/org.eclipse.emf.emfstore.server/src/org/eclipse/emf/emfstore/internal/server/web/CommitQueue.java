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
package org.eclipse.emf.emfstore.internal.server.web;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Lets web clients commit to a project one after the other, in the order in which they ask.
 * <p>
 * A commit merges the client's edits with the whole project. If another one is stored meanwhile, all of that is done again. Without
 * a queue, a few clients that commit often would mostly redo work, and the slowest would hardly ever get through.
 */
public final class CommitQueue {

	private final int maxWaiting;
	private final long patienceMs;
	private final Map<String, Line> lines = new HashMap<String, Line>();
	private int waiting;

	/** Those who commit to one project, and those who wait for it. */
	private static final class Line {
		private final Semaphore turn = new Semaphore(1, true);
		private int members;
	}

	/** Has to be closed after the commit. */
	public interface Turn extends AutoCloseable {
		@Override
		void close();
	}

	/**
	 * @param maxWaiting how many may wait at the same time, for all projects together, because each of them needs a thread
	 * @param patienceMs how long each of them waits at most
	 */
	public CommitQueue(int maxWaiting, long patienceMs) {
		this.maxWaiting = maxWaiting;
		this.patienceMs = patienceMs;
	}

	/**
	 * Waits until nobody else commits to the project.
	 *
	 * @param projectId the project's id
	 * @return the turn, or <code>null</code> if too many wait already or the turn doesn't come in time
	 * @throws InterruptedException if the server stops
	 */
	public Turn enter(String projectId) throws InterruptedException {
		final Line line;
		final boolean waits;
		synchronized (this) {
			final Line existing = lines.get(projectId);
			waits = existing != null;
			if (waits && waiting >= maxWaiting) {
				return null;
			}
			line = waits ? existing : new Line();
			lines.put(projectId, line);
			line.members++;
			waiting += waits ? 1 : 0;
		}
		boolean isOn = false;
		try {
			isOn = line.turn.tryAcquire(patienceMs, TimeUnit.MILLISECONDS);
		} finally {
			synchronized (this) {
				waiting -= waits ? 1 : 0;
				if (!isOn) {
					leave(projectId, line);
				}
			}
		}
		return isOn ? () -> {
			synchronized (this) {
				line.turn.release();
				leave(projectId, line);
			}
		} : null;
	}

	/* keeps nothing of a project that nobody commits to */
	private void leave(String projectId, Line line) {
		line.members--;
		if (line.members == 0) {
			lines.remove(projectId);
		}
	}

	/**
	 * @return the number of projects that somebody commits to
	 */
	public synchronized int size() {
		return lines.size();
	}

	/**
	 * @return how many wait for their turn
	 */
	public synchronized int getWaiting() {
		return waiting;
	}
}
