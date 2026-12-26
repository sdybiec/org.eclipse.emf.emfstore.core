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
package org.eclipse.emf.emfstore.internal.client.model.controller;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.emfstore.client.ESDuplicateKey;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESSyncOptions;
import org.eclipse.emf.emfstore.client.ESSyncResult;
import org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.observer.ESSyncObserver;
import org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceBinding;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ServerCall;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.keys.KeyCheck;
import org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.server.lease.ProjectLease;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESLockExpiredException;
import org.eclipse.emf.emfstore.server.exceptions.ESLockTimeoutException;
import org.eclipse.emf.emfstore.server.exceptions.ESNotLockOwnerException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;

/**
 * Two-way sync under a project lease: take the lease, update to head, commit the local changes, and
 * release the lease. While the lease is held no other client can commit, so the commit cannot be
 * overtaken by another client's. A heartbeat renews the lease until the sync ends.
 * <p>
 * An attempt that could not take the lease in time, or lost it, starts again from taking the lease,
 * up to {@link ESSyncOptions#getMaxAttempts()} attempts. If the server still finds the base out of
 * date, the update and commit are repeated within the same lease. Any other failure ends the sync;
 * the update and the commit each roll back their own local work on failure.
 * </p>
 * <p>
 * Canceling the monitor ends the wait for the lease.
 * </p>
 */
public class SyncController {

	private static final int MAX_UPDATES_PER_LEASE = 3;
	private static final long MIN_HEARTBEAT_MS = 50L;
	private static final long CANCEL_CHECK_MS = 100L;

	private final ProjectSpaceBase projectSpace;
	private final ESSyncOptions options;
	private final IProgressMonitor monitor;

	private int incomingOperations;
	private final KeyCheck keyCheck;
	private List<ESDuplicateKey> duplicateKeys = Collections.emptyList();

	/**
	 * @param projectSpace the project to sync
	 * @param options the options; {@code null} for the defaults
	 * @param monitor the progress monitor; may be {@code null}
	 */
	public SyncController(ProjectSpaceBase projectSpace, ESSyncOptions options, IProgressMonitor monitor) {
		this.projectSpace = projectSpace;
		this.options = options == null ? new ESSyncOptions() : options;
		this.monitor = monitor == null ? new NullProgressMonitor() : monitor;
		keyCheck = new KeyCheck(projectSpace);
	}

	/**
	 * Runs the sync.
	 *
	 * @return what the sync did
	 * @throws ESException if the sync failed; local changes that were not committed stay local
	 */
	public ESSyncResult execute() throws ESException {
		if (!projectSpace.isShared()) {
			throw new ESProjectNotSharedException();
		}
		projectSpace.checkNoUnrecordedChanges();
		// a sync runs for the project's own workspace, whichever thread calls it
		final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(projectSpace.getWorkspaceProvider());
		try {
			return syncOneAtATime();
		} finally {
			binding.close();
		}
	}

	/**
	 * Lets one sync of this project space run at a time, for example when two browser sessions of the same user
	 * share a workspace. A second sync waits, at most as long as it would wait for the server's lease.
	 */
	private ESSyncResult syncOneAtATime() throws ESException {
		final ReentrantLock lock = projectSpace.getSyncLock();
		try {
			final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(options.getMaxLeaseWaitMs());
			while (!lock.tryLock(CANCEL_CHECK_MS, TimeUnit.MILLISECONDS)) {
				checkCanceled();
				if (System.nanoTime() >= deadline) {
					throw new ESLockTimeoutException(
						"Another sync of this project is still running in this workspace."); //$NON-NLS-1$
				}
			}
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new ESLockTimeoutException("Interrupted while waiting for another sync of this project."); //$NON-NLS-1$
		}
		try {
			return syncWithRetries();
		} finally {
			lock.unlock();
		}
	}

