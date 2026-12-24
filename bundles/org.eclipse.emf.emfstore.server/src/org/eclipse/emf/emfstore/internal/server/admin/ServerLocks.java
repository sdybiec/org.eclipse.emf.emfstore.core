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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.Callable;

import org.eclipse.emf.emfstore.internal.server.AdminEmfStore;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;

/**
 * The order in which code takes several of the server's monitors: logins, file transfers, EPackage registration, shared
 * properties and last the main monitor.
 */
public final class ServerLocks {

	private static final String[] MONITORS = { "authentication", "filetransfer", "EPackage_Registration", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		"EmfStorePropertiesMonitor" }; //$NON-NLS-1$

	private ServerLocks() {
	}

	/**
	 * Runs work while nothing else writes the server's files.
	 *
	 * @param work the work
	 * @param <T> the type of the result
	 * @return the result
	 * @throws Exception if the work fails
	 */
	// BEGIN SUPRESS CATCH EXCEPTION
	public static <T> T runAlone(Callable<T> work) throws Exception {
		return run(0, work);
	}

	private static <T> T run(int next, Callable<T> work) throws Exception {
		if (next == MONITORS.length) {
			synchronized (MonitorProvider.getInstance().getMonitor()) {
				return work.call();
			}
		}
		synchronized (MonitorProvider.getInstance().getMonitor(MONITORS[next])) {
			return run(next + 1, work);
		}
	}
	// END SUPRESS CATCH EXCEPTION

	/**
	 * Lets one call at a time through, and none during a commit: both change and save the list of users and projects.
	 * Ending a session needs the monitor of the logins, which is therefore taken first.
	 *
	 * @param target the implementation
	 * @return the guarded implementation
	 */
	public static AdminEmfStore guard(final AdminEmfStore target) {
		return (AdminEmfStore) Proxy.newProxyInstance(ServerLocks.class.getClassLoader(),
			new Class<?>[] { AdminEmfStore.class }, (proxy, method, arguments) -> {
				synchronized (MonitorProvider.getInstance().getMonitor(MONITORS[0])) {
					synchronized (MonitorProvider.getInstance().getMonitor()) {
						try {
							return method.invoke(target, arguments);
						} catch (final InvocationTargetException ex) {
							throw ex.getCause();
						}
					}
				}
			});
	}
}
