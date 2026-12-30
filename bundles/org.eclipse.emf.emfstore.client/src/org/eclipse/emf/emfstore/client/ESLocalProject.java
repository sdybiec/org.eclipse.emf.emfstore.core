/*******************************************************************************
 * Copyright (c) 2012-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk, Edgar Mueller, Maximilian Koegel - initial API and implementation
 * Johannes Faltermeier - ESCompositeOperationHandle support
 ******************************************************************************/
package org.eclipse.emf.emfstore.client;

import java.util.Collection;
import java.util.Date;
import java.util.List;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.exceptions.ESDependentOperationsException;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.common.model.ESObjectContainer;
import org.eclipse.emf.emfstore.internal.client.model.exceptions.ChangeConflictException;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidVersionSpecException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.ESElementChange;
import org.eclipse.emf.emfstore.server.model.ESLocalProjectId;
import org.eclipse.emf.emfstore.server.model.ESOperation;
import org.eclipse.emf.emfstore.server.model.versionspec.ESBranchVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;

/**
 * Represents a project in the local workspace that was checked out from a server or created locally.
 *
 * @author emueller
 * @author wesendon
 * @author mkoegel
 * @author jfaltermeier
 *
 * @noextend This interface is not intended to be extended by clients.
 * @noimplement This interface is not intended to be implemented by clients.
 */
public interface ESLocalProject extends ESProject, ESObjectContainer<ESModelElementId> {

	/**
	 * <p>
	 * Commits any local changes.
	 * </p>
	 * <p>
	 * <b>NOTE</b>: The commit will be executed in headless mode, so no callback can be specified. If clients would like
	 * to influence the commit behavior, they should use {@link #commit(String, ESCommitCallback, IProgressMonitor)}.
	 * </p>
	 * <p>
	 * This method throws a {@link org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException} runtime
	 * exception if the project hasn't been shared yet
	 * </p>
	 *
	 * @param monitor a progress monitor to track the progress of the commit
	 *
	 * @return the new base version, if the commit was successful, otherwise the old base version
	 *
	 * @throws ESException in case any error occurs during commit
	 */
	ESPrimaryVersionSpec commit(IProgressMonitor monitor) throws ESException;

	/**
	 * <p>
	 * Commits any local changes.
	 * </p>
	 * <p>
	 * <p>
	 * <b>NOTE</b>: If no callback is specified the return value will be used to indicate whether the commit was
	 * successful or not. This enables the the headless execution of the commit.
	 * </p>
	 * <p>
	 * This method throws a {@link org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException} runtime
	 * exception if the project hasn't been shared yet
	 * </p>
	 *
	 * @param logMessage
	 *            a message describing the changes being committed
	 * @param callback
	 *            an optional {@link ESCommitCallback}
	 * @param monitor
	 *            an {@link IProgressMonitor} instance that is used to track the progress of the commit
	 *
	 * @return the new base version, if the commit was successful, otherwise the old base version
	 *
	 * @throws ESUpdateRequiredException in case the local working copy is outdated and an update is required
	 * @throws ESException in case any other error occurs during commit
	 */
	ESPrimaryVersionSpec commit(String logMessage, ESCommitCallback callback, IProgressMonitor monitor)
		throws ESUpdateRequiredException, ESException;

	/**
	 * <p>
	 * Commits any local changes to a branch.
	 * </p>
	 * <p>
	 * <p>
	 * <b>NOTE</b>: If no callback is specified the return value will be used to indicate whether the commit was
	 * successful or not. This enables the the headless execution of the commit.
	 * </p>
	 * <p>
	 * This method throws a {@link org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException} runtime
	 * exception if the project hasn't been shared yet
	 * </p>
	 *
	 * @param branch
	 *            the {@link ESBranchVersionSpec} indicating the branch to commit to
	 * @param logMessage
	 *            a message describing the changes being committed
	 * @param callback
	 *            a optional {@link ESCommitCallback}
	 * @param monitor
	 *            an {@link IProgressMonitor} instance that is used to track the progress of the commit
	 *
	 * @return the new base version, if the commit was successful, otherwise the old base version
	 *
	 * @throws InvalidVersionSpecException in case the given {@link ESBranchVersionSpec} could not be resolved
	 * @throws ESUpdateRequiredException in case the local working copy is outdated
	 * @throws ESException in case any other error occurs during commit
	 */
	ESPrimaryVersionSpec commitToBranch(ESBranchVersionSpec branch, String logMessage, ESCommitCallback callback,
		IProgressMonitor monitor) throws InvalidVersionSpecException, ESUpdateRequiredException, ESException;