	private ESSyncResult syncWithRetries() throws ESException {
		ESException lastFailure = null;
		for (int attempt = 1; attempt <= options.getMaxAttempts(); attempt++) {
			if (attempt > 1) {
				pause(options.getRetryBackoffMs() << (attempt - 2));
			}
			try {
				final int outgoing = attemptUnderLease();
				return new ESSyncResult(projectSpace.getBaseVersion().toAPI(), incomingOperations, outgoing, attempt,
					duplicateKeys);
			} catch (final ESLockTimeoutException e) {
				lastFailure = e;
			} catch (final ESLockExpiredException e) {
				lastFailure = e;
			} catch (final ESNotLockOwnerException e) {
				lastFailure = e;
			}
			WorkspaceUtil.logWarning("Sync attempt " + attempt + " failed: " + lastFailure.getMessage(), null); //$NON-NLS-1$ //$NON-NLS-2$
		}
		throw lastFailure;
	}

	private int attemptUnderLease() throws ESException {
		final ProjectLease lease = acquire();
		final Heartbeat heartbeat = new Heartbeat(lease);
		try {
			for (int round = 1;; round++) {
				update();
				heartbeat.check();
				notifyBeforeCommit();
				heartbeat.check();
				if (!projectSpace.isDirty()) {
					return 0;
				}
				if (options.getCommitCheck() != null) {
					// looks again: an observer may have repaired what was reported
					options.getCommitCheck().beforeCommit(projectSpace.toAPI(), keyCheck.find(), monitor);
					heartbeat.check();
				}
				final CommitController commit = new CommitController(projectSpace, options.getLogMessage(),
					ESCommitCallback.NOCALLBACK, monitor).setLeaseToken(lease.getToken());
				try {
					commit.execute();
					return commit.getSentOperationCount();
				} catch (final ESUpdateRequiredException e) {
					// The server kept the lease: update again within it.
					if (round >= MAX_UPDATES_PER_LEASE) {
						throw e;
					}
				}
			}
		} finally {
			heartbeat.stop();
			release(lease);
		}
	}

	/**
	 * Lets {@link ESSyncObserver}s repair the merged model while the lease is held. Their changes are sent by this
	 * sync's commit and kept out of the undo history.
	 */
	private void notifyBeforeCommit() {
		UndoHistory.enterServerCall();
		try {
			ESWorkspaceProviderImpl.getObserverBus().notify(ESSyncObserver.class)
				.beforeSyncCommit(projectSpace.toAPI(), monitor);
			// after the repairs, so that it finds what is left
			duplicateKeys = keyCheck.report(monitor);
		} finally {
			UndoHistory.exitServerCall();
		}
	}

	private void update() throws ESException {
		final ESUpdateCallback callback = options.getUpdateCallback();
		new UpdateController(projectSpace, null, new CountingUpdateCallback(callback), monitor)
			.setKeyCheck(keyCheck).execute();
	}

	/**
	 * Takes the lease, waiting in line for it if another client holds it. Only the wait runs on another thread, so
	 * that a login the first request may need stays on the caller's, which also asks the monitor meanwhile.
	 */
	private ProjectLease acquire() throws ESException {
		checkCanceled();
		if (options.getMaxLeaseWaitMs() == 0) {
			return requestLease(0);
		}
		try {
			return requestLease(0);
		} catch (final ESLockTimeoutException e) {
			return waitForLease();
		}
	}

	private ProjectLease waitForLease() throws ESException {
		final CompletableFuture<ProjectLease> granted = new CompletableFuture<ProjectLease>();
		final Thread waiting = new Thread(new Runnable() {
			public void run() {
				try {
					granted.complete(requestLease(options.getMaxLeaseWaitMs()));
					// BEGIN SUPRESS CATCH EXCEPTION
				} catch (final Throwable e) {
					// END SUPRESS CATCH EXCEPTION
					granted.completeExceptionally(e);
				}
			}
		}, "EMFStore sync lease wait"); //$NON-NLS-1$
		waiting.setDaemon(true);
		waiting.start();
		boolean taken = false;
		try {
			while (true) {
				try {
					final ProjectLease lease = granted.get(CANCEL_CHECK_MS, TimeUnit.MILLISECONDS);
					taken = true;
					return lease;
				} catch (final TimeoutException e) {
					checkCanceled();
				}
			}
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new ESException("Sync interrupted", e); //$NON-NLS-1$
		} catch (final ExecutionException e) {
			if (e.getCause() instanceof ESException) {
				throw (ESException) e.getCause();
			}
			throw new ESException(e.getCause());
		} finally {
			if (!taken) {
				// the server may still grant it: give it back at once
				granted.thenAccept(this::release);
			}
		}
	}

