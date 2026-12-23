/*******************************************************************************
 * Copyright (c) 2012-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * emueller
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.common;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * Runs work whose size is unknown, such as a call to the server, and reports it to a progress monitor.
 * <p>
 * The work runs on the calling thread. It used to run on a thread pool so that the monitor could be advanced while
 * the call blocked; that lent the caller's editing domain transaction to a pool thread, which left transactions
 * active under the wrong owner and deadlocked the transactional editing domain. The monitor now reports the work
 * as one unit when it is done.
 *
 * @author emueller
 *
 * @param <T> the return type of the command's run method
 */
public abstract class UnknownEMFStoreWorkloadCommand<T> {

	private final IProgressMonitor monitor;
	private int worked;

	/**
	 * Constructor.
	 *
	 * @param monitor
	 *            the monitor that will be used to indicate that the command is in progress
	 */
	public UnknownEMFStoreWorkloadCommand(IProgressMonitor monitor) {
		this.monitor = monitor;
		worked = 0;
	}

	/**
	 * Executes the command on the calling thread.
	 *
	 * @return the result of the command
	 * @throws ESException in case the execution of the command fails
	 */
	public T execute() throws ESException {
		try {
			return run(monitor);
		} catch (final ESException e) {
			log(e);
			throw e;
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			log(e);
			throw new ESException(e.getMessage(), e);
		} finally {
			monitor.worked(1);
			worked++;
		}
	}

	private static void log(Exception e) {
		if (e instanceof AccessControlException) {
			WorkspaceUtil.log(e.getMessage(), IStatus.WARNING);
		} else {
			WorkspaceUtil.logException(e.getMessage(), e);
		}
	}

	/**
	 * Returns how many units of work were reported to the progress monitor.
	 *
	 * @return the amount of work done
	 */
	public int getWorked() {
		return worked;
	}

	/**
	 * The actual behavior of the command.
	 *
	 * @param monitor
	 *            the monitor that was passed to the command
	 * @return the result of the command
	 * @throws ESException in case the command fails
	 */
	public abstract T run(IProgressMonitor monitor) throws ESException;
}