	/**
	 * <p>
	 * Updates the project to the head version from the server.
	 * </p>
	 * <p>
	 * This method throws a {@link org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException} runtime
	 * exception if the project hasn't been shared yet
	 * </p>
	 *
	 * @param monitor
	 *            a progress monitor to track progress
	 *
	 * @return the new base version
	 *
	 * @throws ChangeConflictException in case a conflict is detected on update
	 * @throws ESException in case update fails for any other reason
	 */
	ESPrimaryVersionSpec update(IProgressMonitor monitor) throws ChangeConflictException, ESException;

	/**
	 * <p>
	 * Updates the project to the given version from the server.
	 * </p>
	 * <p>
	 * This method throws a {@link org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException} runtime
	 * exception if the project hasn't been shared yet
	 * </p>
	 *
	 * @param version
	 *            the {@link ESVersionSpec} to update to
	 * @param callback
	 *            the {@link ESUpdateCallback} that will be called while the update is performing
	 * @param monitor
	 *            an {@link IProgressMonitor} instance that is used to track the progress of the update
	 * @return the new base version
	 *
	 * @throws ChangeConflictException in case a conflict is detected on update
	 * @throws ESException in case update fails for any other reason
	 */
	ESPrimaryVersionSpec update(ESVersionSpec version, ESUpdateCallback callback, IProgressMonitor monitor)
		throws ChangeConflictException, ESException;

	/**
	 * Adds this project to the workspace.
	 *
	 * @param progressMonitor a {@link IProgressMonitor} to track the progress while
	 *            adding the project to the workspace
	 */
	void addToWorkspace(final IProgressMonitor progressMonitor);

	/**
	 * <p>
	 * Shares this project.
	 * </p>
	 * <p>
	 * The {@link ESUsersession} used to share the project will be injected by the framework.
	 * </p>
	 *
	 * @param monitor
	 *            an {@link IProgressMonitor} instance that is used to indicate progress while sharing the project
	 *
	 * @throws ESException
	 *             in case an error occurs while sharing the project
	 */
	void shareProject(IProgressMonitor monitor) throws ESException;

	/**
	 * Shares this project.
	 *
	 * @param session
	 *            the {@link ESUsersession} that should be used for sharing the project
	 * @param monitor
	 *            an {@link IProgressMonitor} instance that is used to indicate progress while sharing the project
	 *
	 * @return the corresponding remote project of a successful share
	 * @throws ESException
	 *             in case an error occurs while sharing the project
	 */
	ESRemoteProject shareProject(ESUsersession session, IProgressMonitor monitor) throws ESException;

	/**
	 * <p>
	 * Two-way sync: updates the project to the server's head and commits the local changes, as one step
	 * that no other client's commit can come between. The sync holds the project's lease on the server
	 * from before the update until the commit; other clients' syncs and commits wait in line, first come
	 * first served.
	 * </p>
	 * <p>
	 * Conflicts are resolved by the options' update callback while the lease is held, so it must decide
	 * without asking a person. If the lease cannot be taken in time or is lost, the sync starts again,
	 * up to the options' attempt limit. Local changes that were not committed stay local.
	 * </p>
	 * <p>
	 * Canceling the monitor while the sync waits in line ends it with an
	 * {@link org.eclipse.core.runtime.OperationCanceledException}. The monitor is asked on the calling thread.
	 * </p>
	 * <p>
	 * Call it outside any command.
	 * </p>
	 *
	 * @param options the options; {@code null} for the defaults
	 * @param monitor an {@link IProgressMonitor} to track the sync; may be {@code null}
	 * @return what the sync did
	 * @throws ChangeConflictException if a conflict was not resolved
	 * @throws ESException if the sync failed for any other reason, for example
	 *             {@link org.eclipse.emf.emfstore.server.exceptions.ESLockTimeoutException} when the lease
	 *             could not be taken in any attempt
	 * @since 2.0
	 */
	ESSyncResult sync(ESSyncOptions options, IProgressMonitor monitor) throws ChangeConflictException, ESException;

	/**
	 * Finds all elements of this project that have the same key as another in the same list, see
	 * {@link ESDuplicateKey}. Elements whose key attributes are all empty are left out. The project need not be shared.
	 *
	 * @return the duplicates; empty if there are none
	 * @since 2.1
	 */
	List<ESDuplicateKey> findDuplicateKeys();

	/**
	 * Whether this project has been shared.
	 *
	 * @return {@code true}, if the project space has been shared, {@code false} otherwise
	 */
	boolean isShared();