	private ProjectLease requestLease(final long maxWaitMs) throws ESException {
		final String wire = new ServerCall<String>(projectSpace) {
			@Override
			protected String run() throws ESException {
				return getConnectionManager().acquireProjectLease(getSessionId(),
					getProjectSpace().getProjectId(), Long.valueOf(maxWaitMs));
			}
		}.execute();
		return ProjectLease.fromWire(wire);
	}

	private void checkCanceled() {
		if (monitor.isCanceled()) {
			throw new OperationCanceledException("Sync canceled while waiting for the project"); //$NON-NLS-1$
		}
	}

	private void release(final ProjectLease lease) {
		try {
			new ServerCall<Void>(projectSpace) {
				@Override
				protected Void run() throws ESException {
					getConnectionManager().releaseProjectLease(getSessionId(), getProjectSpace().getProjectId(),
						lease.getToken());
					return null;
				}
			}.execute();
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final Exception e) {
			// END SUPRESS CATCH EXCEPTION
			// The lease ends by itself when it expires.
			WorkspaceUtil.logWarning("Releasing the project lease failed", e); //$NON-NLS-1$
		}
	}

	private static void pause(long millis) throws ESException {
		if (millis <= 0) {
			return;
		}
		try {
			Thread.sleep(millis);
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new ESException("Sync interrupted", e); //$NON-NLS-1$
		}
	}

	/**
	 * Renews the lease on a background thread, and remembers whether renewing failed.
	 */
	private final class Heartbeat {

		private final ScheduledExecutorService executor;
		private final AtomicReference<ESException> failure = new AtomicReference<ESException>();

		Heartbeat(final ProjectLease lease) {
			executor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
				public Thread newThread(Runnable runnable) {
					final Thread thread = new Thread(runnable, "EMFStore sync lease heartbeat"); //$NON-NLS-1$
					thread.setDaemon(true);
					return thread;
				}
			});
			final long period = Math.max(MIN_HEARTBEAT_MS, lease.getDurationMs() / 3);
			executor.scheduleAtFixedRate(new Runnable() {
				public void run() {
					renew(lease);
				}
			}, period, period, TimeUnit.MILLISECONDS);
		}

		private void renew(final ProjectLease lease) {
			if (failure.get() != null) {
				return;
			}
			try {
				new ServerCall<Long>(projectSpace) {
					@Override
					protected Long run() throws ESException {
						return getConnectionManager().renewProjectLease(getSessionId(),
							getProjectSpace().getProjectId(), lease.getToken());
					}
				}.execute();
			} catch (final ESException e) {
				failure.compareAndSet(null, e);
			}
		}

		/**
		 * @throws ESException the renewal's failure, if the lease could not be renewed
		 */
		void check() throws ESException {
			final ESException e = failure.get();
			if (e != null) {
				throw e;
			}
		}

		void stop() {
			executor.shutdownNow();
			try {
				executor.awaitTermination(5, TimeUnit.SECONDS);
			} catch (final InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	/**
	 * Passes everything to the caller's callback, and counts the operations received.
	 */
	private final class CountingUpdateCallback implements ESUpdateCallback {

		private final ESUpdateCallback delegate;

		CountingUpdateCallback(ESUpdateCallback delegate) {
			this.delegate = delegate;
		}

		public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changes,
			ESModelElementIdToEObjectMapping idToEObjectMapping) {
			for (final ESChangePackage changePackage : changes) {
				incomingOperations += changePackage.size();
			}
			return delegate.inspectChanges(project, changes, idToEObjectMapping);
		}

		public void noChangesOnServer() {
			delegate.noChangesOnServer();
		}

		public boolean conflictOccurred(ESConflictSet changeConflict, IProgressMonitor progressMonitor) {
			return delegate.conflictOccurred(changeConflict, progressMonitor);
		}
	}
}
