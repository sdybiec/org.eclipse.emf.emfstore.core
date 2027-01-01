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
package org.eclipse.emf.emfstore.internal.server.core.subinterfaces;

import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.LoginService.LogoutListener;
import org.eclipse.emf.emfstore.internal.server.core.AbstractEmfstoreInterface;
import org.eclipse.emf.emfstore.internal.server.core.AbstractSubEmfstoreInterface;
import org.eclipse.emf.emfstore.internal.server.exceptions.FatalESException;
import org.eclipse.emf.emfstore.internal.server.model.impl.api.ESSessionIdImpl;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.server.auth.ESMethod;
import org.eclipse.emf.emfstore.server.auth.ESMethod.MethodId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESLockTimeoutException;
import org.eclipse.emf.emfstore.server.model.ESSessionId;

/**
 * Serves the project leases that let a client update and then commit without another client committing
 * in between.
 */
public class LeaseSubInterfaceImpl extends AbstractSubEmfstoreInterface {

	private ProjectLeaseManager leases;

	/**
	 * @param parentInterface the parent interface
	 * @throws FatalESException in case of failure
	 */
	public LeaseSubInterfaceImpl(AbstractEmfstoreInterface parentInterface) throws FatalESException {
		super(parentInterface);
	}

	@Override
	protected void initSubInterface() throws FatalESException {
		super.initSubInterface();
		leases = new ProjectLeaseManager(configuredMs(ServerConfiguration.LEASE_DURATION,
			ServerConfiguration.LEASE_DURATION_DEFAULT));
		getAccessControl().getLoginService().addLogoutListener(new LogoutListener() {
			public void loggedOut(ESSessionId sessionId) {
				leases.releaseAll(ESSessionIdImpl.class.cast(sessionId).toInternalAPI().getId());
			}
		});
	}

	/**
	 * @return the leases
	 */
	public ProjectLeaseManager getLeases() {
		return leases;
	}

	/**
	 * @return how long a commit made without a lease waits in line for the project
	 */
	public static long getCommitWaitMs() {
		return configuredMs(ServerConfiguration.LEASE_COMMIT_WAIT, ServerConfiguration.LEASE_COMMIT_WAIT_DEFAULT);
	}

	private static long configuredMs(String property, String defaultValue) {
		return Long.parseLong(ServerConfiguration.getProperties().getProperty(property, defaultValue).trim());
	}

	/**
	 * Waits in line for the project's lease.
	 *
	 * @param sessionId the session
	 * @param projectId the project
	 * @param maxWaitMs how long to wait at most
	 * @return the lease, written for the wire
	 * @throws ESException if the lease is not granted in time
	 */
	@ESMethod(MethodId.ACQUIREPROJECTLEASE)
	public String acquireProjectLease(SessionId sessionId, ProjectId projectId, Long maxWaitMs)
		throws ESException {
		sanityCheckObjects(sessionId, projectId, maxWaitMs);
		getSubInterface(ProjectSubInterfaceImpl.class).getProject(projectId);
		try {
			return leases.acquire(projectId.getId(), sessionId.getId(), maxWaitMs).toWire();
		} catch (final InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ESLockTimeoutException("Interrupted while waiting for the project's lease."); //$NON-NLS-1$
		}
	}

	/**
	 * Extends the project's lease.
	 *
	 * @param sessionId the session
	 * @param projectId the project
	 * @param token the lease's token
	 * @return the lease's duration
	 * @throws ESException if the lease has ended or belongs to another session
	 */
	@ESMethod(MethodId.RENEWPROJECTLEASE)
	public Long renewProjectLease(SessionId sessionId, ProjectId projectId, String token) throws ESException {
		sanityCheckObjects(sessionId, projectId, token);
		return leases.renew(projectId.getId(), sessionId.getId(), token);
	}

	/**
	 * Ends the project's lease.
	 *
	 * @param sessionId the session
	 * @param projectId the project
	 * @param token the lease's token
	 * @throws ESException if the lease belongs to another session
	 */
	@ESMethod(MethodId.RELEASEPROJECTLEASE)
	public void releaseProjectLease(SessionId sessionId, ProjectId projectId, String token) throws ESException {
		sanityCheckObjects(sessionId, projectId, token);
		leases.release(projectId.getId(), sessionId.getId(), token);
	}
}
