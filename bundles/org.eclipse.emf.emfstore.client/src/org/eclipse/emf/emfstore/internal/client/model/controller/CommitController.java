/*******************************************************************************
 * Copyright (c) 2008-2014 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.controller;

import java.io.File;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Callable;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback;
import org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException;
import org.eclipse.emf.emfstore.client.observer.ESCommitObserver;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.common.UnknownEMFStoreWorkloadCommand;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ServerCall;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.keys.KeyCheck;
import org.eclipse.emf.emfstore.internal.client.model.merge.OperationSelection;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreClientUtil;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.FileUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ModelElementIdToEObjectMappingImpl;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidVersionSpecException;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.BranchVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.LogMessage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.util.ChangePackageUtil;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;

/**
 * The controller responsible for performing a commit.
 *
 * @author wesendon
 */
public class CommitController extends ServerCall<PrimaryVersionSpec> {

	private static final String LOGGING_PREFIX = "COMMIT"; //$NON-NLS-1$

	/** How old the head check may be before commit checks again just before sending. */
	private static final long RECHECK_AFTER_MS = 1000L;

	private final String logMessage;
	private final ESCommitCallback callback;
	private final BranchVersionSpec branch;
	private int sentOperationCount;
	private String leaseToken;
	private Collection<String> chosenOperations;

	/**
	 * Constructor.
	 *
	 * @param projectSpace
	 *            the project space whose pending changes should be commited
	 * @param logMessage
	 *            a log message documenting the commit
	 * @param callback
	 *            an callback that will be called during and at the end of the
	 *            commit. May be <code>null</code>.
	 * @param monitor
	 *            an {@link IProgressMonitor} that will be used to inform
	 *            clients about the commit progress. May be <code>null</code>.
	 */
	public CommitController(ProjectSpaceBase projectSpace, String logMessage, ESCommitCallback callback,
		IProgressMonitor monitor) {
		this(projectSpace, null, logMessage, callback, monitor);
	}

	/**
	 * Branching Constructor.
	 *
	 * @param projectSpace
	 *            the project space whose pending changes should be committed
	 * @param branch
	 *            Specification of the branch to which the changes should be
	 *            committed.
	 * @param logMessage
	 *            a log message documenting the commit
	 * @param callback
	 *            an callback that will be called during and at the end of the
	 *            commit. May be <code>null</code>.
	 * @param monitor
	 *            an {@link IProgressMonitor} that will be used to inform
	 *            clients about the commit progress. May be <code>null</code>.
	 */
	public CommitController(ProjectSpaceBase projectSpace, BranchVersionSpec branch, String logMessage,
		ESCommitCallback callback, IProgressMonitor monitor) {
		super(projectSpace);
		this.branch = branch;
		this.logMessage = logMessage == null ? Messages.CommitController_NoMessage : logMessage;
		this.callback = callback == null ? ESCommitCallback.NOCALLBACK : callback;
		setProgressMonitor(monitor);
	}

	/**
	 * Commits under a project lease the caller holds: the server checks the lease, and releases it when
	 * the commit succeeds.
	 *
	 * @param leaseToken the lease's token, or {@code null} to commit without one
	 * @return this controller
	 */
	public CommitController setLeaseToken(String leaseToken) {
		this.leaseToken = leaseToken;
		return this;
	}

	/**
	 * @return how many operations the last attempt to commit sent to the server
	 */
	public int getSentOperationCount() {
		return sentOperationCount;
	}

	@Override
	protected PrimaryVersionSpec run() throws ESException {
		getProjectSpace().checkNoUnrecordedChanges();
		return commit(logMessage, branch);
	}

	private PrimaryVersionSpec commit(final String logMessage, final BranchVersionSpec branch)
		throws InvalidVersionSpecException, ESUpdateRequiredException, ESException {
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "CommitController started", getProjectSpace(), branch, //$NON-NLS-1$
			getUsersession());

