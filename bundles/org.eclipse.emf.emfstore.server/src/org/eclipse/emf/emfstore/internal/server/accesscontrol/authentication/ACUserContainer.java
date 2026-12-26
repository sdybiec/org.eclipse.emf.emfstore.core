/*******************************************************************************
 * Copyright (c) 2011-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk - initial API and implementation
 * Edgar Mueller - extracted into own class
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server.accesscontrol.authentication;

import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SessionTimedOutException;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;

/**
 * User container that additionally is capable of performing an activity check
 * of the user being hold.
 *
 * @author wesendonk
 */
public class ACUserContainer {

	private final ACUser acUser;
	// private long firstActive;
	private volatile long lastActive;
	private static final ThreadLocal<Boolean> CHECKING = new ThreadLocal<Boolean>();

	/**
	 * Constructor.
	 *
	 * @param acUser
	 *            an user instance
	 */
	public ACUserContainer(ACUser acUser) {
		this.acUser = acUser;
		// firstActive = System.currentTimeMillis();
		active();
	}

	/**
	 * Returns the user and additionally performs a activity check of the user.
	 *
	 * @return the user
	 * @throws AccessControlException
	 *             in case the user hasn't been active
	 */
	public ACUser getUser() throws AccessControlException {
		// OW: timeout behavior does not work as expected
		checkLastActive();
		active();
		return getRawUser();
	}

	/**
	 * Returns the user instance that this container holds.
	 *
	 * @return the user instance
	 */
	public ACUser getRawUser() {
		return acUser;
	}

	private void checkLastActive() throws AccessControlException {
		// OW finish implementing this method
		final String property = ServerConfiguration.getProperties().getProperty(
			ServerConfiguration.SESSION_TIMEOUT,
			ServerConfiguration.SESSION_TIMEOUT_DEFAULT);
		if (System.currentTimeMillis() - lastActive > Integer.parseInt(property)
		/*
		 * || System.currentTimeMillis() - firstActive >
		 * Integer.parseInt(property)
		 */) {
			// OW: delete from map
			throw new SessionTimedOutException(Messages.ACUserContainer_Session_Timed_Out);
		}
	}

	/**
	 * Update timestamp when user was last active.
	 */
	public void active() {
		if (CHECKING.get() == null) {
			lastActive = System.currentTimeMillis();
		}
	}

	/**
	 * Determines whether what the current thread does with a session counts as activity of its user.
	 *
	 * @param counts <code>false</code> if the server only checks the session
	 */
	public static void setCountsAsActivity(boolean counts) {
		if (counts) {
			CHECKING.remove();
		} else {
			CHECKING.set(Boolean.TRUE);
		}
	}

	/**
	 * Returns when the user was last active.
	 *
	 * @return the time in milliseconds
	 */
	public long getLastActive() {
		return lastActive;
	}
}
