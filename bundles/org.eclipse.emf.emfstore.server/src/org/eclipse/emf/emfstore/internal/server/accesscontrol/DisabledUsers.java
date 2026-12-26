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
package org.eclipse.emf.emfstore.internal.server.accesscontrol;

import java.util.Iterator;

import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.AccesscontrolFactory;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.OrgUnitProperty;

/**
 * Accounts that exist, but can't be used to log in. The mark is a property of the user, so stored models stay the same.
 */
public final class DisabledUsers {

	private static final String RESERVED = "org.eclipse.emf.emfstore.server."; //$NON-NLS-1$
	private static final String DISABLED = RESERVED + "disabled"; //$NON-NLS-1$

	private DisabledUsers() {
	}

	/**
	 * Whether clients must not set a property, because the server decides by it.
	 *
	 * @param property the name of the property
	 * @return <code>true</code> if only the server may set it
	 */
	public static boolean isReserved(String property) {
		return property != null && property.startsWith(RESERVED);
	}

	/**
	 * Whether a user can't log in.
	 *
	 * @param user the user
	 * @return <code>true</code> if the account is disabled
	 */
	public static boolean isDisabled(ACUser user) {
		for (final OrgUnitProperty property : user.getProperties()) {
			if (DISABLED.equals(property.getName())) {
				return Boolean.parseBoolean(property.getValue());
			}
		}
		return false;
	}

	/**
	 * Disables or enables an account. The caller saves the change and ends the user's sessions.
	 *
	 * @param user the user
	 * @param disabled whether the user can't log in
	 */
	public static void setDisabled(ACUser user, boolean disabled) {
		for (final Iterator<OrgUnitProperty> properties = user.getProperties().iterator(); properties.hasNext();) {
			if (DISABLED.equals(properties.next().getName())) {
				properties.remove();
			}
		}
		if (disabled) {
			final OrgUnitProperty property = AccesscontrolFactory.eINSTANCE.createOrgUnitProperty();
			property.setName(DISABLED);
			property.setValue(Boolean.TRUE.toString());
			user.getProperties().add(property);
		}
	}
}
