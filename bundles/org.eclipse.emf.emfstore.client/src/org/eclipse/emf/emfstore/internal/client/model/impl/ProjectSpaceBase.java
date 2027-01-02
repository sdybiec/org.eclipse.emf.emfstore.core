/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk, Edgar Mueller, Maximilian Koegel - initial API and implementation
 * Johannes Faltermeier - adaptions for independent storage
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.impl;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.notify.Adapter;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.notify.Notifier;
import org.eclipse.emf.common.notify.impl.NotificationImpl;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature.Setting;
import org.eclipse.emf.ecore.change.ChangeDescription;
import org.eclipse.emf.ecore.change.util.ChangeRecorder;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.ECrossReferenceAdapter;
import org.eclipse.emf.ecore.util.EcoreUtil.UsageCrossReferencer;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.emfstore.client.ESAttachments;
import org.eclipse.emf.emfstore.client.ESProjectWatch;
import org.eclipse.emf.emfstore.client.ESServerChangeListener;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.changetracking.ESCommandStack;
import org.eclipse.emf.emfstore.client.exceptions.ESDependentOperationsException;
import org.eclipse.emf.emfstore.client.exceptions.ESForeignChangeException;
import org.eclipse.emf.emfstore.client.exceptions.ESUnrecordedChangesException;
import org.eclipse.emf.emfstore.client.handler.ESRunnableContext;
import org.eclipse.emf.emfstore.client.observer.ESLoginObserver;
import org.eclipse.emf.emfstore.client.observer.ESMergeObserver;
import org.eclipse.emf.emfstore.client.observer.ESUndoHistoryObserver;
import org.eclipse.emf.emfstore.client.util.ESClientURIUtil;
import org.eclipse.emf.emfstore.client.util.ESVoidCallable;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionElement;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPoint;
import org.eclipse.emf.emfstore.internal.client.importexport.impl.ExportChangesController;
import org.eclipse.emf.emfstore.internal.client.importexport.impl.ExportProjectController;
import org.eclipse.emf.emfstore.internal.client.model.CompositeOperationHandle;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.Usersession;
import org.eclipse.emf.emfstore.internal.client.model.changeTracking.ForeignChangeGuard;
import org.eclipse.emf.emfstore.internal.client.model.changeTracking.merging.ConflictResolver;
import org.eclipse.emf.emfstore.internal.client.model.changeTracking.notification.recording.NotificationRecorder;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ServerCall;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.ServerTimeZones;
import org.eclipse.emf.emfstore.internal.client.model.controller.CommitController;
import org.eclipse.emf.emfstore.internal.client.model.controller.ShareController;
import org.eclipse.emf.emfstore.internal.client.model.controller.UpdateController;
import org.eclipse.emf.emfstore.internal.client.model.exceptions.ChangeConflictException;
import org.eclipse.emf.emfstore.internal.client.model.exceptions.IllegalProjectSpaceStateException;
import org.eclipse.emf.emfstore.internal.client.model.exceptions.MEUrlResolutionException;
import org.eclipse.emf.emfstore.internal.client.model.exceptions.PropertyNotFoundException;
import org.eclipse.emf.emfstore.internal.client.model.filetransfer.AttachmentsImpl;
import org.eclipse.emf.emfstore.internal.client.model.filetransfer.FileDownloadStatus;
import org.eclipse.emf.emfstore.internal.client.model.filetransfer.FileInformation;
import org.eclipse.emf.emfstore.internal.client.model.filetransfer.FileTransferManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.merge.OperationSelection;
import org.eclipse.emf.emfstore.internal.client.model.merge.ProjectMerge;
import org.eclipse.emf.emfstore.internal.client.model.merge.ProjectStates;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.UndoExemptWriter;
import org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.client.observers.DeleteProjectSpaceObserver;
import org.eclipse.emf.emfstore.internal.client.properties.PropertyManager;
import org.eclipse.emf.emfstore.internal.client.startup.WorkspaceMigrator;
import org.eclipse.emf.emfstore.internal.common.ChecksumTimeZone;
import org.eclipse.emf.emfstore.internal.common.ESDisposable;
import org.eclipse.emf.emfstore.internal.common.ExtensionRegistry;
import org.eclipse.emf.emfstore.internal.common.FeatureMapResource;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdentifiableElementImpl;
import org.eclipse.emf.emfstore.internal.common.model.impl.ProjectImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ChangeConflictSet;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ContainmentCycles;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ConflictBucket;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ConflictDetector;
import org.eclipse.emf.emfstore.internal.server.exceptions.FileTransferException;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidVersionSpecException;
import org.eclipse.emf.emfstore.internal.server.model.FileIdentifier;
import org.eclipse.emf.emfstore.internal.server.model.ProjectInfo;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACUser;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.OrgUnitProperty;
import org.eclipse.emf.emfstore.internal.server.model.url.ModelElementUrlFragment;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.BranchInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.BranchVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.LogMessage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.TagVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.FileBasedChangePackageImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.ChangePackageContainer;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.util.ChangePackageUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.util.OperationUtil;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;

/**
 * Project space base class that contains custom user methods.
 *
 * @author koegel
 * @author wesendon
 * @author emueller
 * @author jfaltermeier
 *
 */
