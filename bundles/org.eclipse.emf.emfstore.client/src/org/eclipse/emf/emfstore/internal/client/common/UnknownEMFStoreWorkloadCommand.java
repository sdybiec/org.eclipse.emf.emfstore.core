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

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * This class provides a way to indicate the progress of a command without knowing
 * the actual workload, i.e. the {@link IProgressMonitor} instance that is passed
 * to the run method is incremented every
 *
 * @author emueller
 *
 * @param <T> the return type of the command's run method
 */
public abstract class UnknownEMFStoreWorkloadCommand<T> {

	private static final int DEFAULT_POLLING_INTERVAL = 200;
	private final IProgressMonitor monitor;
	private int worked;
	private double pollingInterval;

	/**
	 * Singleton.
	 */
	private static class SingletonHolder {
		private static ScopedWorkspaceThreadPoolExecutor executor = new ScopedWorkspaceThreadPoolExecutor();
	}

	/**
	 * Constructor.
	 *
	 * @param monitor
	 *            the monitor that will be used to indicate that the command is in progress
	 */
	public UnknownEMFStoreWorkloadCommand(IProgressMonitor monitor) {
		this.monitor = monitor;
		this.pollingInterval = DEFAULT_POLLING_INTERVAL;
		worked = 0;
	}

	/**
	 * Executes the command.
	 *
	 * @return the return value as determined by the run method
	 * @throws ESException
	 *             in case the command throws an exception
	 */
	public T execute() throws ESException {

		T result;

		if (Configuration.getClientBehavior().isSupportMultipleWorkspaces()) {
			// Deadlock occurs when this runs in separate thread
			result = run(monitor);
		} else {
			double factor = 1.05;
			final Future<T> future = SingletonHolder.executor.submit(new Callable<T>() {
				public T call() throws Exception {
					return run(monitor);
				}
			});

			result = null;
			boolean resultReceived = false;

			while (!resultReceived) {

				try {
					result = future.get(new Double(pollingInterval).intValue(), TimeUnit.MILLISECONDS);
					resultReceived = true;
				} catch (final InterruptedException e) {
					WorkspaceUtil.logException(e.getMessage(), e);
					throw new ESException(Messages.UnknownEMFStoreWorkloadCommand_CommandInterrupted, e);
				} catch (final ExecutionException e) {
					if (AccessControlException.class.isInstance(e.getCause())) {
						WorkspaceUtil.log(e.getCause().getMessage(), IStatus.WARNING);
					} else {
						WorkspaceUtil.logException(e.getMessage(), e);
					}
					if (e.getCause() instanceof ESException) {
						throw (ESException) e.getCause();
					}
					throw new ESException(e.getCause().getMessage());
				} catch (final TimeoutException e) {
					// do nothing
				}
				pollingInterval = pollingInterval * factor;
				factor += 0.002;
				monitor.worked(1);
				worked++;
			}
		}

		return result;
	}

	/**
	 * Returns how many ticks the command has incremented the monitor.
	 *
	 * @return amount of ticks that were incremented
	 */
	public int getWorked() {
		return worked;
	}

	/**
	 * The actual behavior of the command that is meant to be implemented by clients.
	 *
	 * @param monitor
	 *            a progress monitor that is used to indicate
	 * @return an optional value of type <code>T</code>
	 * @throws ESException
	 *             in case the command throws an exception
	 */
	public abstract T run(IProgressMonitor monitor) throws ESException;
}