	/**
	 * Whether an update or merge is applying operations to this project. While it is, model changes
	 * made by other code, for example a listener reacting to a notification, are neither recorded nor
	 * sent, and the update fails rather than end in a checksum error. A listener that must change the
	 * model in response should check this and pass its work to {@link #runAfterIncomingChanges(Runnable)}.
	 *
	 * @return {@code true} while an update or merge applies operations
	 * @since 2.0
	 */
	boolean isApplyingChanges();

	/**
	 * Runs work that changes the model once an update has applied incoming changes and reapplied local
	 * ones. The work runs with change recording on, on the updating thread and inside the update's
	 * command, so its changes become local changes like any edit. If the work fails, the update is rolled
	 * back. Outside an update the work runs at once, inside a command.
	 *
	 * @param work the work to run
	 * @since 2.0
	 */
	void runAfterIncomingChanges(Runnable work);
	/**
	 * Returns the {@link ESUsersession} associated with this project, if any.
	 *
	 * @return the user session associated with this project, or {@code null}, if no such session is available
	 */
	ESUsersession getUsersession();

	/**
	 * Sets the session that this project's calls to the server use, for example after the user signed in again. EMFStore
	 * asks the session provider for one if the project has none.
	 *
	 * @param session the session, or <code>null</code> to use none
	 * @since 2.6
	 */
	void setUsersession(ESUsersession session);

	/**
	 * Returns the base version of the project.
	 *
	 * @return the base version of the project
	 */
	ESPrimaryVersionSpec getBaseVersion();

	/**
	 * Returns the {@link Date} when the project was updated the last time.
	 *
	 * @return the date of the last update
	 */
	Date getLastUpdated();

	/**
	 * Returns a list with copies of the most recent log messages.
	 *
	 * @return a list with copies of the most recent log messages
	 */
	List<String> getRecentLogMessages();

	/**
	 * Undoes the last operation of the project.
	 */
	void undoLastOperation();

	/**
	 * Undo the last operation <em>n</em> operations of the project.
	 *
	 * @param operations
	 *            the number of operations to be undone
	 *
	 */
	void undoLastOperations(int operations);

	/**
	 * Determines whether the project is up to date, that is, whether the base
	 * revision and the head revision are equal.
	 *
	 * @return {@code true}, if the project is up to date, {@code false} otherwise
	 *
	 * @throws ESException
	 *             if the head revision can not be resolved
	 */
	boolean isUpdated() throws ESException;

	/**
	 * Calls a listener when another client commits a version of this project's branch or deletes the project, until the
	 * returned watch is closed or the project is closed. The local project doesn't change; run an update or a sync to
	 * receive the changes.
	 * <p>
	 * The server reports changes at once where it and the network allow that. Otherwise, and in case an event got lost, the
	 * watch asks the server now and then. It uses the session of this project and never asks the user to sign in. While
	 * nobody is signed in, it waits.
	 * </p>
	 *
	 * @param listener the listener
	 * @return the watch
	 *
	 * @since 2.5
	 */
	ESProjectWatch watch(ESServerChangeListener listener);

	/**
	 * Revert all local changes in the project space. Returns the state of the
	 * project to that of the project space base version.
	 */
	void revert();

	/**
	 * Saves the project space.
	 */
	void save();

	/**
	 * Determines whether the project has unsaved changes.
	 *
	 * @return {@code true}, if there are unsaved changes, {@code false} otherwise
	 */
	boolean hasUnsavedChanges();

	/**
	 * Determines whether the project has uncommitted changes.
	 *
	 * @return {@code true}, if there are any uncommitted changes, {@code false} otherwise
	 */
	boolean hasUncommitedChanges();

	/**
	 * Returns what the local changes that weren't committed yet do to the elements of the model.
	 *
	 * @return the changes, in the order they were made
	 * @since 2.6
	 */
	List<ESElementChange> getUncommittedChanges();

	/**
	 * Sets what happens to an element of another resource, such as a file open in another editor, when an element of this
	 * project links to it. By default its whole containment tree is moved into this project. If links to other resources
	 * are allowed, it stays where it is, and the link is no uncommitted change. Take such links out before you save,
	 * commit or update: other users don't get them, and a commit fails on a different checksum. The setting isn't saved.
	 *
	 * @param allowed {@code true} to leave the elements of other resources where they are
	 * @since 2.12
	 */
	void setLinksToOtherResourcesAllowed(boolean allowed);

