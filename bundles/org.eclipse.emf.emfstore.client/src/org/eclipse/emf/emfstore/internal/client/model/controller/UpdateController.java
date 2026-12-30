/*******************************************************************************
 * Copyright (c) 2008-2014 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk, Edgar Mueller - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.controller;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException;
import org.eclipse.emf.emfstore.client.observer.ESAfterUpdateObserver;
import org.eclipse.emf.emfstore.client.observer.ESUpdateObserver;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.common.UnknownEMFStoreWorkloadCommand;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ServerCall;
import org.eclipse.emf.emfstore.internal.client.model.exceptions.ChangeConflictException;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.keys.KeyCheck;
import org.eclipse.emf.emfstore.internal.client.model.merge.ProjectMerge;
import org.eclipse.emf.emfstore.internal.client.model.merge.ProjectStates;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreClientUtil;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ChangeConflictSet;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ConflictDetector;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ModelElementIdToEObjectMappingImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.util.ChangePackageUtil;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESDifferentBaseVersionException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;

import com.google.common.collect.Lists;

/**
 * Controller class for updating a project space.
 *
 * @author ovonwesen
 * @author emueller
 */
public class UpdateController extends ServerCall<PrimaryVersionSpec> {

	private static final String LOGGING_PREFIX = "UPDATE"; //$NON-NLS-1$

	private final VersionSpec version;
	private final ESUpdateCallback callback;
	private KeyCheck keyCheck;
	private boolean isApplied;

	/**
	 * Constructor.
	 *
	 * @param projectSpace
	 *            the project space to be updated
	 * @param version
	 *            the target version
	 * @param callback
	 *            an optional update callback instance
	 * @param progress
	 *            a progress monitor that is used to indicate the progress of the update
	 */
	public UpdateController(ProjectSpaceBase projectSpace, VersionSpec version, ESUpdateCallback callback,
		IProgressMonitor progress) {
		super(projectSpace);

		if (!projectSpace.isShared()) {
			throw new ESProjectNotSharedException();
		}

		// SANITY CHECKS
		if (version == null) {
			version = Versions.createHEAD(projectSpace.getBaseVersion());
		}
		if (callback == null) {
			callback = ESUpdateCallback.NOCALLBACK;
		}

		this.version = version;
		this.callback = callback;
		setProgressMonitor(progress);
	}

	/**
	 * Lets the caller report duplicate keys instead of this update.
	 *
	 * @param check takes the changes the update applies
	 * @return this controller
	 */
	public UpdateController setKeyCheck(KeyCheck check) {
		keyCheck = check;
		return this;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ServerCall#run()
	 */
	@Override
	protected PrimaryVersionSpec run() throws ESException {
		getProjectSpace().checkNoUnrecordedChanges();
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Starting update", getProjectSpace(), version.getBranch(), //$NON-NLS-1$
			getUsersession());
		return doUpdate(version);
	}

	private PrimaryVersionSpec doUpdate(VersionSpec version) throws ChangeConflictException, ESException {
		getProgressMonitor().beginTask(Messages.UpdateController_UpdatingProject, 100);
		getProgressMonitor().worked(1);
		getProgressMonitor().subTask(Messages.UpdateController_ResolvingNewVersion);
		final PrimaryVersionSpec resolvedVersion = getProjectSpace().resolveVersionSpec(version, getProgressMonitor());
		if (equalsBaseVersion(resolvedVersion)) {
			checkSameContent(resolvedVersion);
			EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Update not required", getProjectSpace(), //$NON-NLS-1$
				version.getBranch(), getUsersession());
			return resolvedVersion;
		}
		getProgressMonitor().worked(5);

