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
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.AccessControl;
import org.eclipse.emf.emfstore.internal.server.connection.http.HttpAdminConnectionHandler;
import org.eclipse.emf.emfstore.internal.server.connection.http.HttpEndpoint;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.core.helper.ACHelper;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLeaseManager;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnit;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.server.exceptions.ESServerMaintenanceException;

import com.google.common.base.Optional;

/**
 * What every call of a client passes through. It refuses changes during maintenance, counts calls, and records
 * administrative ones in the audit log.
 */
public final class ServerCalls {

	private static final ServerCalls INSTANCE = new ServerCalls();

	/** Calls that change nothing, by how their names start. A new call counts as a change until it is listed. */
	private static final String[] READING = { "get", "resolve", "download", "export", "logIn", "logout", "renew", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
		"release" }; //$NON-NLS-1$
	private static final String OK = "ok"; //$NON-NLS-1$
	private static final String LOGIN = "logIn"; //$NON-NLS-1$
	private static final Set<String> AUDITED = new HashSet<String>(Arrays.asList(LOGIN, "createProject", //$NON-NLS-1$
		"createEmptyProject", "deleteProject", "importProjectHistoryToServer", "exportProjectHistoryFromServer", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		"registerEPackage")); //$NON-NLS-1$
	/** Calls whose first text is a name. Other texts can be passwords. */
	private static final Set<String> NAMING = new HashSet<String>(Arrays.asList("createProject", //$NON-NLS-1$
		"createEmptyProject", "createUser", "createGroup", "changeUser", "changeOrgUnit", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
		"setUserRole", "removeUserRole")); //$NON-NLS-1$ //$NON-NLS-2$

	/** Calls after which a client has another version of a project. */
	private static final Set<String> POSITIONS = new HashSet<String>(Arrays.asList("createProject", //$NON-NLS-1$
		"createEmptyProject", "getProject", "getChanges", "createVersion", "createVersionWithLease")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

	private static final String DISK_FULL = "The server has almost no free disk space and accepts no changes. " //$NON-NLS-1$
		+ "Your changes are kept. Tell its administrator, and try again later."; //$NON-NLS-1$

	private AccessControl accessControl;
	private Path home;
	private ServerSpace serverSpace;
	private ProjectLeaseManager leases;
	private AuditLog audit;
	private ClientPositions positions;
	private String maintenance;
	private int changing;
	private final Map<String, long[]> counters = new TreeMap<String, long[]>();

	private ServerCalls() {
	}

	/**
	 * Returns the only instance.
	 *
	 * @return the instance
	 */
	public static ServerCalls getInstance() {
		return INSTANCE;
	}

	/**
	 * Starts with a new server.
	 *
	 * @param newAccessControl the server's access control
	 * @param newServerSpace the server's data
	 * @param newLeases the leases of the projects
	 * @param newAudit where to record administrative calls
	 */
	public synchronized void reset(AccessControl newAccessControl, ServerSpace newServerSpace,
		ProjectLeaseManager newLeases, AuditLog newAudit) {
		accessControl = newAccessControl;
		serverSpace = newServerSpace;
		leases = newLeases;
		audit = newAudit;
		home = Path.of(ServerConfiguration.getServerHome());
		positions = new ClientPositions(home, newServerSpace);
		maintenance = null;
		counters.clear();
	}

	/**
	 * Passes a client's call on.
	 *
	 * @param endpoint the interface
	 * @param method the name of the method
	 * @param sessionId the session, or <code>null</code>
	 * @param arguments the arguments
	 * @return the result
	 * @throws InvocationTargetException if the method fails, or the server is in maintenance
	 */
	public Object invoke(HttpEndpoint endpoint, String method, SessionId sessionId, List<Object> arguments)
		throws InvocationTargetException {
		final boolean changes = isChange(method);
		final boolean audited = audit != null && (AUDITED.contains(method)
			|| changes && HttpAdminConnectionHandler.NAME_IN_PATH.equals(endpoint.getName()));
		// now, because the call may delete them
		final String user = audited ? getUser(method, sessionId, arguments) : null;
		final String target = audited ? describe(method, arguments) : null;
		final long start = System.nanoTime();
		String result = "failed"; //$NON-NLS-1$
		boolean entered = false;
		try {
			if (changes) {
				enter(method, sessionId, arguments);
				entered = true;
			}
			final Object answer = endpoint.invoke(method, sessionId, arguments);
			result = OK;
			if (positions != null && sessionId != null && POSITIONS.contains(method)) {
				positions.record(accessControl.getLoginService().getUserName(sessionId.getId()), method, arguments,
					answer);
			}
			return answer;
		} catch (final InvocationTargetException ex) {
			result = String.valueOf(ex.getCause().getMessage());
			throw ex;
		} catch (final ESServerMaintenanceException ex) {
			result = ex.getMessage();
			throw new InvocationTargetException(ex);
		} finally {
			finish(endpoint.getName() + '.' + method, entered, !OK.equals(result), System.nanoTime() - start);
			if (audited) {
				audit.record(user, method, target, result);
			}
		}
	}

	private static boolean isChange(String method) {
		for (final String prefix : READING) {
			if (method.startsWith(prefix)) {
				return false;
			}
		}
		return true;
	}

	private synchronized void enter(String method, SessionId sessionId, List<Object> arguments)
		throws ESServerMaintenanceException {
		// a client in the middle of a sync may finish it
		if (!holdsLease(sessionId, arguments)) {
			if (maintenance != null) {
				throw new ESServerMaintenanceException(maintenance);
			}
			// deleting something is how to get space
			if (!method.startsWith("delete") && isDiskFull()) { //$NON-NLS-1$
				throw new ESServerMaintenanceException(DISK_FULL);
			}
		}
		changing++;
	}

	private boolean holdsLease(SessionId sessionId, List<Object> arguments) {
		return sessionId != null && !arguments.isEmpty() && arguments.get(0) instanceof ProjectId
			&& leases.holds(((ProjectId) arguments.get(0)).getId(), sessionId.getId());
	}

	private synchronized void finish(String name, boolean entered, boolean failed, long nanos) {
		if (entered) {
			changing--;
			notifyAll();
		}
		final long[] counter = counters.computeIfAbsent(name, key -> new long[3]);
		counter[0]++;
		counter[1] += failed ? 1 : 0;
		counter[2] += nanos;
	}

	/**
	 * Starts or ends maintenance.
	 *
	 * @param message what refused clients are told, or <code>null</code> to accept changes again
	 */
	public synchronized void setMaintenance(String message) {
		maintenance = message;
	}

	/**
	 * Returns what refused clients are told.
	 *
	 * @return the message, or <code>null</code> if the server accepts changes
	 */
	public synchronized String getMaintenance() {
		return maintenance;
	}

	/**
	 * Returns whether the server refuses changes because its disk is almost full.
	 *
	 * @return true if it does
	 */
	public boolean isDiskFull() {
		return DiskSpace.isLow(home);
	}

	/**
	 * Waits until no change is running and no client is in the middle of a sync. Only useful during maintenance.
	 *
	 * @param maxWaitMs how long to wait at most
	 * @return whether the server is quiet
	 * @throws InterruptedException if the thread is interrupted
	 */
	public boolean awaitQuiet(long maxWaitMs) throws InterruptedException {
		final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWaitMs);
		while (true) {
			synchronized (this) {
				if (changing == 0 && (leases == null || leases.getActive().isEmpty())) {
					return true;
				}
				final long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
				if (left <= 0) {
					return false;
				}
				// a lease can end without a notification
				wait(Math.min(left, 100));
			}
		}
	}