	/**
	 * Returns the number of local operations that weren't committed yet. This is much faster than
	 * {@link #getUncommittedChanges()}, so use it to find out whether to call that again.
	 *
	 * @return the number of operations
	 * @since 2.6
	 */
	int getUncommittedOperationCount();

	/**
	 * Returns the local operations that weren't committed yet, for example to find out after a change which operations
	 * belong to it.
	 *
	 * @param from how many operations to leave out at the start, for example {@link #getUncommittedOperationCount()} from
	 *            before the change
	 * @return the operations from there on, in the order they were made; empty if there are none
	 * @since 2.12
	 */
	List<ESOperation> getUncommittedOperations(int from);

	/**
	 * Tells whether some of the local operations can be committed without the others, for example before the user saves
	 * changes that link to something not saved yet. Nothing is changed or sent.
	 *
	 * @param operationIds the {@link ESOperation#getId() ids} of the operations
	 * @return whether {@link #commitOperations} would accept them
	 * @throws IllegalArgumentException if one of the ids isn't that of a local operation
	 * @since 2.12
	 */
	boolean canCommitOperations(Collection<String> operationIds);

	/**
	 * Commits some of the local operations and keeps the others as local changes. The elements of the model stay the
	 * same objects. If the server has a newer version, nothing is sent and the callback isn't asked to update.
	 *
	 * @param operationIds the {@link ESOperation#getId() ids} of the operations to commit
	 * @param logMessage a message describing the changes being committed
	 * @param callback an optional {@link ESCommitCallback}, which is shown only the operations to commit
	 * @param monitor a monitor to track the progress of the commit
	 * @return the new base version, or the old one if nothing was committed
	 * @throws ESDependentOperationsException if the operations can't be committed without the others
	 * @throws ESUpdateRequiredException if the server has a newer version
	 * @throws ESException if any other error occurs during the commit
	 * @throws IllegalArgumentException if one of the ids isn't that of a local operation
	 * @since 2.12
	 */
	ESPrimaryVersionSpec commitOperations(Collection<String> operationIds, String logMessage,
		ESCommitCallback callback, IProgressMonitor monitor)
		throws ESDependentOperationsException, ESUpdateRequiredException, ESException;

	/**
	 * Undoes some of the local operations and keeps the others. Elements that the others created or changed stay the same
	 * objects wherever undoing the chosen operations alone is enough.
	 *
	 * @param operationIds the {@link ESOperation#getId() ids} of the operations to undo
	 * @throws ESDependentOperationsException if others need them; nothing is undone then
	 * @throws IllegalArgumentException if one of the ids isn't that of a local operation
	 * @since 2.12
	 */
	void undoOperations(Collection<String> operationIds) throws ESDependentOperationsException;

	/**
	 * Returns a copy of the project as it was committed, without the local changes. Find an element by its id, which is
	 * the same as in this project. Each call makes a new copy, which takes time and memory for a large project.
	 *
	 * @return the project at its base version
	 * @since 2.6
	 */
	ESObjectContainer<ESModelElementId> getCommittedState();

	/**
	 * Returns the resource set that holds this project's model, for example to create an editing domain. EMFStore manages
	 * its resources: don't add, save or unload them.
	 *
	 * @return the resource set
	 * @since 2.6
	 */
	ResourceSet getResourceSet();

	/**
	 * Returns the files that are attached to this project.
	 *
	 * @return the attachments
	 * @since 2.6
	 */
	ESAttachments getAttachments();

	/**
	 * Returns the {@link ESRemoteProject} on a server this local project is associated with.
	 *
	 * @return the remote project this project is associated with
	 *
	 * @throws ESException in case any error occurs while retrieving the remote project
	 */
	ESRemoteProject getRemoteProject() throws ESException;

	/**
	 * Returns a locally unique ID for the project. It is only unique within the same workspace and it is not the same
	 * for different checkouts of the same {@link ESRemoteProject}. It is intended to identify a local copy of a remote
	 * project.
	 *
	 * @return the ID of the project
	 */
	ESLocalProjectId getLocalProjectId();

	/**
	 * Call this method to begin a composite operation. A composite operation will group all operations which are
	 * recorded during the composite operation's lifetime as a logical unit.
	 *
	 * @return a {@link ESCompositeOperationHandle handle} to
	 *         {@link ESCompositeOperationHandle#end(String, String, ESModelElementId) stop} the composite operation or
	 *         to {@link ESCompositeOperationHandle#abort() abort} it.
	 * @since 1.7
	 */
	ESCompositeOperationHandle beginCompositeOperation();
}