		if (getProgressMonitor().isCanceled()) {
			EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Update cancelled", getProjectSpace(), //$NON-NLS-1$
				version.getBranch(), getUsersession());
			return getProjectSpace().getBaseVersion();
		}

		getProgressMonitor().subTask(Messages.UpdateController_FetchingChanges);

		final List<AbstractChangePackage> incomingChanges = getIncomingChanges(resolvedVersion);

		// The server calls above run outside any transaction. Everything from here on runs in one
		// write transaction, so that the local changes cannot change between copying them,
		// detecting conflicts and applying the merge.
		return RunESCommand.WithException.runWithResult(ESException.class,
			new Callable<PrimaryVersionSpec>() {
				public PrimaryVersionSpec call() throws Exception {
					return applyIncomingChanges(resolvedVersion, incomingChanges);
				}
			});
	}

	private PrimaryVersionSpec applyIncomingChanges(final PrimaryVersionSpec resolvedVersion,
		final List<AbstractChangePackage> incomingChanges) throws ESException {

		checkAndRemoveDuplicateOperations(incomingChanges);

		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Creating local change package", getProjectSpace(), //$NON-NLS-1$
			version.getBranch(), getUsersession());
		AbstractChangePackage copiedLocalChangedPackage = ChangePackageUtil.createChangePackage(
			Configuration.getClientBehavior().useInMemoryChangePackage());
		final ESCloseableIterable<AbstractOperation> operations = getProjectSpace().getLocalChangePackage()
			.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				copiedLocalChangedPackage.add(ModelUtil.clone(operation));
			}
		} finally {
			operations.close();
		}
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Creating local change package..done", getProjectSpace(), //$NON-NLS-1$
			version.getBranch(), getUsersession());

		// build a mapping including deleted and create model elements in local and incoming change packages
		final ModelElementIdToEObjectMappingImpl idToEObjectMapping = new ModelElementIdToEObjectMappingImpl(
			getProjectSpace().getProject(), incomingChanges);
		idToEObjectMapping.put(copiedLocalChangedPackage);

		getProgressMonitor().worked(65);

		if (getProgressMonitor().isCanceled()) {
			return getProjectSpace().getBaseVersion();
		}

		getProgressMonitor().subTask(Messages.UpdateController_CheckingForConflicts);

		final List<ESChangePackage> incomingAPIChangePackages = new ArrayList<ESChangePackage>();
		for (final AbstractChangePackage incomingChange : incomingChanges) {
			incomingAPIChangePackages.add(incomingChange.toAPI());
		}

		// TODO ASYNC review this cancel
		if (getProgressMonitor().isCanceled()
			|| !callback.inspectChanges(
				getProjectSpace().toAPI(),
				incomingAPIChangePackages,
				idToEObjectMapping.toAPI())) {
			EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Update cancelled by user.", getProjectSpace(), //$NON-NLS-1$
				version.getBranch(), getUsersession());

			return getProjectSpace().getBaseVersion();
		}

		ESWorkspaceProviderImpl
			.getObserverBus()
			.notify(ESUpdateObserver.class, true)
			.inspectChanges(
				getProjectSpace().toAPI(),
				incomingAPIChangePackages,
				getProgressMonitor());

		ProjectMerge merge = null;
		if (!getProjectSpace().getLocalChangePackage().isEmpty()) {
			if (Configuration.getClientBehavior().getMergeMode() == Behavior.MergeMode.SLOTS) {
				merge = mergeByProperty(copiedLocalChangedPackage, incomingChanges, idToEObjectMapping);
			}
			if (merge == null) {
				copiedLocalChangedPackage = mergeByOperation(copiedLocalChangedPackage, incomingChanges,
					idToEObjectMapping);
			}
		}

		getProgressMonitor().worked(15);

		getProgressMonitor().subTask(Messages.UpdateController_ApplyingChanges);

		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Applying local changes", getProjectSpace(), //$NON-NLS-1$
			version.getBranch(), getUsersession());
		getProjectSpace().applyChanges(
			resolvedVersion,
			incomingChanges,
			copiedLocalChangedPackage,
			merge,
			getProgressMonitor(),
			true);
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Applying local changes..done", getProjectSpace(), //$NON-NLS-1$
			version.getBranch(), getUsersession());

		final Date now = new Date();
		getProjectSpace().setLastUpdated(now);
		checkIdCache(getProjectSpace().getProject());

		ESWorkspaceProviderImpl.getObserverBus()
			.notify(ESUpdateObserver.class, true)
			.updateCompleted(getProjectSpace().toAPI(), getProgressMonitor());

		if (keyCheck != null) {
			// the sync reports, before it commits
			keyCheck.addIncoming(incomingChanges);
		} else {
			final KeyCheck ownCheck = new KeyCheck(getProjectSpace());
			ownCheck.addIncoming(incomingChanges);
			ownCheck.report(getProgressMonitor());
		}

		isApplied = true;
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Update completed", getProjectSpace(), version.getBranch(), //$NON-NLS-1$
			getUsersession());
		return getProjectSpace().getBaseVersion();
	}

	private AbstractChangePackage mergeByOperation(AbstractChangePackage localChanges,
		List<AbstractChangePackage> incomingChanges, ModelElementIdToEObjectMappingImpl idToEObjectMapping)
		throws ChangeConflictException {
		final ChangeConflictSet conflicts = calcConflicts(localChanges, incomingChanges, idToEObjectMapping);
		if (conflicts.getConflictBuckets().isEmpty()) {
			return localChanges;
		}
		resolve(conflicts, ProjectStates.remote(getProjectSpace().getProject(), localChanges, incomingChanges));
		return getProjectSpace().mergeResolvedConflicts(conflicts, Lists.newArrayList(localChanges), incomingChanges);
	}

	/**
	 * Merges by property and has the callback resolve the conflicts, without changing the project.
	 *
	 * @return the merge, or {@code null} if the model has something it does not support
	 */
	private ProjectMerge mergeByProperty(AbstractChangePackage localChanges,
		List<AbstractChangePackage> incomingChanges, ModelElementIdToEObjectMappingImpl idToEObjectMapping)
		throws ESException {
		final ProjectMerge merge = new ProjectMerge(Configuration.getClientBehavior().getMergeOrder(), localChanges,
			incomingChanges);
		try {
			merge.read(getProjectSpace().getProject());
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			throw new ESException(MessageFormat.format(
				"Update stopped: merging the incoming changes failed ({0}). The project was not changed.", e), e); //$NON-NLS-1$
		}
		if (merge.getUnsupported() != null) {
			ProjectSpaceBase.reportMergeProblem(
				"Merging by property does not support {0}; merging by operation instead", merge.getUnsupported()); //$NON-NLS-1$
			return null;
		}
		final Supplier<Project> remoteState = ProjectStates.remote(getProjectSpace().getProject(), localChanges,
			incomingChanges, merge.getRemote());
		ChangeConflictSet conflicts = merge.merge(idToEObjectMapping);
		while (conflicts != null) {
			conflicts.setRemoteElements(new Function<String, EObject>() {
				public EObject apply(String id) {
					return merge.getRemoteElement(id, remoteState);
				}
			});
			resolve(conflicts, remoteState);
			if (!merge.takeChoices()) {
				throw new ChangeConflictException(Messages.UpdateController_UnresolvedConflicts, conflicts);
			}
			conflicts = merge.merge(idToEObjectMapping);
		}
		return merge;
	}

	private void resolve(ChangeConflictSet conflicts, Supplier<Project> remoteState) throws ChangeConflictException {
		conflicts.setRemoteState(remoteState);
		getProgressMonitor().subTask(Messages.UpdateController_ConflictsDetected);
		if (!callback.conflictOccurred(conflicts.toAPI(), getProgressMonitor())) {
			throw new ChangeConflictException(conflicts);
		}
	}

	/* After a restore, a server gives numbers that some clients already have to other versions. */
	private void checkSameContent(PrimaryVersionSpec resolvedVersion) throws ESDifferentBaseVersionException {
		final long server = resolvedVersion.getProjectStateChecksum();
		final long client = getProjectSpace().getBaseVersion().getProjectStateChecksum();
		if (server != client && isKnown(server) && isKnown(client)) {
			throw new ESDifferentBaseVersionException(
				MessageFormat.format(Messages.UpdateController_DifferentVersion, resolvedVersion.getIdentifier()));
		}
	}

	/* the first version of a project has 0 */
	private static boolean isKnown(long checksum) {
		return checksum != 0 && checksum != ModelUtil.NO_CHECKSUM;
	}

	private boolean equalsBaseVersion(final PrimaryVersionSpec resolvedVersion) {
		return resolvedVersion.compareTo(getProjectSpace().getBaseVersion()) == 0;
	}

	private List<AbstractChangePackage> getIncomingChanges(final PrimaryVersionSpec resolvedVersion)
		throws ESException {
		final List<AbstractChangePackage> changePackages = new UnknownEMFStoreWorkloadCommand<List<AbstractChangePackage>>(
			getProgressMonitor()) {
			@Override
			public List<AbstractChangePackage> run(IProgressMonitor monitor) throws ESException {
				return getConnectionManager().getChanges(getSessionId(), getProjectSpace().getProjectId(),
					getProjectSpace().getBaseVersion(), resolvedVersion);
			}
		}.execute();
		return changePackages;
	}

	private ChangeConflictSet calcConflicts(AbstractChangePackage localChanges,
		List<AbstractChangePackage> changes, ModelElementIdToEObjectMappingImpl idToEObjectMapping) {

		final ConflictDetector conflictDetector = new ConflictDetector();
		return conflictDetector.calculateConflicts(
			Collections.singletonList(localChanges), changes, idToEObjectMapping);
	}

	private void checkAndRemoveDuplicateOperations(List<AbstractChangePackage> incomingChanges) {
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Check and remove duplicate operations..", //$NON-NLS-1$
			getProjectSpace(), version.getBranch(), getUsersession());

		final int baseVersionDelta = removeFromChangePackages(incomingChanges);

		if (baseVersionDelta == 0) {
			EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Check and remove duplicate operations..done", //$NON-NLS-1$
				getProjectSpace(), version.getBranch(), getUsersession());
			return;
		}

		// some change have been matched, fix base version and save
		final PrimaryVersionSpec baseVersion = getProjectSpace().getBaseVersion();
		baseVersion.setIdentifier(baseVersion.getIdentifier() + baseVersionDelta);
		ModelUtil.logError(MessageFormat
			.format(
				Messages.UpdateController_ChangePackagesRemoved
					+ Messages.UpdateController_PullingUpBaseVersion,
				baseVersionDelta, baseVersion.getIdentifier(), baseVersion.getIdentifier() + baseVersionDelta));
		getProjectSpace().save();
		EMFStoreClientUtil.logProjectDetails(LOGGING_PREFIX, "Check and remove duplicate operations..done", //$NON-NLS-1$
			getProjectSpace(), version.getBranch(), getUsersession());
	}

	/**
	 * Remove duplicate change packages from the change package.
	 *
	 * @param incomingChanges incoming change packages
	 * @return baseVersionDelta
	 */
	public int removeFromChangePackages(List<AbstractChangePackage> incomingChanges) {
		final ListIterator<AbstractChangePackage> incomingChangesIterator = incomingChanges.listIterator();
		int baseVersionDelta = 0;

		while (incomingChangesIterator.hasNext()) {
			final AbstractChangePackage incomingChangePackage = incomingChangesIterator.next();
			final AbstractChangePackage[] rest = new AbstractChangePackage[1];
			final boolean hasBeenConsumed = removeDuplicateOperations(
				incomingChangePackage,
				getProjectSpace().getLocalChangePackage(), rest);

			if (hasBeenConsumed) {
				baseVersionDelta += 1;
				incomingChangesIterator.remove();
			} else {
				if (rest[0] != null) {
					incomingChangesIterator.set(rest[0]);
				}
				break;
			}
		}

		return baseVersionDelta;
	}

	/**
	 * Remove duplicate operations.
	 *
	 * @param incomingChanges incoming change package
	 * @param localChanges local change package
	 * @return <code>true</code> when all change packages have been consumed
	 */
	public boolean removeDuplicateOperations(AbstractChangePackage incomingChanges,
		AbstractChangePackage localChanges) {
		return removeDuplicateOperations(incomingChanges, localChanges, new AbstractChangePackage[1]);
	}

	/**
	 * Removes the client's own operations that a version on the server already holds, which happens when a commit
	 * reached the server but the client never learned it: the answer was lost, or the client crashed before saving.
	 * <p>
	 * The local operations start with the version's operations, compared by identifier. If they hold all of them,
	 * the version is consumed and the local operations keep only what follows. If they hold only the first part,
	 * because edits that were committed but never saved were lost in a crash, those first operations are removed
	 * from the local operations and the rest of the version is returned in {@code rest}, to be applied as incoming
	 * changes. The project already has the removed operations, so it then equals the new version once the update
	 * has applied the rest.
	 *
	 * @param incomingChanges incoming change package
	 * @param localChanges local change package
	 * @param rest receives the version's operations after the ones the client has, if only some matched
	 * @return <code>true</code> when the incoming change package has been consumed
	 */
	public boolean removeDuplicateOperations(AbstractChangePackage incomingChanges,
		AbstractChangePackage localChanges, AbstractChangePackage[] rest) {

		if (localChanges.size() == 0) {
			return false;
		}

		final boolean inMemory = Configuration.getClientBehavior().useInMemoryChangePackage();
		final AbstractChangePackage remainingLocal = ChangePackageUtil.createChangePackage(inMemory);
		final ESCloseableIterable<AbstractOperation> localOperations = localChanges.operations();
		final ESCloseableIterable<AbstractOperation> incomingOps = incomingChanges.operations();
		int matched = 0;
		boolean consumed = false;
		try {
			final Iterator<AbstractOperation> localIterator = localOperations.iterable().iterator();
			final Iterator<AbstractOperation> incomingIterator = incomingOps.iterable().iterator();
			AbstractOperation firstUnmatched = null;
			while (localIterator.hasNext() && incomingIterator.hasNext()) {
				final AbstractOperation localOp = localIterator.next();
				if (!incomingIterator.next().getIdentifier().equals(localOp.getIdentifier())) {
					firstUnmatched = localOp;
					break;
				}
				matched++;
			}
			if (matched == 0) {
				// first operation of incoming change package does not match
				return false;
			}
			if (firstUnmatched != null) {
				remainingLocal.add(ModelUtil.clone(firstUnmatched));
			}
			while (localIterator.hasNext()) {
				remainingLocal.add(ModelUtil.clone(localIterator.next()));
			}
			consumed = matched == incomingChanges.size();
			if (!consumed) {
				ModelUtil.logWarning(MessageFormat.format(
					"The local changes hold only the first {0} of the {1} operations of a version this client committed;" //$NON-NLS-1$
						+ " edits committed but not saved were lost locally and are taken from the server", //$NON-NLS-1$
					matched, incomingChanges.size()));
				final AbstractChangePackage remainingIncoming = ChangePackageUtil.createChangePackage(inMemory);
				remainingIncoming.setLogMessage(ModelUtil.clone(incomingChanges.getLogMessage()));
				final ESCloseableIterable<AbstractOperation> again = incomingChanges.operations();
				try {
					int index = 0;
					for (final AbstractOperation operation : again.iterable()) {
						if (index++ >= matched) {
							remainingIncoming.add(ModelUtil.clone(operation));
						}
					}
				} finally {
					again.close();
				}
				rest[0] = remainingIncoming;
			}
		} finally {
			localOperations.close();
			incomingOps.close();
		}
		new EMFStoreCommand() {
			@Override
			protected void doRun() {
				remainingLocal.attachToProjectSpace(getProjectSpace());
			}
		}.run(false);
		return consumed;
	}

	/** Checks the project's id cache against its model, and rebuilds the cache if they disagree. */
	static void checkIdCache(Object project) {
		if (project instanceof IdEObjectCollectionImpl) {
			((IdEObjectCollectionImpl) project).checkIdCache();
		}
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	public PrimaryVersionSpec execute() throws ESException {
		final PrimaryVersionSpec result;
		getProjectSpace().serverActionStarted();
		try {
			result = super.execute();
		} finally {
			getProjectSpace().serverActionEnded();
		}
		// a sync, which sets the check, has its own notification
		if (isApplied && keyCheck == null && getProjectSpace().isDirty()) {
			notifyAfterUpdate();
		}
		return result;
	}

	/** Lets {@link ESAfterUpdateObserver}s repair what the local changes brought into the merged model. */
	private void notifyAfterUpdate() {
		UndoHistory.enterServerCall();
		try {
			ESWorkspaceProviderImpl.getObserverBus().notify(ESAfterUpdateObserver.class)
				.afterUpdate(getProjectSpace().toAPI(), getProgressMonitor());
		} finally {
			UndoHistory.exitServerCall();
		}
	}
}