public abstract class ProjectSpaceBase extends IdentifiableElementImpl
	implements ProjectSpace, ESLoginObserver, ESDisposable, ChangePackageContainer {

	private ESLocalProjectImpl esLocalProjectImpl;

	private boolean initCompleted;
	private boolean isTransient;
	/* what is in the file, if this client wrote it */
	private TimeZone savedChecksumTimeZone;
	private boolean disposed;

	private final AtomicInteger serverActions = new AtomicInteger();
	private final List<ProjectWatch> watches = new CopyOnWriteArrayList<ProjectWatch>();

	private FileTransferManager fileTransferManager;
	private OperationManager operationManager;

	private PropertyManager propertyManager;
	private final Map<String, OrgUnitProperty> propertyMap;

	private ResourceSet resourceSet;

	private final ReentrantLock syncLock = new ReentrantLock(true);
	private ResourcePersister resourcePersister;

	/**
	 * System property that turns the inverse cross-reference cache off when set to {@code false}, like the
	 * {@code org.eclipse.emf.emfstore.client.inverseCrossReferenceCache} extension point.
	 */
	public static final String INVERSE_CROSS_REFERENCE_CACHE_PROPERTY = "emfstore.client.inverseCrossReferenceCache"; //$NON-NLS-1$

	private ECrossReferenceAdapter crossReferenceAdapter;
	private ESRunnableContext runnableContext;

	private boolean applyingChanges;
	/** System property for tests: {@code fail} to fail an update whose merged version was not written exactly. */
	private static final String MERGE_VERIFY_PROPERTY = "emfstore.merge.verify"; //$NON-NLS-1$

	private ForeignChangeGuard foreignChangeGuard;
	private final List<Runnable> afterIncomingChanges = new ArrayList<Runnable>();
	/**
	 * Constructor.
	 */
	public ProjectSpaceBase() {
		propertyMap = new LinkedHashMap<String, OrgUnitProperty>();
		initRunnableContext();
	}

	/**
	 * <p>
	 * Provides a context in which a {@link Runnable} is executed.
	 * </p>
	 * <p>
	 * This may be used to provide a context while applying operations on a
	 * {@link org.eclipse.emf.emfstore.client.ESLocalProject}.
	 * </p>
	 *
	 * @param runnableContext
	 *            the runnable context to be set
	 */
	public void setRunnableContext(ESRunnableContext runnableContext) {
		this.runnableContext = runnableContext;
	}

	private void initRunnableContext() {
		runnableContext = ExtensionRegistry.INSTANCE.get(
			RUNNABLE_CONTEXT_ID,
			ESRunnableContext.class,
			new DefaultRunnableContext(), true);
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#addFile(java.io.File)
	 */
	public FileIdentifier addFile(File file) throws FileTransferException {
		return fileTransferManager.addFile(file);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#addFile(java.io.File, java.lang.String)
	 */
	public FileIdentifier addFile(File file, String fileIdentifier) throws FileTransferException {
		return fileTransferManager.addFile(file, fileIdentifier);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#addOperations(java.util.List)
	 */
	public void addOperations(List<? extends AbstractOperation> operations) {

		final List<AbstractOperation> ops = new ArrayList<AbstractOperation>();
		for (final AbstractOperation operation : operations) {
			ops.add(operation);
		}

		UndoExemptWriter.Lookup.run(this, new Runnable() {
			public void run() {
				getLocalChangePackage().addAll(ops);
			}
		});

		updateDirtyState();

		for (final AbstractOperation op : operations) {
			operationManager.notifyOperationExecuted(op);
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#addTag(org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec,
	 *      org.eclipse.emf.emfstore.internal.server.model.versioning.TagVersionSpec)
	 */
	public void addTag(PrimaryVersionSpec versionSpec, TagVersionSpec tag) throws ESException {
		final ConnectionManager cm = getWorkspaceProvider().getConnectionManager();
		cm.addTag(getUsersession().getSessionId(), getProjectId(), versionSpec, tag);
	}

	/**
	 * Helper method which applies merged changes on the ProjectSpace. This
	 * method is used by merge mechanisms in update as well as branch merging.
	 *
	 * @param baseSpec
	 *            new base version
	 * @param incomingChangePackages
	 *            changes from the current branch
	 * @param myChanges
	 *            merged changes
	 * @param progressMonitor
	 *            an {@link IProgressMonitor} to inform about the progress of the UpdateCallback in case it is called
	 * @param runChecksumCheckOnBaseSpec
	 *            whether the checksum check is performed while applying the changes
	 *
	 * @throws ESException in case the checksum comparison failed and the activated IChecksumErrorHandler
	 *             also failed
	 */
	public void applyChanges(PrimaryVersionSpec baseSpec, List<AbstractChangePackage> incomingChangePackages,
		AbstractChangePackage myChanges, IProgressMonitor progressMonitor, boolean runChecksumCheckOnBaseSpec)
		throws ESException {
		applyChanges(baseSpec, incomingChangePackages, myChanges, null, progressMonitor, runChecksumCheckOnBaseSpec);
	}

	/**
	 * Applies incoming changes like
	 * {@link #applyChanges(PrimaryVersionSpec, List, AbstractChangePackage, IProgressMonitor, boolean)}, and merges
	 * the local changes with them property by property.
	 *
	 * @param baseSpec
	 *            new base version
	 * @param incomingChangePackages
	 *            changes from the current branch
	 * @param myChanges
	 *            a copy of the local changes
	 * @param merge
	 *            merges the changes; {@code null} to apply {@code myChanges} as they are
	 * @param progressMonitor
	 *            an {@link IProgressMonitor} to inform about the progress
	 * @param runChecksumCheckOnBaseSpec
	 *            whether the checksum check is performed while applying the changes
	 *
	 * @throws ESException if the update failed; it is rolled back
	 */
	public void applyChanges(PrimaryVersionSpec baseSpec, List<AbstractChangePackage> incomingChangePackages,
		AbstractChangePackage myChanges, ProjectMerge merge, IProgressMonitor progressMonitor,
		boolean runChecksumCheckOnBaseSpec) throws ESException {

		// everything the update does to the project is recorded, so a failed update can put the project
		// back exactly as it was, including changes that other code made in response to notifications
		final Project project = getProject();
		final List<AbstractOperation> localOperations = copyLocalOperations();
		final ChangeRecorder recorder = new FirstChangeRecorder(project);
		final ForeignChangeGuard guard = new ForeignChangeGuard(
			Configuration.getClientBehavior().getForeignChangeMode());
		project.addIdEObjectCollectionChangeObserver(guard);
		foreignChangeGuard = guard;
		applyingChanges = true;
		try {
			// revert local changes
			notifyPreRevertMyChanges(getLocalChangePackage());
			guard.watch(ForeignChangeGuard.Step.REVERT_LOCAL);
			revert();
			guard.watch(null);
			guard.check(false);
			notifyPostRevertMyChanges();

			// apply changes from repo. incoming (aka theirs)
			guard.watch(ForeignChangeGuard.Step.APPLY_INCOMING);
			applyChangePackages(incomingChangePackages, false);
			guard.watch(null);
			guard.check(true);
			if (runChecksumCheckOnBaseSpec) {
				runChecksumTests(baseSpec, progressMonitor);
			}
			notifyPostApplyTheirChanges(incomingChangePackages);

			if (merge == null) {
				reapplyLocalChanges(myChanges);
				notifyPostApplyMergedChanges(myChanges);
			} else {
				applyMergedChanges(merge);
				notifyPostApplyMergedChanges(getLocalChangePackage());
			}
			// a change from another thread fails the update even if this thread did not notice it so far
			guard.check(false);

			applyingChanges = false;
			runQueuedWork();

			setBaseVersion(baseSpec);
			save();
			checkUndoHistory(incomingChangePackages, localOperations);
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final ForeignChangeAbort e) {
			// END SUPRESS CATCH EXCEPTION
			final ESException failure = preferOtherThread(guard, e.getCause());
			rollBack(project, recorder, guard, localOperations, failure);
			throw failure;
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			final ESException failure = preferOtherThread(guard, new ESException(MessageFormat.format(
				"Update stopped: applying the incoming changes failed ({0}). The update was rolled back.", //$NON-NLS-1$
				e), e));
			rollBack(project, recorder, guard, localOperations, failure);
			// thrown as a checked exception so that an enclosing transaction keeps the rolled-back state
			// instead of rolling back again from its own record, which a throwing listener may have cut short
			throw failure;
		} catch (final ESException e) {
			final ESException failure = preferOtherThread(guard, e);
			rollBack(project, recorder, guard, localOperations, failure);
			throw failure;
		} finally {
			applyingChanges = false;
			afterIncomingChanges.clear();
			foreignChangeGuard = null;
			project.removeIdEObjectCollectionChangeObserver(guard);
			recorder.dispose();
		}
	}

	/**
	 * A change made by another thread explains any failure that follows it (a broken operation, a checksum
	 * error), so it is reported in place of that failure, which is kept as a suppressed exception.
	 */
	private static ESException preferOtherThread(ForeignChangeGuard guard, ESException failure) {
		final ESException otherThread = guard.firstFromOtherThreadAsException();
		if (otherThread == null || otherThread == failure
			|| failure instanceof ESForeignChangeException
				&& ((ESForeignChangeException) failure).getChangedBy() != null
				&& ((ESForeignChangeException) failure).getChangedBy().startsWith("thread ")) { //$NON-NLS-1$
			return failure;
		}
		otherThread.addSuppressed(failure);
		return otherThread;
	}

	/**
	 * After incoming changes, cuts the undo history through the newest command whose undo is no longer safe: one
	 * that touched an element the incoming changes involve, or an element the update took back and created again
	 * (it comes back as a new object), or that holds an object which is no longer the live one.
	 */
	private void checkUndoHistory(List<AbstractChangePackage> incomingChangePackages,
		List<AbstractOperation> localOperations) {
		if (!Configuration.getClientBehavior().isKeepUndoAcrossSync() || incomingChangePackages.isEmpty()) {
			return;
		}
		final Set<String> changedIds = new LinkedHashSet<String>();
		for (final AbstractChangePackage changePackage : incomingChangePackages) {
			final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
			try {
				UndoHistory.collectInvolvedIds(operations.iterable(), changedIds);
			} finally {
				operations.close();
			}
		}
		if (changedIds.isEmpty()) {
			return;
		}
		UndoHistory.collectCreatedOrDeletedIds(localOperations, changedIds);
		final ESWorkspaceProviderImpl provider = getWorkspaceProvider();
		final CommandStack stack = provider.getEditingDomain().getCommandStack();
		final Command stale = UndoHistory.findStale(stack, this, changedIds);
		if (stale == null) {
			return;
		}
		final int removed = ((UndoHistory.EditableHistory) stack).truncateThrough(stale);
		if (removed > 0) {
			ESWorkspaceProviderImpl.getObserverBus().notify(ESUndoHistoryObserver.class)
				.undoHistoryTruncated(toAPI(), removed);
		}
	}

	/**
	 * Whether an update or merge is applying operations to this project space. While it is, a change
	 * made by other code, for example a listener reacting to a notification, is neither recorded nor
	 * sent; use {@link #runAfterIncomingChanges(Runnable)} for such work.
	 *
	 * @return {@code true} while operations are applied
	 */
	public boolean isApplyingChanges() {
		return applyingChanges;
	}

	/**
	 * Runs the given work once incoming changes have been applied and local changes reapplied, with
	 * change recording on, so the changes it makes become local changes. Outside an update the work runs
	 * at once. The work runs on the updating thread, inside the update's command.
	 *
	 * @param work the work
	 */
	public void runAfterIncomingChanges(Runnable work) {
		if (applyingChanges) {
			afterIncomingChanges.add(work);
		} else {
			work.run();
		}
	}

	/**
	 * Lets the operation-applying loop stop an update in strict mode right after the operation whose
	 * notification led to a foreign change.
	 *
	 * @throws ForeignChangeAbort if the update must stop now
	 */
	void checkForeignChangesAfterOperation() {
		final ForeignChangeGuard guard = foreignChangeGuard;
		if (guard == null) {
			return;
		}
		try {
			guard.check(false);
		} catch (final ESForeignChangeException e) {
			throw new ForeignChangeAbort(e);
		}
	}

	private void runQueuedWork() {
		while (!afterIncomingChanges.isEmpty()) {
			final List<Runnable> work = new ArrayList<Runnable>(afterIncomingChanges);
			afterIncomingChanges.clear();
			for (final Runnable runnable : work) {
				runnable.run();
			}
		}
	}

	private List<AbstractOperation> copyLocalOperations() {
		final List<AbstractOperation> copies = new ArrayList<AbstractOperation>();
		final ESCloseableIterable<AbstractOperation> operations = getLocalChangePackage().operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				copies.add(ModelUtil.clone(operation));
			}
		} finally {
			operations.close();
		}
		return copies;
	}

	/**
	 * Puts the project and the local changes back as they were before the update. Changes made by other
	 * code while restoring are reported as suppressed exceptions of the failure.
	 */
	private void rollBack(Project project, ChangeRecorder recorder, ForeignChangeGuard guard,
		List<AbstractOperation> localOperations, Exception failure) {
		final int seenBefore = guard.getChanges().size();
		stopChangeRecording();
		try {
			final ChangeDescription changes = recorder.endRecording();
			guard.watch(ForeignChangeGuard.Step.ROLLBACK);
			changes.apply();
			guard.watch(null);
			getLocalChangePackage().clear();
			for (final AbstractOperation operation : localOperations) {
				getLocalChangePackage().add(operation);
			}
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			failure.addSuppressed(e);
		} finally {
			guard.watch(null);
			if (operationManager != null) {
				startChangeRecording();
			}
		}
		if (guard.getChanges().size() > seenBefore) {
			failure.addSuppressed(new ESException(MessageFormat.format(
				"Rolling back the update was not exact: {0} other change(s) were made while restoring the project, " //$NON-NLS-1$
					+ "the first by {1}", //$NON-NLS-1$
				guard.getChanges().size() - seenBefore, guard.getChanges().get(seenBefore).getChangedBy())));
		}
		updateDirtyState();
	}

	/**
	 * Records the changes an update makes so that a failed update can be undone exactly. It puts itself
	 * first among each object's adapters, so it sees every change even if a later listener throws and
	 * stops the delivery of that notification.
	 * <p>
	 * One change can send a chain of notifications: moving an element sends one from the element, that
	 * its container changed, then one from the old container, that its list lost the element. A listener
	 * that throws on the first stops the rest of the chain, so the recorder records the whole chain when
	 * its first notification arrives, and skips the others when they arrive.
	 */
	private static final class FirstChangeRecorder extends ChangeRecorder {
		private static final Field NEXT = nextField();
		// notifications recorded ahead of their delivery, by identity
		private final Set<Notification> recordedAhead = Collections
			.newSetFromMap(new IdentityHashMap<Notification, Boolean>());

		FirstChangeRecorder(Project project) {
			super(project);
		}

		private static Field nextField() {
			try {
				final Field field = NotificationImpl.class.getDeclaredField("next"); //$NON-NLS-1$
				field.setAccessible(true);
				return field;
				// BEGIN SUPRESS CATCH EXCEPTION
			} catch (final Exception e) {
				// END SUPRESS CATCH EXCEPTION
				// without it, a throwing listener can still stop the rest of a chain from being recorded
				return null;
			}
		}

		@Override
		public void notifyChanged(Notification notification) {
			if (recordedAhead.remove(notification)) {
				return;
			}
			super.notifyChanged(notification);
			if (NEXT == null || !(notification instanceof NotificationImpl)) {
				return;
			}
			try {
				for (Object next = NEXT.get(notification); next instanceof NotificationImpl; next = NEXT.get(next)) {
					final Notification pending = (Notification) next;
					if (pending.getNotifier() instanceof Notifier
						&& ((Notifier) pending.getNotifier()).eAdapters().contains(this)
						&& recordedAhead.add(pending)) {
						super.notifyChanged(pending);
					}
				}
			} catch (final IllegalAccessException e) {
				// cannot happen: the field was made accessible
			}
		}

		@Override
		public ChangeDescription endRecording() {
			recordedAhead.clear();
			return super.endRecording();
		}

		@Override
		protected void addAdapter(Notifier notifier) {
			super.addAdapter(notifier);
			final EList<Adapter> adapters = notifier.eAdapters();
			final int index = adapters.indexOf(this);
			if (index > 0) {
				adapters.move(0, index);
			}
		}
	}

	/**
	 * Carries a foreign change report out of the operation-applying loop, which may only throw
	 * unchecked exceptions.
	 */
	static final class ForeignChangeAbort extends RuntimeException {
		private static final long serialVersionUID = 1L;

		ForeignChangeAbort(ESForeignChangeException cause) {
			super(cause.getMessage(), cause);
		}

		@Override
		public synchronized ESForeignChangeException getCause() {
			return (ESForeignChangeException) super.getCause();
		}
	}

	/**
	 * Changes the project, which has the incoming changes, into the merged version. The changes this takes are
	 * recorded and become the local changes.
	 */
	private void applyMergedChanges(final ProjectMerge merge) {
		final String unexpected = merge.readTheirs(getProject());
		if (unexpected != null) {
			// a listener or another thread changed the project since the merge was worked out
			reportMergeProblem("The project changed during the update; merging again: {0}", unexpected); //$NON-NLS-1$
		}

		// as in ApplyOperationsRunnable, a failure must not leave a failed command: the update rolls back itself
		final RuntimeException[] failure = new RuntimeException[1];
		executeRunnable(new Runnable() {
			public void run() {
				new EMFStoreCommand() {
					@Override
					protected void doRun() {
						failure[0] = recordMergedChanges(merge);
					}
				}.run(false);
			}
		});
		if (failure[0] != null) {
			throw failure[0];
		}
		final String difference = merge.verify(getProject());
		if (difference != null) {
			// a listener that changes the model in response leads here too; its change is recorded, so go on
			reportMergeProblem("The project differs from the merged version: {0}", difference); //$NON-NLS-1$
		}
	}

	/**
	 * Logs that a merge by property did not go as expected, or throws if {@value #MERGE_VERIFY_PROPERTY} is
	 * {@code fail}.
	 *
	 * @param message the message, with a place for the detail
	 * @param detail the detail
	 */
	public static void reportMergeProblem(String message, String detail) {
		final String text = MessageFormat.format(message, detail);
		if ("fail".equals(System.getProperty(MERGE_VERIFY_PROPERTY))) { //$NON-NLS-1$
			throw new IllegalStateException(text);
		}
		WorkspaceUtil.logWarning(text, null);
	}

	private RuntimeException recordMergedChanges(ProjectMerge merge) {
		RuntimeException failure = null;
		operationManager.commandStarted(null);
		try {
			merge.write(getProject());
			merge.applyAddedOperations(getProject());
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			failure = e;
		}
		try {
			operationManager.commandCompleted(null, true);
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			failure = failure == null ? e : failure;
		}
		final RecordingFailures.RecordingFailure recordingFailure = RecordingFailures.take();
		if (recordingFailure != null) {
			return recordingFailure.rolledBack();
		}
		if (failure != null) {
			return failure;
		}
		final List<AbstractOperation> recorded = copyLocalOperations();
		final List<AbstractOperation> regrouped = merge.regroup(recorded);
		if (regrouped != recorded) {
			final AbstractChangePackage changePackage = ChangePackageUtil.createChangePackage(
				Configuration.getClientBehavior().useInMemoryChangePackage());
			changePackage.addAll(regrouped);
			changePackage.attachToProjectSpace(this);
		}
		return null;
	}

	private void reapplyLocalChanges(AbstractChangePackage myChangePackage) {
		final ESCloseableIterable<AbstractOperation> operations = myChangePackage.operations();
		try {
			if (Configuration.getClientBehavior().isRerecordingActivated()) {
				applyOperationsWithRerecording(operations.iterable());
			} else {
				applyOperations(operations.iterable(), true);
			}
		} finally {
			operations.close();
		}
	}

	private void runChecksumTests(PrimaryVersionSpec baseSpec, IProgressMonitor progressMonitor)
		throws ESException {

		progressMonitor.subTask(Messages.ProjectSpaceBase_Computing_Checksum);

		if (!performChecksumCheck(baseSpec, getProject())) {
			progressMonitor.subTask(Messages.ProjectSpaceBase_Activate_ChecksumErrorHandler_Invalid_Chekcum);
			final boolean errorHandled = Configuration.getClientBehavior()
				.getChecksumErrorHandler()
				.execute(toAPI(), baseSpec.toAPI(), progressMonitor);

			if (!errorHandled) {
				// applyChanges rolls back the project and the local changes
				throw new ESException(Messages.ProjectSpaceBase_Update_Cancelled_Invalid_Checksum);
			}
		}
	}

	// FIXME: rename
	private void applyChangePackage(Iterable<AbstractOperation> operations, boolean addOperations) {
		applyOperations(operations, addOperations);
	}

	private void applyChangePackages(Iterable<AbstractChangePackage> changePackages, boolean addOperations) {
		for (final AbstractChangePackage changePackage : changePackages) {
			final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
			try {
				applyChangePackage(operations.iterable(), addOperations);
			} finally {
				operations.close();
			}
		}
	}

	private boolean performChecksumCheck(PrimaryVersionSpec baseVersion, Project project) {

		if (Configuration.getClientBehavior().isChecksumCheckActive()) {
			final long expectedChecksum = baseVersion.getProjectStateChecksum();
			try {
				final long computedChecksum = ModelUtil.computeChecksum(project, getChecksumTimeZone());
				return expectedChecksum == computedChecksum;
			} catch (final SerializationException e) {
				WorkspaceUtil.logWarning(Messages.ProjectSpaceBase_Cannot_Compute_Checksum, e);
			}
		}

		return true;
	}

	/**
	 * Applies a list of operations to the project. The change tracking will be
	 * stopped meanwhile.
	 *
	 *
	 * @param operations
	 *            the list of operations to be applied upon the project space
	 * @param addOperations
	 *            whether the operations should be saved in project space
	 *
	 */
	public void applyOperations(Iterable<AbstractOperation> operations, boolean addOperations) {
		executeRunnable(new ApplyOperationsRunnable(this, operations, addOperations));
	}

	/**
	 * Applies a list of operations to the project. The change tracking will be
	 * stopped meanwhile.
	 *
	 *
	 * @param operations
	 *            the list of operations to be applied upon the project space
	 *
	 */
	/**
	 * Puts the client's own operations back on top of the project and keeps them as local operations, even if a
	 * listener fails while one is applied. See {@link ApplyOperationsRunnable#keepOnFailure()}.
	 *
	 * @param operations the operations
	 * @return the first failure while applying, or {@code null}
	 */
	public RuntimeException reapplyLocalOperations(Iterable<AbstractOperation> operations) {
		final ApplyOperationsRunnable runnable = new ApplyOperationsRunnable(this, operations, true).keepOnFailure();
		executeRunnable(runnable);
		return runnable.getKeptFailure();
	}

	public void applyOperationsWithRerecording(Iterable<AbstractOperation> operations) {
		executeRunnable(new ApplyOperationsAndRecordRunnable(this, operations));
	}

	/**
	 * Executes a given {@link Runnable} in the context of this {@link ProjectSpace}.<br>
	 * The {@link Runnable} usually modifies the Project contained in the {@link ProjectSpace}.
	 *
	 * @param runnable
	 *            the {@link Runnable} to be executed in the context of this {@link ProjectSpace}
	 */
	public void executeRunnable(Runnable runnable) {
		getRunnableContext().executeRunnable(runnable);
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#beginCompositeOperation()
	 */
	public CompositeOperationHandle beginCompositeOperation() {
		return operationManager.beginCompositeOperation();
	}

	/**
	 * Removes the elements that are marked as cutted from the project.
	 */
	public void cleanCutElements() {
		final List<EObject> cutElements = new ArrayList<EObject>(getProject().getCutElements());
		for (final EObject cutElement : cutElements) {
			getProject().deleteModelElement(cutElement);
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#commit(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public PrimaryVersionSpec commit(IProgressMonitor monitor) throws ESException {
		return new CommitController(this, null, null, monitor).execute();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#commit(java.lang.String,
	 *      org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback, org.eclipse.core.runtime.IProgressMonitor)
	 */
	public PrimaryVersionSpec commit(String logMessage, ESCommitCallback callback, IProgressMonitor monitor)
		throws ESException {
		return new CommitController(this, logMessage, callback, monitor).execute();
	}

	/**
	 * {@inheritDoc}
	 */
	public PrimaryVersionSpec commitToBranch(BranchVersionSpec branch, String logMessage,
		ESCommitCallback callback,
		IProgressMonitor monitor) throws ESException {
		return new CommitController(this, branch, logMessage, callback, monitor).execute();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#exportLocalChanges(java.io.File,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void exportLocalChanges(File file, IProgressMonitor progressMonitor) throws IOException {
		new ExportChangesController(this).execute(file, progressMonitor);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#exportLocalChanges(java.io.File)
	 */
	public void exportLocalChanges(File file) throws IOException {
		new ExportChangesController(this).execute(file, new NullProgressMonitor());
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#exportProject(java.io.File,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void exportProject(File file, IProgressMonitor progressMonitor) throws IOException {
		new ExportProjectController(this).execute(file, progressMonitor);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#exportProject(java.io.File)
	 */
	public void exportProject(File file) throws IOException {
		new ExportProjectController(this).execute(file, new NullProgressMonitor());
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#getChanges(org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec,
	 *      org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec)
	 */
	public List<AbstractChangePackage> getChanges(VersionSpec sourceVersion, VersionSpec targetVersion)
		throws InvalidVersionSpecException, ESException {
		// TODO: is this a server call?
		final ConnectionManager connectionManager = getWorkspaceProvider().getConnectionManager();
		final List<AbstractChangePackage> changes = connectionManager.getChanges(getUsersession().getSessionId(),
			getProjectId(),
			sourceVersion, targetVersion);
		return changes;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#getFile(org.eclipse.emf.emfstore.internal.server.model.FileIdentifier)
	 */
	public FileDownloadStatus getFile(FileIdentifier fileIdentifier) throws FileTransferException {
		return fileTransferManager.getFile(fileIdentifier, false);
	}

	/**
	 * Returns the files that are attached to this project.
	 *
	 * @return the attachments
	 */
	public ESAttachments getAttachments() {
		return new AttachmentsImpl(this, fileTransferManager);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#getFileInfo(org.eclipse.emf.emfstore.internal.server.model.FileIdentifier)
	 */
	public FileInformation getFileInfo(FileIdentifier fileIdentifier) {
		return fileTransferManager.getFileInfo(fileIdentifier);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#getLocalChangePackage(boolean)
	 */
	public AbstractChangePackage getLocalChangePackage(boolean canonize) {
		final AbstractChangePackage changePackage = ChangePackageUtil.createChangePackage(
			Configuration.getClientBehavior().useInMemoryChangePackage());

		// copy operations from ProjectSpace
		final ESCloseableIterable<AbstractOperation> operations = getLocalChangePackage().operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				final AbstractOperation clonedOperation = ModelUtil.clone(operation);
				changePackage.add(clonedOperation);
			}
		} finally {
			operations.close();
		}
		final LogMessage logMessage = VersioningFactory.eINSTANCE.createLogMessage();
		if (getUsersession() != null) {
			logMessage.setAuthor(getUsersession().getUsername());
		} else {
			logMessage.setAuthor(Messages.ProjectSpaceBase_Unknown_Author);
		}
		logMessage.setClientDate(new Date());
		changePackage.setLogMessage(logMessage);
		return changePackage;
	}

	/**
	 * Get the current notification recorder.
	 *
	 * @return the recorder
	 */
	public NotificationRecorder getNotificationRecorder() {
		return operationManager.getNotificationRecorder();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#getOperationManager()
	 */
	public OperationManager getOperationManager() {
		return operationManager;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#getProjectInfo()
	 */
	public ProjectInfo getProjectInfo() {
		final ProjectInfo projectInfo = org.eclipse.emf.emfstore.internal.server.model.ModelFactory.eINSTANCE
			.createProjectInfo();
		projectInfo.setProjectId(ModelUtil.clone(getProjectId()));
		projectInfo.setName(getProjectName());
		projectInfo.setDescription(getProjectDescription());
		projectInfo.setVersion(ModelUtil.clone(getBaseVersion()));
		return projectInfo;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#getPropertyManager()
	 */
	public PropertyManager getPropertyManager() {
		if (propertyManager == null) {
			propertyManager = new PropertyManager(this);
		}

		return propertyManager;
	}

	/**
	 * getter for a string argument - see {@link #setProperty(OrgUnitProperty)}.
	 */
	private OrgUnitProperty getProperty(String name) throws PropertyNotFoundException {
		// sanity checks
		if (getUsersession() != null && getUsersession().getACUser() != null) {
			final OrgUnitProperty orgUnitProperty = propertyMap.get(name);
			if (orgUnitProperty != null) {
				return orgUnitProperty;
			}
		}
		throw new PropertyNotFoundException(MessageFormat.format(
			Messages.ProjectSpaceBase_Property_Not_Found, name));
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#importLocalChanges(java.lang.String)
	 */
	public void importLocalChanges(String fileName) throws IOException {

		final ResourceSetImpl resourceSet = new ResourceSetImpl();
		FeatureMapResource.register(resourceSet);
		final Resource resource = resourceSet.getResource(URI.createFileURI(fileName), true);
		final EList<EObject> directContents = resource.getContents();
		// sanity check

		if (directContents.size() != 1 && !(directContents.get(0) instanceof ChangePackage)) {
			throw new IOException(Messages.ProjectSpaceBase_Corrupt_File);
		}

		final AbstractChangePackage changePackage = (AbstractChangePackage) directContents.get(0);

		if (!initCompleted) {
			init();
		}

		final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
		try {
			applyOperations(operations.iterable(), true);
		} finally {
			operations.close();
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#init()
	 */
	public void init() {
		initCrossReferenceAdapter();

		final ESCommandStack commandStack = (ESCommandStack) getWorkspaceProvider().getEditingDomain()
			.getCommandStack();

		fileTransferManager = new FileTransferManager(this);
		operationManager = new OperationManager(this);

		// initialization order is important!

		initPropertyMap();

		final URI localChangePackageUri = ESClientURIUtil.createOperationsURI(this, getProfile());
		final AbstractChangePackage localChangePackage = getLocalChangePackage();

		if (localChangePackage == null) {
			setChangePackage(createChangePackage(localChangePackageUri, true));
		} else if (localChangePackage.eIsProxy()) {
			setChangePackage(createChangePackage(localChangePackageUri, false));
		} else {
			// the kind that was saved, which can differ from the one the client is now configured to use
			if (localChangePackage instanceof FileBasedChangePackage) {
				final FileBasedChangePackage changePackage = (FileBasedChangePackage) localChangePackage;
				if (changePackage.eResource() == eResource()) {
					migrateFileBasedChangePackageIntoDedicatedResource(localChangePackageUri, changePackage);
				} else {
					useOwnOperationsFile(changePackage, localChangePackageUri);
					// TODO: move to FileBasedChangePackage
					try {
						FileUtils.copyFile(
							new File(changePackage.getFilePath()),
							new File(changePackage.getTempFilePath()));
					} catch (final IOException ex) {
						WorkspaceUtil.logException(ex.getMessage(), ex);
					}
				}
			}
		}

		initResourcePersister();
		// TODO: use ObserverBug to register observers
		commandStack.addCommandStackObserver(resourcePersister);
		commandStack.addCommandStackObserver(operationManager);

		getProject().addIdEObjectCollectionChangeObserver(operationManager);
		getProject().addIdEObjectCollectionChangeObserver(resourcePersister);

		if (getProject() instanceof ProjectImpl) {
			((ProjectImpl) getProject()).setUndetachable(operationManager);
			((ProjectImpl) getProject()).setUndetachable(resourcePersister);
		}

		initCompleted = true;

		startChangeRecording();
		cleanCutElements();
	}

	/*
	 * The path of the operations is saved as an absolute path. In a workspace that was copied, moved or restored it still
	 * names the file of the original workspace, whose changes this one must neither show nor overwrite.
	 */
	private void useOwnOperationsFile(FileBasedChangePackage changePackage, URI localChangePackageUri) {
		final String ownPath = getResourceSet().getURIConverter().normalize(localChangePackageUri).toFileString()
			+ FileBasedChangePackageImpl.FILE_OP_INDEX;
		if (!ownPath.equals(changePackage.getFilePath()) && new File(ownPath).exists()) {
			changePackage.setFilePath(ownPath);
		}
	}

	private AbstractChangePackage createChangePackage(URI localChangePackageUri, boolean initialize) {

		AbstractChangePackage localChangePackage;

		if (Configuration.getClientBehavior().useInMemoryChangePackage()) {
			localChangePackage = VersioningFactory.eINSTANCE.createChangePackage();
			final Resource resource = getResourceSet().createResource(localChangePackageUri);
			resource.getContents().add(localChangePackage);
		} else {
			final URI normalizedUri = getResourceSet().getURIConverter().normalize(localChangePackageUri);
			final String filePath = normalizedUri.toFileString();
			localChangePackage = VersioningFactory.eINSTANCE.createFileBasedChangePackage();

			if (initialize) {
				((FileBasedChangePackage) localChangePackage)
					.initialize(filePath + FileBasedChangePackageImpl.FILE_OP_INDEX);
			} else {
				((FileBasedChangePackage) localChangePackage).setFilePath(
					filePath + FileBasedChangePackageImpl.FILE_OP_INDEX);
			}

			final Resource resource = getResourceSet().createResource(localChangePackageUri);
			resource.getContents().add(localChangePackage);
			try {
				resource.save(ModelUtil.getResourceSaveOptions());
			} catch (final IOException ex) {
				WorkspaceUtil.logException(ex.getMessage(), ex);
			}
		}

		return localChangePackage;
	}

	private void migrateFileBasedChangePackageIntoDedicatedResource(final URI localChangePackageUri,
		final FileBasedChangePackage changePackage) {

		final URI normalizedUri = getResourceSet().getURIConverter().normalize(localChangePackageUri);
		final String filePath = normalizedUri.toFileString();

		final String tempPath = changePackage.getTempFilePath();
		final String path = changePackage.getFilePath();

		RunESCommand.run(new ESVoidCallable() {
			@Override
			public void run() {
				changePackage.setFilePath(filePath + ".1"); //$NON-NLS-1$
			}
		});

		if (path != null) {
			// temp file depends on path
			try {
				FileUtils.moveFile(new File(tempPath), new File(changePackage.getTempFilePath()));
				FileUtils.moveFile(new File(path), new File(changePackage.getFilePath()));
			} catch (final IOException ex) {
				WorkspaceUtil.logException(ex.getMessage(), ex);
			}
		}

		Resource resource = getResourceSet().getResource(localChangePackageUri, true);
		if (resource == null) {
			resource = getResourceSet().createResource(localChangePackageUri);
		}

		final Resource r = resource;
		// move change package into its own resource
		RunESCommand.run(new ESVoidCallable() {
			@Override
			public void run() {
				r.getContents().add(changePackage);
				setChangePackage(changePackage);
			}
		});
		try {
			eResource().save(ModelUtil.getResourceSaveOptions());
			resource.save(ModelUtil.getResourceSaveOptions());
		} catch (final IOException ex) {
			WorkspaceUtil.logException(ex.getMessage(), ex);
		}
	}

	@SuppressWarnings("unchecked")
	private void initPropertyMap() {
		// TODO: deprecated, OrgUnitPropertiy will be removed soon
		if (getUsersession() != null) {
			ESWorkspaceProviderImpl.getObserverBus().register(this, ESLoginObserver.class);
			final ACUser acUser = getUsersession().getACUser();
			if (acUser != null) {
				for (final OrgUnitProperty p : acUser.getProperties()) {
					if (p.getProject() != null && p.getProject().equals(getProjectId())) {
						propertyMap.put(p.getName(), p);
					}
				}
			}
		}
	}

	private void initCrossReferenceAdapter() {

		// default; the system property, if set, overrides it as the extension point does
		boolean useCrossReferenceAdapter = Boolean.parseBoolean(
			System.getProperty(INVERSE_CROSS_REFERENCE_CACHE_PROPERTY, Boolean.TRUE.toString()));

		for (final ESExtensionElement element : new ESExtensionPoint(
			"org.eclipse.emf.emfstore.client.inverseCrossReferenceCache") //$NON-NLS-1$
				.getExtensionElements()) {
			useCrossReferenceAdapter &= element.getBoolean("activated"); //$NON-NLS-1$
		}

		if (useCrossReferenceAdapter) {
			crossReferenceAdapter = new ECrossReferenceAdapter() {
				@Override
				protected boolean isIncluded(EReference reference) {
					// a reference kept in a feature map is derived from it, but nothing else leads to its target
					return super.isIncluded(reference)
						|| reference.getEOpposite() == null && FeatureMaps.getStore(reference) != null;
				}
			};
			getProject().eAdapters().add(crossReferenceAdapter);
		}
	}

	private void initResourcePersister() {

		resourcePersister = new ResourcePersister(toAPI());

		if (!isTransient) {
			resourcePersister.addResource(eResource());
			resourcePersister.addResource(getLocalChangePackage().eResource());
			resourcePersister.addResource(getProject().eResource());
			resourcePersister.addDirtyStateChangeLister(new ESLocalProjectSaveStateNotifier(toAPI()));
			ESWorkspaceProviderImpl.getObserverBus().register(resourcePersister);
		}
	}

	/**
	 * Returns the file transfer manager.
	 *
	 * @return the file transfer manager
	 */
	public FileTransferManager getFileTransferManager() {
		return fileTransferManager;
	}

	/**
	 * Returns the lock that lets one sync of this project space run at a time.
	 *
	 * @return the lock
	 */
	public ReentrantLock getSyncLock() {
		return syncLock;
	}

	/**
	 * Returns the workspace this project space belongs to: the one that owns its resource set, or else the calling
	 * thread's workspace.
	 *
	 * @return the workspace
	 */
	public ESWorkspaceProviderImpl getWorkspaceProvider() {
		ESWorkspaceProviderImpl owner = ESWorkspaceProviderImpl.ownerOf(resourceSet);
		if (owner == null) {
			owner = ESWorkspaceProviderImpl.ownerOf(this);
		}
		return owner != null ? owner : ESWorkspaceProviderImpl.getInstance();
	}

	private String getProfile() {
		final ESWorkspaceProviderImpl owner = ESWorkspaceProviderImpl.ownerOf(resourceSet);
		return owner != null ? owner.getProfile() : ESWorkspaceProviderImpl.profileOf(this);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#initResources(org.eclipse.emf.ecore.resource.ResourceSet)
	 */
	public void initResources(ResourceSet resourceSet) {
		this.resourceSet = resourceSet;
		initCompleted = true;

		final URI projectSpaceURI = ESClientURIUtil.createProjectSpaceURI(this, getProfile());
		final URI operationsURI = ESClientURIUtil.createOperationsURI(this, getProfile());
		final URI projectURI = ESClientURIUtil.createProjectURI(this, getProfile());

		setResourceCount(0);

		final List<Resource> resources = new ArrayList<Resource>();
		final Resource resource = resourceSet.createResource(projectURI);
		// if resource splitting fails, we need a reference to the old resource
		resource.getContents().add(getProject());
		resources.add(resource);
		setResourceCount(getResourceCount() + 1);

		final Set<EObject> modelElements = getProject().getAllModelElements();
		if (!((IdEObjectCollectionImpl) getProject()).shareIdsWith(resource)) {
			for (final EObject modelElement : modelElements) {
				((XMIResource) resource).setID(modelElement, getProject().getModelElementId(modelElement).getId());
			}
		}

		final Resource localChangePackageResource = resourceSet.createResource(operationsURI);

		// TODO: LCP
		resources.add(localChangePackageResource);

		final Resource projectSpaceResource = resourceSet.createResource(projectSpaceURI);
		projectSpaceResource.getContents().add(this);
		resources.add(projectSpaceResource);

		// save all resources that have been created
		final AtomicFileGroup group = beginSave();
		try {
			for (final Resource currentResource : resources) {
				try {
					ModelUtil.saveResource(currentResource, WorkspaceUtil.getResourceLogger());
				} catch (final IOException e) {
					AtomicFileGroup.fail();
					WorkspaceUtil.logException(Messages.ProjectSpaceBase_Resource_Init_Failed, e);
				}
			}
			commitSave(group);
		} finally {
			group.close();
		}

		init();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#delete(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void delete(IProgressMonitor monitor) throws IOException {

		ESWorkspaceProviderImpl.getObserverBus().notify(DeleteProjectSpaceObserver.class).projectSpaceDeleted(this);

		// delete project to notify listeners
		getProject().delete();

		deleteUpgradeBackup();
		deleteChecksumTimeZone();

		// remove resources from resource set and delete them
		deleteResource(getProject().eResource());
		deleteResource(eResource());

		if (FileBasedChangePackage.class.isInstance(getLocalChangePackage())) {
			FileBasedChangePackageImpl.class.cast(getLocalChangePackage()).delete();
		} else {
			// LCP - no change package in memory anymore, hence no resource available
			final URI localChangePackageUri = ESClientURIUtil.createOperationsURI(this, getProfile());
			final URI normalizedUri = getResourceSet().getURIConverter().normalize(localChangePackageUri);
			final String fileString = normalizedUri.toFileString();
			final File operationsFile = new File(fileString);

			operationsFile.delete();

			boolean isDeleted = !operationsFile.exists();
			int retries = 0;
			while (!isDeleted && retries < 3) {
				operationsFile.delete();
				isDeleted = !operationsFile.exists();
				retries++;
			}
		}

		// TODO: remove project space from workspace, this is not the case if delete
		// is performed via Workspace#deleteProjectSpace
		getWorkspaceProvider().getInternalWorkspace().getProjectSpaces().remove(this);

		dispose();
	}

	private void deleteUpgradeBackup() throws IOException {
		final File folder = getFolder();
		if (folder != null) {
			WorkspaceMigrator.deleteBackup(folder);
		}
	}

	private void deleteChecksumTimeZone() throws IOException {
		final File folder = getFolder();
		if (folder != null) {
			Files.deleteIfExists(folder.toPath().resolve(ChecksumTimeZone.FILE));
		}
	}

	/* The folder with this project space's files, or null if it has none. */
	private File getFolder() {
		final Resource resource = eResource();
		if (isTransient || resource == null || resource.getURI() == null || resource.getResourceSet() == null) {
			return null;
		}
		final URI uri = resource.getResourceSet().getURIConverter().normalize(resource.getURI());
		return uri.isFile() ? new File(uri.toFileString()).getAbsoluteFile().getParentFile() : null;
	}

	/**
	 * Returns the time zone in which the server of this project writes dates to compute checksums.
	 *
	 * @return the time zone, or <code>null</code> if it isn't known, which means that of this computer
	 */
	public TimeZone getChecksumTimeZone() {
		final TimeZone told = toldChecksumTimeZone();
		if (told != null) {
			return told;
		}
		final File folder = getFolder();
		return folder == null ? null : ChecksumTimeZone.read(folder.toPath());
	}

	private TimeZone toldChecksumTimeZone() {
		return getUsersession() == null ? null : ServerTimeZones.get(getUsersession().getServerInfo());
	}

	/* An upgrade of this copy may run before the server can be asked again. */
	private void saveChecksumTimeZone() {
		final TimeZone zone = toldChecksumTimeZone();
		if (zone == null || zone.equals(savedChecksumTimeZone)) {
			return;
		}
		final File folder = getFolder();
		if (folder != null && folder.isDirectory()) {
			try {
				ChecksumTimeZone.write(folder.toPath(), zone);
				savedChecksumTimeZone = zone;
			} catch (final IOException ex) {
				// the next save tries again
				WorkspaceUtil.logException("The time zone of the server's checksums could not be saved", ex); //$NON-NLS-1$
			}
		}
	}

	private void deleteResource(Resource resource) throws IOException {
		if (resource != null) {
			resource.delete(null);
		}
	}

	/**
	 * @return whether an index makes {@link #findInverseCrossReferences(EObject)} fast; without one it searches the
	 *         whole project
	 */
	public boolean hasInverseCrossReferenceCache() {
		return crossReferenceAdapter != null;
	}

	/**
	 * Returns the {@link ECrossReferenceAdapter}, if available.
	 *
	 * @param modelElement
	 *            the model element for which to find inverse cross references
	 *
	 * @return the {@link ECrossReferenceAdapter}
	 */
	public Collection<Setting> findInverseCrossReferences(EObject modelElement) {
		if (crossReferenceAdapter != null) {
			return crossReferenceAdapter.getInverseReferences(modelElement);
		}

		return UsageCrossReferencer.find(modelElement, resourceSet);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#getResourceSet()
	 */
	public ResourceSet getResourceSet() {
		return resourceSet;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#setResourceSet(org.eclipse.emf.ecore.resource.ResourceSet)
	 */
	public void setResourceSet(ResourceSet resourceSet) {
		this.resourceSet = resourceSet;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#isTransient()
	 */
	public boolean isTransient() {
		return isTransient;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#isUpdated()
	 */
	public boolean isUpdated() throws ESException {
		final PrimaryVersionSpec headVersion = resolveVersionSpec(Versions.createHEAD(getBaseVersion()),
			new NullProgressMonitor());
		return getBaseVersion().equals(headVersion);
	}

	/**
	 * {@inheritDoc}
	 */
	public void loginCompleted(ESUsersession session) {
		// TODO Implement possibility in observerbus to register only for
		// certain notifier
		if (getUsersession() == null || !getUsersession().toAPI().equals(session)) {
			return;
		}
		try {
			transmitProperties();
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			WorkspaceUtil.logException(Messages.ProjectSpaceBase_Transmit_Properties_Failed, e);
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#makeTransient()
	 */
	public void makeTransient() {
		if (initCompleted) {
			throw new IllegalAccessError(Messages.ProjectSpaceBase_Make_Transient_Error);
		}
		isTransient = true;
	}

	/**
	 * {@inheritDoc}
	 */
	public void mergeBranch(final PrimaryVersionSpec branchSpec, final ConflictResolver conflictResolver,
		final IProgressMonitor monitor)
		throws ESException {

		if (branchSpec == null || conflictResolver == null) {
			throw new IllegalArgumentException(Messages.ProjectSpaceBase_Arguments_Must_Not_Be_Null);
		}

		if (Versions.isSameBranch(getBaseVersion(), branchSpec)) {
			throw new InvalidVersionSpecException(Messages.ProjectSpaceBase_Cannot_Merge_Branch_With_Itself);
		}

		final PrimaryVersionSpec commonAncestor = new ServerCall<PrimaryVersionSpec>(this) {
			@Override
			protected PrimaryVersionSpec run() throws ESException {
				return resolveVersionSpec(Versions.createANCESTOR(getBaseVersion(),
					branchSpec), monitor);
			}
		}.execute();

		final List<AbstractChangePackage> baseChanges = getChanges(commonAncestor, getBaseVersion());
		final List<AbstractChangePackage> branchChanges = getChanges(commonAncestor, branchSpec);

		final ChangeConflictSet conflictSet = new ConflictDetector().calculateConflicts(branchChanges,
			baseChanges, getProject());
		conflictSet.setRemoteState(
			ProjectStates.remote(getProject(), getLocalChangePackage(), Collections.<AbstractChangePackage> emptyList()));

		if (conflictResolver.resolveConflicts(getProject(), conflictSet)) {
			final AbstractChangePackage copyOfResolvedConflicts = mergeResolvedConflicts(conflictSet, branchChanges,
				baseChanges);
			RunESCommand.WithException.run(ESException.class, new Callable<Void>() {
				public Void call() throws Exception {
					applyChanges(getBaseVersion(), baseChanges, copyOfResolvedConflicts, monitor, false);
					setMergedVersion(ModelUtil.clone(branchSpec));
					return null;
				}
			});
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#mergeResolvedConflicts(org.eclipse.emf.emfstore.internal.server.conflictDetection.ChangeConflictSet,
	 *      java.util.List, java.util.List)
	 */
	public AbstractChangePackage mergeResolvedConflicts(ChangeConflictSet conflictSet,
		List<AbstractChangePackage> myChangePackages, List<AbstractChangePackage> theirChangePackages)
		throws ChangeConflictException {

		final Set<AbstractOperation> accceptedMineSet = new LinkedHashSet<AbstractOperation>();
		final Set<AbstractOperation> rejectedTheirsSet = new LinkedHashSet<AbstractOperation>();

		for (final ConflictBucket conflict : conflictSet.getConflictBuckets()) {
			if (!conflict.isResolved()) {
				throw new ChangeConflictException(
					Messages.ProjectSpaceBase_Conflict_During_Update_No_Resolution,
					conflictSet);
			}
			accceptedMineSet.addAll(conflict.getAcceptedLocalOperations());
			rejectedTheirsSet.addAll(conflict.getRejectedRemoteOperations());
		}

		final List<AbstractOperation> acceptedMineList = new LinkedList<AbstractOperation>();
		for (final AbstractChangePackage locChangePackage : myChangePackages) {
			final ESCloseableIterable<AbstractOperation> operations = locChangePackage.operations();
			try {
				for (final AbstractOperation myOperation : operations.iterable()) {
					final Set<AbstractOperation> notInvolvedInConflict = conflictSet.getNotInvolvedInConflict();
					final List<AbstractOperation> ops = new ArrayList<AbstractOperation>(notInvolvedInConflict);

					if (containsOp(ops, myOperation)) {
						acceptedMineList.add(myOperation);
					} else if (containsOp(accceptedMineSet, myOperation)) {
						acceptedMineList.add(myOperation);
					}
					final Iterator<AbstractOperation> iterator = accceptedMineSet.iterator();
					while (iterator.hasNext()) {
						final AbstractOperation operation = iterator.next();
						if (operation.getIdentifier().equals(myOperation.getIdentifier())) {
							iterator.remove();
							break;
						}
					}

				}
			} finally {
				operations.close();
			}
		}
		// add all remaining operations in acceptedMineSet (they have been generated during merge)
		acceptedMineList.addAll(accceptedMineSet);

		final List<AbstractOperation> theirOperations = flatten(theirChangePackages);
		List<AbstractOperation> mergeResult = mergeResult(theirOperations, rejectedTheirsSet, acceptedMineList);
		if (!rejectedTheirsSet.isEmpty()) {
			// Moving rejected incoming changes back can close a containment cycle with incoming moves that were
			// accepted. The resolver chose the local side here, so those moves are rejected too.
			final List<AbstractOperation> localOperations = flatten(myChangePackages);
			boolean grew = true;
			while (grew) {
				grew = false;
				for (final ContainmentCycles.Cycle cycle : ContainmentCycles.find(localOperations, theirOperations,
					mergeResult, conflictSet.getIdToEObjectMapping())) {
					for (final AbstractOperation theirOperation : cycle.getTheirOperations()) {
						if (!containsOp(rejectedTheirsSet, theirOperation)) {
							rejectedTheirsSet.add(theirOperation);
							grew = true;
						}
					}
				}
				if (grew) {
					WorkspaceUtil.log(Messages.ProjectSpaceBase_Containment_Cycle_Rejected, IStatus.WARNING);
					mergeResult = mergeResult(theirOperations, rejectedTheirsSet, acceptedMineList);
				}
			}
		}
		final AbstractChangePackage result = ChangePackageUtil.createChangePackage(
			Configuration.getClientBehavior().useInMemoryChangePackage());

		// dup op in mergeResult
		result.addAll(mergeResult);

		return result;
	}

	/** The reversed rejected incoming operations, newest first, then the accepted local ones. */
	private static List<AbstractOperation> mergeResult(List<AbstractOperation> theirOperations,
		Set<AbstractOperation> rejectedTheirsSet, List<AbstractOperation> acceptedMineList) {
		final List<AbstractOperation> mergeResult = new ArrayList<AbstractOperation>();
		for (final AbstractOperation theirOperation : theirOperations) {
			if (containsOp(rejectedTheirsSet, theirOperation)) {
				mergeResult.add(0, theirOperation.reverse());
			}
		}
		mergeResult.addAll(acceptedMineList);
		return mergeResult;
	}

	private static List<AbstractOperation> flatten(List<AbstractChangePackage> changePackages) {
		final List<AbstractOperation> result = new ArrayList<AbstractOperation>();
		for (final AbstractChangePackage changePackage : changePackages) {
			final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
			try {
				for (final AbstractOperation operation : operations.iterable()) {
					result.add(operation);
				}
			} finally {
				operations.close();
			}
		}
		return result;
	}

	// TODO LCP: do we elsewhere compare operations?
	private static boolean containsOp(Collection<AbstractOperation> ops, AbstractOperation op) {
		for (final AbstractOperation abstractOperation : ops) {
			if (OperationUtil.isCreateDelete(abstractOperation) &&
				OperationUtil.isCreateDelete(op)) {

				final CreateDeleteOperation createDeleteOperation = CreateDeleteOperation.class.cast(abstractOperation);
				final CreateDeleteOperation otherCreateDeleteOperation = CreateDeleteOperation.class.cast(op);

				if (createDeleteOperation.getOperationId().equals(otherCreateDeleteOperation.getOperationId())
					&& createDeleteOperation.getModelElementId()
						.equals(otherCreateDeleteOperation.getModelElementId())) {
					return true;
				}

			} else if (abstractOperation.getOperationId().equals(op.getOperationId())) {
				return true;
			}
		}

		return false;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#getBranches()
	 */
	public List<BranchInfo> getBranches() throws ESException {
		return new ServerCall<List<BranchInfo>>(this) {
			@Override
			protected List<BranchInfo> run() throws ESException {
				final ConnectionManager cm = getWorkspaceProvider().getConnectionManager();
				return cm.getBranches(getSessionId(), getProjectId());
			}
		}.execute();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#removeTag(org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec,
	 *      org.eclipse.emf.emfstore.internal.server.model.versioning.TagVersionSpec)
	 */
	public void removeTag(PrimaryVersionSpec versionSpec, TagVersionSpec tag) throws ESException {
		final ConnectionManager cm = getWorkspaceProvider().getConnectionManager();
		cm.removeTag(getUsersession().getSessionId(), getProjectId(), versionSpec, tag);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#resolve(org.eclipse.emf.emfstore.internal.server.model.url.ModelElementUrlFragment)
	 */
	public EObject resolve(ModelElementUrlFragment modelElementUrlFragment) throws MEUrlResolutionException {
		final ModelElementId modelElementId = modelElementUrlFragment.getModelElementId();
		final EObject modelElement = getProject().getModelElement(modelElementId);
		if (modelElement == null) {
			throw new MEUrlResolutionException();
		}
		return modelElement;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#resolveVersionSpec(org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public PrimaryVersionSpec resolveVersionSpec(final VersionSpec versionSpec, IProgressMonitor monitor)
		throws InvalidVersionSpecException, ESException {
		return new ServerCall<PrimaryVersionSpec>(this, monitor) {
			@Override
			protected PrimaryVersionSpec run() throws ESException {
				return getConnectionManager().resolveVersionSpec(
					getSessionId(),
					getProjectId(),
					versionSpec);
			}
		}.execute();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#revert()
	 */
	public void revert() {
		while (!getLocalChangePackage().isEmpty()) {
			undoLastOperation();
		}
		updateDirtyState();
	}

	/**
	 * Saves the project space itself only, no containment children.
	 */
	public void saveProjectSpaceOnly() {
		final AtomicFileGroup group = beginSave();
		try {
			saveResource(eResource());
			commitSave(group);
		} finally {
			group.close();
		}
	}

	/**
	 * Saves the project space.
	 */
	public void save() {
		final AtomicFileGroup group = beginSave();
		try {
			saveProjectSpaceOnly();
			saveChangePackage();
			resourcePersister.saveDirtyResources(true);
			commitSave(group);
		} finally {
			group.close();
		}
	}

	/**
	 * Begins saving this project space's files as one group, so that after a crash the directory holds either all
	 * of the group's new files or none of them. Saves of this project space started before the group is committed
	 * join it.
	 *
	 * @return the group, to commit with {@link #commitSave(AtomicFileGroup)} and then close
	 */
	public AtomicFileGroup beginSave() {
		return AtomicFileGroup.begin(getFolder());
	}

	/**
	 * Commits a group begun with {@link #beginSave()}, logging a failure. After a failure the project space's files
	 * on disk are those of the last save that succeeded.
	 *
	 * @param group the group
	 * @return whether the group's files were written
	 */
	public boolean commitSave(AtomicFileGroup group) {
		try {
			group.commit();
			saveChecksumTimeZone();
			return true;
		} catch (final IOException e) {
			WorkspaceUtil.logException(Messages.ProjectSpaceBase_Error_During_Save
				+ Messages.ProjectSpaceBase_Delete_Project_And_Checkout_Again, e);
			return false;
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#hasUnsavedChanges()
	 */
	public boolean hasUnsavedChanges() {

		if (resourcePersister != null) {
			return resourcePersister.isDirty();
		}

		// in case the project space has not been initialized yet
		return false;
	}

	private void saveChangePackage() {
		try {
			getLocalChangePackage().save();
		} catch (final IOException e) {
			AtomicFileGroup.fail();
			WorkspaceUtil.logException(Messages.ProjectSpaceBase_Error_During_Save
				+ Messages.ProjectSpaceBase_Delete_Project_And_Checkout_Again, e);
		}
	}

	/**
	 * Save the given resource that is part of the project space resource set.
	 *
	 * @param resource
	 *            the resource
	 */
	public void saveResource(Resource resource) {
		try {
			if (resource == null) {
				if (!isTransient) {
					WorkspaceUtil.logException(Messages.ProjectSpaceBase_Resource_Not_Initialized,
						new IllegalProjectSpaceStateException(Messages.ProjectSpaceBase_Resource_Is_Null));
				}
				return;
			}
			ModelUtil.saveResource(resource, WorkspaceUtil.getResourceLogger());
		} catch (final IOException e) {
			AtomicFileGroup.fail();
			WorkspaceUtil.logException(Messages.ProjectSpaceBase_Error_During_Save
				+ Messages.ProjectSpaceBase_Delete_Project_And_Checkout_Again, e);
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#setProperty(org.eclipse.emf.emfstore.internal.server.model.accesscontrol.OrgUnitProperty)
	 */
	public void setProperty(OrgUnitProperty property) {
		// sanity checks
		if (getUsersession() != null && getUsersession().getACUser() != null) {
			try {
				if (property.getProject() == null) {
					property.setProject(ModelUtil.clone(getProjectId()));
				} else if (!property.getProject().equals(getProjectId())) {
					return;
				}
				final OrgUnitProperty prop = getProperty(property.getName());
				prop.setValue(property.getValue());
			} catch (final PropertyNotFoundException e) {
				getUsersession().getACUser().getProperties().add(property);
				propertyMap.put(property.getName(), property);
			}
			// the properties that have been altered are retained in a separate
			// list
			for (final OrgUnitProperty changedProperty : getUsersession().getChangedProperties()) {
				if (changedProperty.getName().equals(property.getName())
					&& changedProperty.getProject().equals(getProjectId())) {
					changedProperty.setValue(property.getValue());
					getWorkspaceProvider().getWorkspace().toInternalAPI().save();
					return;
				}
			}
			getUsersession().getChangedProperties().add(property);
			getWorkspaceProvider().getWorkspace().toInternalAPI().save();
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#shareProject(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public ProjectInfo shareProject(IProgressMonitor monitor) throws ESException {
		return shareProject(null, monitor);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#shareProject(org.eclipse.emf.emfstore.internal.client.model.Usersession,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public ProjectInfo shareProject(Usersession session, IProgressMonitor monitor) throws ESException {
		return new ShareController(this, session, monitor).execute();
	}

	/**
	 * Starts change recording on this workspace, resumes previous recordings if
	 * there are any.
	 */
	public void startChangeRecording() {
		operationManager.startChangeRecording();
		updateDirtyState();
	}

	/**
	 * Stops current recording of changes and adds recorded changes to this
	 * project spaces changes.
	 */
	public void stopChangeRecording() {
		if (operationManager != null) {
			operationManager.stopChangeRecording();
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#transmitProperties()
	 */
	public void transmitProperties() {
		final List<OrgUnitProperty> temp = new ArrayList<OrgUnitProperty>();
		for (final OrgUnitProperty changedProperty : getUsersession().getChangedProperties()) {
			if (changedProperty.getProject() != null && changedProperty.getProject().equals(getProjectId())) {
				temp.add(changedProperty);
			}
		}
		final ListIterator<OrgUnitProperty> iterator = temp.listIterator();
		while (iterator.hasNext()) {
			try {
				ESWorkspaceProviderImpl
					.getInstance()
					.getConnectionManager()
					.transmitProperty(getUsersession().getSessionId(), iterator.next(), getUsersession().getACUser(),
						getProjectId());
				iterator.remove();
			} catch (final ESException e) {
				WorkspaceUtil.logException(Messages.ProjectSpaceBase_Transmission_Of_Properties_Failed, e);
			}
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#undoLastOperation()
	 */
	public void undoLastOperation() {
		undoLastOperations(1);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#undoLastOperation()
	 */
	public void undoLastOperations(int numberOfOperations) {

		if (numberOfOperations <= 0) {
			return;
		}

		if (!getLocalChangePackage().isEmpty()) {
			final List<AbstractOperation> operations = getLocalChangePackage().removeAtEnd(1);
			final AbstractOperation lastOperation = operations.get(0);
			final AbstractOperation reversedOperation = lastOperation.reverse();

			final Iterable<AbstractOperation> iterable = Collections.singletonList(reversedOperation);

			applyOperations(iterable, false);
			operationManager.notifyOperationUndone(lastOperation);

			undoLastOperations(--numberOfOperations);
		}
		updateDirtyState();
	}

	/**
	 * Undoes some of the local operations and keeps the others.
	 *
	 * @param identifiers the identifiers of the operations to undo
	 * @throws ESDependentOperationsException if others need them; nothing is undone then
	 */
	public void undoOperations(Collection<String> identifiers) throws ESDependentOperationsException {
		if (identifiers.isEmpty()) {
			return;
		}
		final AbstractChangePackage changes = getLocalChangePackage();
		final OperationSelection selection = new OperationSelection(getProject(), changes, identifiers);
		if (selection.checkUndoChosen()) {
			applyOperations(OperationSelection.reverse(selection.getChosen()), false);
		} else {
			final List<AbstractOperation> all = copyLocalOperations();
			applyOperations(OperationSelection.reverse(all), false);
			applyOperations(selection.getOthers(), false);
		}
		changes.clear();
		changes.addAll(selection.getOthers());
		for (int i = selection.getChosen().size() - 1; i >= 0; i--) {
			operationManager.notifyOperationUndone(selection.getChosen().get(i));
		}
		updateDirtyState();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#update(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public PrimaryVersionSpec update(IProgressMonitor monitor) throws ESException {
		return update(Versions.createHEAD(getBaseVersion()), null, monitor);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#update(org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec)
	 */
	public PrimaryVersionSpec update(final VersionSpec version) throws ESException {
		return update(version, null, null);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#update(org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec,
	 *      org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback, org.eclipse.core.runtime.IProgressMonitor)
	 */
	public PrimaryVersionSpec update(VersionSpec version, ESUpdateCallback callback, IProgressMonitor progress)
		throws ESException {
		return new UpdateController(this, version, callback, progress).execute();
	}

	private volatile Throwable unrecordedChangesCause;

	/**
	 * Marks this project space as holding changes that EMFStore could not record. Commit, update and sync then
	 * refuse to run, because the model no longer matches the local changes.
	 *
	 * @param cause the recording failure
	 */
	public void markUnrecordedChanges(Throwable cause) {
		if (unrecordedChangesCause == null) {
			unrecordedChangesCause = cause;
		}
	}

	/**
	 * @return the recording failure that left changes unrecorded, or {@code null} if all changes were recorded
	 */
	public Throwable getUnrecordedChangesCause() {
		return unrecordedChangesCause;
	}

	/**
	 * Refuses to go on if this project space holds changes that EMFStore could not record.
	 *
	 * @throws ESUnrecordedChangesException if it does
	 */
	public void checkNoUnrecordedChanges() throws ESUnrecordedChangesException {
		final Throwable cause = unrecordedChangesCause;
		if (cause != null) {
			throw new ESUnrecordedChangesException(
				"The local project holds changes that EMFStore could not record, so it cannot be synced " //$NON-NLS-1$
					+ "without a checksum error. Check the project out again. Recording failed with: " + cause, //$NON-NLS-1$
				cause);
		}
	}

	/**
	 * Updates the dirty state of the project space.
	 */
	public void updateDirtyState() {
		boolean isEmpty = true;
		final AbstractChangePackage localChangePackage = getLocalChangePackage();
		if (localChangePackage == null) {
			return;
		}
		isEmpty = localChangePackage.isEmpty();
		if (isDirty() == !isEmpty) {
			return;
		}
		setDirty(!isEmpty);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.ESDisposable#dispose()
	 */
	@SuppressWarnings("unchecked")
	public void dispose() {

		if (disposed) {
			return;
		}

		for (final ProjectWatch watch : watches) {
			watch.close();
		}

		stopChangeRecording();

		if (crossReferenceAdapter != null) {
			getProject().eAdapters().remove(crossReferenceAdapter);
		}

		final ESCommandStack commandStack = (ESCommandStack) getWorkspaceProvider().getEditingDomain()
			.getCommandStack();
		commandStack.removeCommandStackObserver(operationManager);
		commandStack.removeCommandStackObserver(resourcePersister);

		getProject().removeIdEObjectCollectionChangeObserver(operationManager);
		getProject().removeIdEObjectCollectionChangeObserver(resourcePersister);

		ESWorkspaceProviderImpl.getObserverBus().unregister(resourcePersister);
		ESWorkspaceProviderImpl.getObserverBus().unregister(this, ESLoginObserver.class);
		ESWorkspaceProviderImpl.getObserverBus().unregister(this);

		operationManager.dispose();
		resourcePersister.dispose();
		disposed = true;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.ProjectSpace#isShared()
	 */
	public boolean isShared() {
		return getUsersession() != null && getBaseVersion() != null;
	}

	private void notifyPreRevertMyChanges(final AbstractChangePackage changePackage) {
		ESWorkspaceProviderImpl.getObserverBus().notify(ESMergeObserver.class)
			.preRevertMyChanges(toAPI(), changePackage.toAPI());
	}

	private void notifyPostRevertMyChanges() {
		ESWorkspaceProviderImpl.getObserverBus().notify(ESMergeObserver.class).postRevertMyChanges(toAPI());
	}

	private void notifyPostApplyTheirChanges(List<AbstractChangePackage> theirChangePackages) {

		final List<ESChangePackage> changePackages = new ArrayList<ESChangePackage>();
		for (final AbstractChangePackage theirChangePackage : theirChangePackages) {
			changePackages.add(theirChangePackage.toAPI());
		}

		// TODO ASYNC review this cancel
		ESWorkspaceProviderImpl.getObserverBus().notify(ESMergeObserver.class)
			.postApplyTheirChanges(toAPI(), changePackages);
	}

	private void notifyPostApplyMergedChanges(AbstractChangePackage changePackage) {
		ESWorkspaceProviderImpl.getObserverBus().notify(ESMergeObserver.class)
			.postApplyMergedChanges(
				toAPI(), changePackage.toAPI());
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.api.APIDelegate#toAPI()
	 */
	public ESLocalProjectImpl toAPI() {
		if (esLocalProjectImpl == null) {
			esLocalProjectImpl = createAPI();
		}
		return esLocalProjectImpl;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.api.APIDelegate#createAPI()
	 */
	public ESLocalProjectImpl createAPI() {
		return new ESLocalProjectImpl(this);
	}

	/**
	 * Returns the {@link ESRunnableContext} operations are applied in.
	 *
	 * @return the runnable context operations are executed in
	 */
	public ESRunnableContext getRunnableContext() {
		return runnableContext;
	}

	/**
	 * Calls a listener when the project changes on the server, until the returned object is closed.
	 *
	 * @param listener the listener
	 * @return the watch
	 */
	public ESProjectWatch watch(ESServerChangeListener listener) {
		final ProjectWatch watch = new ProjectWatch(this, listener);
		watches.add(watch);
		watch.start();
		return watch;
	}

	/**
	 * @param watch a watch that was closed
	 */
	void removeWatch(ProjectWatch watch) {
		watches.remove(watch);
	}

	/**
	 * A commit, update or sync begins. Until it has ended, a new version on the server is not reported, because it may
	 * come from this commit or be received by this update.
	 */
	public void serverActionStarted() {
		serverActions.incrementAndGet();
	}

	/**
	 * A commit, update or sync has ended.
	 */
	public void serverActionEnded() {
		if (serverActions.decrementAndGet() == 0) {
			for (final ProjectWatch watch : watches) {
				watch.serverActionEnded();
			}
		}
	}

	/**
	 * @return whether a commit, update or sync runs
	 */
	boolean isServerActionRunning() {
		return serverActions.get() > 0;
	}
}
