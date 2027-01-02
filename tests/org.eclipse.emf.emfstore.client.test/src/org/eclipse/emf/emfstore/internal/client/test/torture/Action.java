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
package org.eclipse.emf.emfstore.internal.client.test.torture;

import java.util.Locale;

/**
 * One step of a torture run. Elements are named by a name given at creation that never changes, so that a recorded
 * run can be replayed, and shortened, against fresh clients whose elements have other ids.
 */
final class Action {

	/** What the step does. */
	enum Kind {
		CREATE, DELETE, REMOVE_FROM_CONTAINER, SET_DESCRIPTION, ADD_STRING, REMOVE_STRING, SET_REFERENCE,
		ADD_REFERENCE, REMOVE_REFERENCE, SET_N_TO_1, ADD_N_TO_M,
		/** Creates an element with a feature map, and steps on that map: see {@link MixedModel}. */
		CREATE_MIXED, MAP_ADD_TEXT, MAP_ADD_EMPHASIS, MAP_ADD_LINK, MAP_PUT, MAP_MOVE, MAP_REMOVE, MAP_SET_TEXT,
		MAP_CLEAR_LINKS,
		MOVE, UNDO, REDO, COMMIT, UPDATE, SYNC, REVERT,
		/** The client process stops without saving and starts again from its files. */
		RESTART,
		/** All clients sync and are compared. */
		CONVERGE
	}

	final int client;
	final Kind kind;
	final String element;
	final String other;
	final String value;
	/**
	 * Whether an edit runs as an undoable EMF.Edit {@code ChangeCommand} on the command stack, as an
	 * editor would, rather than as an EMFStore command, which is not undoable without TED.
	 */
	final boolean undoable;
	/**
	 * The client process stops during this step, after this many of the step's file writes (taken modulo the
	 * number of writes), and starts again from its files; {@code -1} for no crash.
	 */
	final int crash;

	Action(int client, Kind kind, String element, String other, String value) {
		this(client, kind, element, other, value, false);
	}

	Action(int client, Kind kind, String element, String other, String value, boolean undoable) {
		this(client, kind, element, other, value, undoable, -1);
	}

	Action(int client, Kind kind, String element, String other, String value, boolean undoable, int crash) {
		this.crash = crash;
		this.undoable = undoable;
		this.client = client;
		this.kind = kind;
		this.element = element;
		this.other = other;
		this.value = value;
	}

	/**
	 * @param at the crash point, or {@code -1}
	 * @return this step, crashing at the given point
	 */
	Action withCrash(int at) {
		return new Action(client, kind, element, other, value, undoable, at);
	}

	@Override
	public String toString() {
		final StringBuilder text = new StringBuilder();
		text.append("client ").append(client).append(' ').append(kind.name().toLowerCase(Locale.ROOT)); //$NON-NLS-1$
		if (element != null) {
			text.append(' ').append(element);
		}
		if (other != null) {
			text.append(" -> ").append(other); //$NON-NLS-1$
		}
		if (value != null) {
			text.append(" [").append(value).append(']'); //$NON-NLS-1$
		}
		if (undoable) {
			text.append(" (undoable)"); //$NON-NLS-1$
		}
		if (crash >= 0) {
			text.append(" {crash after write ").append(crash).append('}'); //$NON-NLS-1$
		}
		return text.toString();
	}
}