	/**
	 * Returns how many calls that change something are running.
	 *
	 * @return the number
	 */
	public synchronized int getChanging() {
		return changing;
	}

	/**
	 * Returns the calls so far.
	 *
	 * @return for each call its number, how many failed, and their duration in nanoseconds
	 */
	public synchronized Map<String, long[]> getCounters() {
		final Map<String, long[]> result = new TreeMap<String, long[]>();
		for (final Map.Entry<String, long[]> entry : counters.entrySet()) {
			result.put(entry.getKey(), entry.getValue().clone());
		}
		return result;
	}

	// ---- what the audit log says

	private String getUser(String method, SessionId sessionId, List<Object> arguments) {
		if (LOGIN.equals(method)) {
			return arguments.isEmpty() ? null : String.valueOf(arguments.get(0));
		}
		return sessionId == null ? null : accessControl.getLoginService().getUserName(sessionId.getId());
	}

	private String describe(String method, List<Object> arguments) {
		final StringBuilder result = new StringBuilder();
		boolean named = !NAMING.contains(method);
		for (final Object argument : arguments) {
			String text = null;
			if (argument instanceof ProjectId) {
				text = describe((ProjectId) argument);
			} else if (argument instanceof ACOrgUnitId) {
				text = describe((ACOrgUnitId) argument);
			} else if (argument instanceof EClass) {
				text = ((EClass) argument).getName();
			} else if (argument instanceof String && !named) {
				text = (String) argument;
				named = true;
			}
			if (text != null) {
				result.append(result.length() == 0 ? "" : ", ").append(text); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return result.length() == 0 ? null : result.toString();
	}

	private String describe(ACOrgUnitId id) {
		final Optional<ACOrgUnit<?>> unit = ACHelper.getOrgUnit(accessControl.getOrgUnitProviderService(), id.toAPI());
		return unit.isPresent() ? unit.get().getName() : id.getId();
	}

	private String describe(ProjectId id) {
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			for (final ProjectHistory project : serverSpace.getProjects()) {
				if (project.getProjectId().equals(id)) {
					return project.getProjectName() + " (" + id.getId() + ')'; //$NON-NLS-1$
				}
			}
		}
		return id.getId();
	}
}
