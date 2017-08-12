/*******************************************************************************
 * Copyright (c) 2011-2016 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Owner - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.common;

import org.eclipse.core.runtime.Platform;

public class ClientStandaloneSupport {

	private static String VERSION_ID = "1.9.0"; //$NON-NLS-1$
	private static Boolean isRunningInOSGI;

	public static boolean isRunningInOSGI() {
		if (isRunningInOSGI == null) {
			boolean result = false;
			try {
				result = Platform.isRunning();
			} catch (final Throwable exception) {
				// Assume that we aren't running.
			}
			isRunningInOSGI = result;
		}
		return isRunningInOSGI;
	}

	public static String getClientVersion() {
		return VERSION_ID;
	}

	public static void log(String message, Throwable exception, int statusInt) {

	}

	public static void log(String message) {

	}
}