		if (!getProjectSpace().isShared()) {
			EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Stopping commit because project is not shared", //$NON-NLS-1$
				getProjectSpace(), branch, getUsersession());
			throw new ESProjectNotSharedException();
		}

		getProgressMonitor().beginTask(Messages.CommitController_CommitingChanges, 100);
		getProgressMonitor().worked(1);
		getProgressMonitor().subTask(Messages.CommitController_CheckingChanges);

		// check if there are any changes. Branch commits are allowed with no changes, whereas normal commits are not.
		if (branch == null
			&& (!getProjectSpace().isDirty() || chosenOperations != null && chosenOperations.isEmpty())) {
			callback.noLocalChanges(getProjectSpace().toAPI());
			EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Stopping commit because no changes and no new branch", //$NON-NLS-1$
				getProjectSpace(), branch, getUsersession());
			return getProjectSpace().getBaseVersion();
		}

		RunESCommand.run(new Callable<Void>() {
			public Void call() throws Exception {
				getProjectSpace().cleanCutElements();
				return null;
			}
		});

		getProgressMonitor().subTask(Messages.CommitController_ResolvingNewVersion);

		// Under a lease the sync has just updated to the head, and no one else can commit meanwhile
		if (leaseToken == null || branch != null) {
			checkForCommitPreconditions(branch, getProgressMonitor());
		}
		final long checkedAt = System.currentTimeMillis();

		getProgressMonitor().worked(10);
		getProgressMonitor().subTask(Messages.CommitController_GatheringChanges);
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Gathering changes...", //$NON-NLS-1$
			getProjectSpace(), branch, getUsersession());

		final AbstractChangePackage localChangePackage = chosenOperations == null
			? getProjectSpace().getLocalChangePackage()
			: copyChosenOperations();
		try {
			return commit(logMessage, branch, localChangePackage, checkedAt);
		} finally {
			if (chosenOperations != null) {
				deleteFiles(localChangePackage);
			}
		}
	}

	private PrimaryVersionSpec commit(final String logMessage, final BranchVersionSpec branch,
		final AbstractChangePackage localChangePackage, final long checkedAt) throws ESException {
		setLogMessage(logMessage, localChangePackage);

		if (leaseToken == null) {
			// a sync has reported already
			new KeyCheck(getProjectSpace()).report(getProgressMonitor());
		}

		ESWorkspaceProviderImpl.getObserverBus().notify(ESCommitObserver.class)
			.inspectChanges(getProjectSpace().toAPI(), localChangePackage.toAPI(), getProgressMonitor());

		final ModelElementIdToEObjectMappingImpl idToEObjectMapping = new ModelElementIdToEObjectMappingImpl(
			getProjectSpace().getProject(), localChangePackage);

		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Gathering changes... done", //$NON-NLS-1$
			getProjectSpace(), branch, getUsersession());

		getProgressMonitor().subTask(Messages.CommitController_PresentingChanges);
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Presenting changes...", //$NON-NLS-1$
			getProjectSpace(), branch, getUsersession());
		if (!callback.inspectChanges(getProjectSpace().toAPI(),
			localChangePackage.toAPI(),
			idToEObjectMapping.toAPI())
			|| getProgressMonitor().isCanceled()) {
			EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Commit vetoed by ESCommitCallback/ProgressMonitor", //$NON-NLS-1$
				getProjectSpace(), branch, getUsersession());

			return getProjectSpace().getBaseVersion();
		}
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Presenting changes... done", //$NON-NLS-1$
			getProjectSpace(), branch, getUsersession());

		getProgressMonitor().subTask(Messages.CommitController_SendingFilesToServer);
		// TODO reimplement with ObserverBus and think about subtasks for commit
		getProjectSpace().getFileTransferManager().uploadQueuedFiles(getProgressMonitor());
		getProgressMonitor().worked(30);

		getProgressMonitor().subTask(Messages.CommitController_SendingChangesToServer);

		// Check again only if the first answer may be stale, for example after a user inspected the changes. The
		// server refuses a commit whose base is not the head anyway, and that is handled below; checking first
		// only avoids sending the changes for nothing.
		if (branch != null || leaseToken == null && System.currentTimeMillis() - checkedAt > RECHECK_AFTER_MS) {
			if (checkForCommitPreconditions(branch, getProgressMonitor())
				&& !presentChangesAgain(branch, localChangePackage, idToEObjectMapping)) {
				return getProjectSpace().getBaseVersion();
			}
		}

		PrimaryVersionSpec newBaseVersion;
		for (;;) {
			try {
				newBaseVersion = performCommit(branch, localChangePackage);
				break;
			} catch (final ESUpdateRequiredException e) {
				// another client committed since the check: the same choice the check would have offered
				if (!updateAfterRefusal(branch, e)) {
					throw e;
				}
				if (!presentChangesAgain(branch, localChangePackage, idToEObjectMapping)) {
					return getProjectSpace().getBaseVersion();
				}
			}
		}
		return commitAfterUpdate(branch, newBaseVersion);
	}

	private boolean updateAfterRefusal(BranchVersionSpec branch, ESUpdateRequiredException refusal)
		throws ESException {
		if (chosenOperations != null) {
			// an update merges the operations, so the chosen ones could not be told apart any more
			return false;
		}
		if (leaseToken != null || branch != null) {
			// the sync updates within its lease and retries
			return false;
		}
		final PrimaryVersionSpec before = getProjectSpace().getBaseVersion();
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Update required", getProjectSpace(), branch, //$NON-NLS-1$
			getUsersession());
		if (!callback.baseVersionOutOfDate(getProjectSpace().toAPI(), getProgressMonitor())) {
			return false;
		}
		// a callback that agreed but did not update would be refused again
		return !before.equals(getProjectSpace().getBaseVersion());
	}

	private boolean presentChangesAgain(BranchVersionSpec branch, AbstractChangePackage localChangePackage,
		ModelElementIdToEObjectMappingImpl idToEObjectMapping) {
		getProgressMonitor().subTask("Presenting Changes"); //$NON-NLS-1$
		if (!callback.inspectChanges(getProjectSpace().toAPI(),
			localChangePackage.toAPI(),
			idToEObjectMapping.toAPI())
			|| getProgressMonitor().isCanceled()) {
			EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX,
				"Stopping commit because updated project was vetoed.", getProjectSpace(), branch, getUsersession()); //$NON-NLS-1$
			return false;
		}
		return true;
	}

	private PrimaryVersionSpec commitAfterUpdate(final BranchVersionSpec branch,
		final PrimaryVersionSpec newBaseVersion) throws ESException {

		// TODO reimplement with ObserverBus and think about subtasks for commit
		getProgressMonitor().worked(35);
		getProgressMonitor().subTask("Sending files to server"); //$NON-NLS-1$

		getProjectSpace().getFileTransferManager().uploadQueuedFiles(getProgressMonitor());

		getProgressMonitor().worked(30);
		getProgressMonitor().subTask(Messages.CommitController_FinalizingCommit);
		finalizeCommit(newBaseVersion);

		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Commit successful", getProjectSpace(), branch, //$NON-NLS-1$
			getUsersession());
		return newBaseVersion;
	}

	/**
	 * Makes the committed version the new base version, in one write transaction.
	 *
	 * <p>
	 * The server call runs outside any transaction, so the user can keep editing during it. Those
	 * edits come after the sent operations in the local change package, and the server's checksum
	 * does not cover them. So they are undone before the checksum check and redone afterwards,
	 * and only the sent operations are removed from the local change package.
	 * </p>
	 *
	 * @param newBaseVersion the version the server created
	 * @throws ESException if the checksum does not match and the checksum error handler gives up
	 */
	private static void logReapplyFailure(RuntimeException failure) {
		if (failure != null) {
			WorkspaceUtil.logException(
				"A listener failed while edits made during a commit were put back; they are kept as local changes", //$NON-NLS-1$
				failure);
		}
	}

	private void finalizeCommit(final PrimaryVersionSpec newBaseVersion) throws ESException {
		RunESCommand.WithException.run(ESException.class, new Callable<Void>() {
			public Void call() throws Exception {
				final ProjectSpaceBase projectSpace = getProjectSpace();
				if (chosenOperations != null) {
					finalizeChosen(newBaseVersion);
					return null;
				}
				final List<AbstractOperation> laterOperations = removeOperationsAfterSent(
					projectSpace.getLocalChangePackage());
				projectSpace.applyOperations(reversed(laterOperations), false);
				try {
					getProgressMonitor().subTask(Messages.CommitController_ComputingChecksum);
					handleChecksumProcessing(newBaseVersion, projectSpace.getProject());
					// BEGIN SUPRESS CATCH EXCEPTION
				} catch (final Exception e) {
					// END SUPRESS CATCH EXCEPTION
					// The commit stays unfinished, as before: restore the later edits on top.
					logReapplyFailure(projectSpace.reapplyLocalOperations(laterOperations));
					throw e;
				}
				projectSpace.setBaseVersion(newBaseVersion);
				projectSpace.getLocalChangePackage().clear();
				projectSpace.setMergedVersion(null);
				// The server has the commit, so a listener failing while the later edits are put back must not
				// undo this step or lose the edits: they stay local operations and the failure is logged.
				logReapplyFailure(projectSpace.reapplyLocalOperations(laterOperations));
				committed(newBaseVersion);
				return null;
			}
		});
	}

	private void committed(PrimaryVersionSpec newBaseVersion) {
		getProjectSpace().updateDirtyState();
		UpdateController.checkIdCache(getProjectSpace().getProject());

		// Observers ran inside the caller's command before, and may write to the model.
		ESWorkspaceProviderImpl.getObserverBus().notify(ESCommitObserver.class)
			.commitCompleted(getProjectSpace().toAPI(), newBaseVersion.toAPI(), getProgressMonitor());
	}

	/**
	 * Takes the committed operations out of the local changes. The model doesn't change: the check before the commit has
	 * shown that it is the same with the others made after them.
	 */
	private void finalizeChosen(PrimaryVersionSpec newBaseVersion) throws ESException {
		final ProjectSpaceBase projectSpace = getProjectSpace();
		final AbstractChangePackage localChanges = projectSpace.getLocalChangePackage();
		final OperationSelection selection = new OperationSelection(projectSpace.getProject(), localChanges,
			chosenOperations);
		getProgressMonitor().subTask(Messages.CommitController_ComputingChecksum);
		if (Configuration.getClientBehavior().isChecksumCheckActive()) {
			handleChecksumProcessing(newBaseVersion, selection.copyWithChosen());
		}
		projectSpace.setBaseVersion(newBaseVersion);
		projectSpace.setMergedVersion(null);
		localChanges.clear();
		localChanges.addAll(selection.getOthers());
		committed(newBaseVersion);
	}

	/**
	 * Commits only some of the local operations. The others stay local.
	 *
	 * @param identifiers the identifiers of the operations to commit
	 * @return this
	 */
	public CommitController setOperations(Collection<String> identifiers) {
		chosenOperations = new LinkedHashSet<String>(identifiers);
		return this;
	}

	private AbstractChangePackage copyChosenOperations() throws ESException {
		return RunESCommand.WithException.runWithResult(ESException.class, new Callable<AbstractChangePackage>() {
			public AbstractChangePackage call() throws Exception {
				final OperationSelection selection = new OperationSelection(getProjectSpace().getProject(),
					getProjectSpace().getLocalChangePackage(), chosenOperations);
				selection.checkChosenFirst();
				final AbstractChangePackage chosen = ChangePackageUtil.createChangePackage(
					Configuration.getClientBehavior().useInMemoryChangePackage());
				for (final AbstractOperation operation : selection.getChosen()) {
					chosen.add(ModelUtil.clone(operation));
				}
				return chosen;
			}
		});
	}

	/**
	 * Removes the operations recorded after the snapshot was sent, and returns them in the order
	 * they were recorded.
	 */
	private List<AbstractOperation> removeOperationsAfterSent(AbstractChangePackage localChangePackage) {
		final int later = localChangePackage.size() - sentOperationCount;
		if (later <= 0) {
			return Collections.emptyList();
		}
		final List<AbstractOperation> removed = new ArrayList<AbstractOperation>(
			localChangePackage.removeAtEnd(later));
		// removeAtEnd returns the last operation first
		Collections.reverse(removed);
		return removed;
	}

	private static List<AbstractOperation> reversed(List<AbstractOperation> operations) {
		final List<AbstractOperation> reversed = new ArrayList<AbstractOperation>(operations.size());
		for (int i = operations.size() - 1; i >= 0; i--) {
			reversed.add(operations.get(i).reverse());
		}
		return reversed;
	}

	private void handleChecksumProcessing(final PrimaryVersionSpec newBaseVersion, Project project)
		throws ESException {
		boolean validChecksum = true;
		try {
			validChecksum = performChecksumCheck(newBaseVersion, project);
		} catch (final SerializationException exception) {
			WorkspaceUtil.logWarning(MessageFormat.format(Messages.CommitController_ChecksumComputationFailed,
				getProjectSpace().getProjectName()), exception);
		}

		if (!validChecksum) {
			getProgressMonitor().subTask(Messages.CommitController_InvalidChecksum);
			final boolean errorHandled = Configuration.getClientBehavior().getChecksumErrorHandler()
				.execute(getProjectSpace().toAPI(), newBaseVersion.toAPI(), getProgressMonitor());
			if (!errorHandled) {
				throw new ESException(Messages.CommitController_CommitCancelled_InvalidChecksum);
			}
		}
	}

	private PrimaryVersionSpec performCommit(final BranchVersionSpec branch, final AbstractChangePackage changePackage)
		throws ESException {

		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Perform commit..", getProjectSpace(), branch, //$NON-NLS-1$
			getUsersession());
		// Send a snapshot: edits made while the server call runs go on being recorded into the
		// local change package and must not be sent, or be half sent.
		final AbstractChangePackage sentChanges = snapshot(changePackage);
		sentOperationCount = sentChanges.size();

		// Branching case: branch specifier added
		final PrimaryVersionSpec newBaseVersion;
		try {
			newBaseVersion = new UnknownEMFStoreWorkloadCommand<PrimaryVersionSpec>(
				getProgressMonitor()) {
				@Override
				public PrimaryVersionSpec run(IProgressMonitor monitor) throws ESException {
					if (leaseToken != null) {
						return getConnectionManager().createVersionWithLease(
							getUsersession().getSessionId(),
							getProjectSpace().getProjectId(),
							leaseToken,
							getProjectSpace().getBaseVersion(),
							sentChanges,
							branch,
							getProjectSpace().getMergedVersion(),
							sentChanges.getLogMessage());
					}
					return getConnectionManager().createVersion(
						getUsersession().getSessionId(),
						getProjectSpace().getProjectId(),
						getProjectSpace().getBaseVersion(),
						sentChanges,
						branch,
						getProjectSpace().getMergedVersion(),
						sentChanges.getLogMessage());
				}
			}.execute();
		} finally {
			deleteFiles(sentChanges);
		}

		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Perform commit.. done", getProjectSpace(), branch, //$NON-NLS-1$
			getUsersession());
		return newBaseVersion;
	}

	private static void deleteFiles(AbstractChangePackage changePackage) {
		if (changePackage instanceof FileBasedChangePackage) {
			final FileBasedChangePackage fileBased = (FileBasedChangePackage) changePackage;
			new File(fileBased.getFilePath()).delete();
			new File(fileBased.getTempFilePath()).delete();
		}
	}

	/**
	 * Copies the local changes, holding the editing domain so that no edit is recorded meanwhile. A file based change
	 * package is copied as its file, without reading its operations.
	 */
	private AbstractChangePackage snapshot(final AbstractChangePackage changePackage) {
		return RunESCommand.runWithResult(new Callable<AbstractChangePackage>() {
			public AbstractChangePackage call() throws Exception {
				if (changePackage instanceof FileBasedChangePackage) {
					final FileBasedChangePackage source = (FileBasedChangePackage) changePackage;
					final FileBasedChangePackage copy = (FileBasedChangePackage) ChangePackageUtil
						.createChangePackage(false);
					FileUtil.copyFile(new File(source.getTempFilePath()), new File(copy.getTempFilePath()));
					copy.setLogMessage(ModelUtil.clone(source.getLogMessage()));
					return copy;
				}
				final AbstractChangePackage copy = ChangePackageUtil.createChangePackage(true);
				final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
				try {
					for (final AbstractOperation operation : operations.iterable()) {
						copy.add(ModelUtil.clone(operation));
					}
				} finally {
					operations.close();
				}
				copy.setLogMessage(ModelUtil.clone(changePackage.getLogMessage()));
				return copy;
			}
		});
	}

	private void setLogMessage(final String logMessage, final AbstractChangePackage changePackage) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() throws Exception {
				final LogMessage logMsg = VersioningFactory.eINSTANCE.createLogMessage();
				logMsg.setMessage(logMessage);
				logMsg.setClientDate(new Date());
				logMsg.setAuthor(getProjectSpace().getUsersession().getUsername());
				changePackage.setLogMessage(logMsg);
				return null;
			}
		});
	}

	private boolean performChecksumCheck(PrimaryVersionSpec newBaseVersion, Project project)
		throws SerializationException {
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Perform checksum check..", getProjectSpace(), branch, //$NON-NLS-1$
			getUsersession());

		if (Configuration.getClientBehavior().isChecksumCheckActive()) {
			final long computedChecksum = ModelUtil.computeChecksum(project,
				getProjectSpace().getChecksumTimeZone());
			EMFStoreClientUtil.logProjectDetails(
				LOGGING_PREFIX, MessageFormat.format("Computed Checksum: {0} , ProjectState Checksum: {1}", //$NON-NLS-1$
					computedChecksum, newBaseVersion.getProjectStateChecksum()),
				getProjectSpace(), branch, getUsersession());
			return computedChecksum == newBaseVersion.getProjectStateChecksum();
		}

		return true;
	}

	private boolean checkForCommitPreconditions(final BranchVersionSpec branch, IProgressMonitor monitor)
		throws InvalidVersionSpecException,
		ESException, ESUpdateRequiredException {
		if (branch != null) {
			// check branch conditions
			if (StringUtils.isEmpty(branch.getBranch())) {
				EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Stopping commit because of empty branch name", //$NON-NLS-1$
					getProjectSpace(), branch, getUsersession());
				throw new InvalidVersionSpecException(Messages.CommitController_EmptyBranchName);
			}
			PrimaryVersionSpec potentialBranch = null;
			try {
				potentialBranch = getProjectSpace().resolveVersionSpec(branch, monitor);
			} catch (final InvalidVersionSpecException e) {
				// branch doesn't exist, create.
			}
			if (potentialBranch != null) {
				throw new InvalidVersionSpecException(Messages.CommitController_BranchAlreadyExists);
			}

		} else {
			// check if we need to update first
			final PrimaryVersionSpec resolvedVersion = getProjectSpace()
				.resolveVersionSpec(
					Versions.createHEAD(getProjectSpace().getBaseVersion()), monitor);
			if (!getProjectSpace().getBaseVersion().equals(resolvedVersion)) {
				EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Update required", getProjectSpace(), branch, //$NON-NLS-1$
					getUsersession());
				if (chosenOperations != null
					|| !callback.baseVersionOutOfDate(getProjectSpace().toAPI(), getProgressMonitor())) {
					EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Stopping commit because update required", //$NON-NLS-1$
						getProjectSpace(), branch, getUsersession());
					throw new ESUpdateRequiredException();
				}
				return true;
			}
		}
		return false;
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	public PrimaryVersionSpec execute() throws ESException {
		getProjectSpace().serverActionStarted();
		try {
			return super.execute();
		} finally {
			getProjectSpace().serverActionEnded();
		}
	}
}
