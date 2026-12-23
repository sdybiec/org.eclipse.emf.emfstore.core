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
package org.eclipse.emf.emfstore.client.test.common.util;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESSyncOptions;
import org.eclipse.emf.emfstore.client.ESSyncResult;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.server.ESConflict;
import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;

/**
 * One client of a multi-client test: a user's session and that user's own checkout of a shared project.
 * <p>
 * Each method does what an application would do through the public API, so a test can interleave the steps of
 * several clients exactly. Model changes run as EMFStore commands, so they are recorded as local operations.
 */
public final class TestClient {

	/**
	 * How {@link TestClient#update(ConflictPolicy)} resolves conflicts between local and incoming changes.
	 */
	public enum ConflictPolicy {
		/** Keep every local change and reject the conflicting incoming ones (last writer wins). */
		MINE_WINS,
		/** Drop the conflicting local changes and accept the incoming ones. */
		THEIRS_WIN,
		/** Leave the conflict unresolved, so the update fails with a conflict exception. */
		FAIL
	}

	/**
	 * The outcome of {@link TestClient#syncByRetry(int, Runnable)}.
	 */
	public static final class SyncResult {
		private final boolean committed;
		private final int attempts;

		SyncResult(boolean committed, int attempts) {
			this.committed = committed;
			this.attempts = attempts;
		}

		/** @return whether the local changes reached the server */
		public boolean isCommitted() {
			return committed;
		}

		/** @return how many update and commit rounds ran */
		public int getAttempts() {
			return attempts;
		}
	}

	private final String name;
	private final ESUsersession session;
	private final ESLocalProject project;

	/**
	 * @param name a name for messages
	 * @param session the user's session
	 * @param project the user's checkout
	 */
	public TestClient(String name, ESUsersession session, ESLocalProject project) {
		this.name = name;
		this.session = session;
		this.project = project;
	}

	/** @return the client's name */
	public String getName() {
		return name;
	}

	/** @return the user's session */
	public ESUsersession getSession() {
		return session;
	}

	/** @return the user's checkout */
	public ESLocalProject getProject() {
		return project;
	}

	/** @return the checkout's internal project space */
	public ProjectSpace getProjectSpace() {
		return ESLocalProjectImpl.class.cast(project).toInternalAPI();
	}

	/** @return the checkout's internal project */
	public Project getInternalProject() {
		return getProjectSpace().getProject();
	}

	/**
	 * Runs a model change as one EMFStore command.
	 *
	 * @param change the change
	 * @param <T> the change's result type
	 * @return the change's result
	 */
	public <T> T edit(Callable<T> change) {
		return RunESCommand.runWithResult(change);
	}

	/**
	 * Adds a new test element to the project.
	 *
	 * @param elementName the element's name
	 * @return the element
	 */
	public TestElement addElement(final String elementName) {
		return edit(new Callable<TestElement>() {
			public TestElement call() {
				final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
				element.setName(elementName);
				project.getModelElements().add(element);
				return element;
			}
		});
	}

	/**
	 * Renames an element of this client's project.
	 *
	 * @param element the element
	 * @param newName the new name
	 */
	public void rename(final TestElement element, final String newName) {
		edit(new Callable<Void>() {
			public Void call() {
				element.setName(newName);
				return null;
			}
		});
	}

	/**
	 * Deletes an element of this client's project.
	 *
	 * @param element the element
	 */
	public void delete(final TestElement element) {
		edit(new Callable<Void>() {
			public Void call() {
				project.getModelElements().remove(element);
				return null;
			}
		});
	}

	/**
	 * Finds this client's copy of an element of another client's project, by its model element id.
	 *
	 * @param element an element of another client's project
	 * @param owner the client whose project holds {@code element}
	 * @param <T> the element type
	 * @return this client's copy, or {@code null} if this project does not hold it
	 */
	public <T extends EObject> T find(T element, TestClient owner) {
		return find(owner.idOf(element));
	}

	/**
	 * Returns the model element id of an element of this client's project. Keep the id, not the object, to find the
	 * element again after an update: when an update has to revert local changes, the element can come back as a new
	 * object.
	 *
	 * @param element an element of this client's project
	 * @return the element's id
	 * @throws IllegalArgumentException if this client's project does not hold the element
	 */
	public ModelElementId idOf(EObject element) {
		final ModelElementId id = getInternalProject().getModelElementId(element);
		if (id == null) {
			throw new IllegalArgumentException(element + " is not in the project of " + name); //$NON-NLS-1$
		}
		return id;
	}

	/**
	 * Finds an element of this client's project by its model element id.
	 *
	 * @param id the id
	 * @param <T> the element type
	 * @return the element, or {@code null} if this project does not hold it
	 */
	@SuppressWarnings("unchecked")
	public <T extends EObject> T find(ModelElementId id) {
		return (T) getInternalProject().getModelElement(id);
	}

	/**
	 * Commits the local changes.
	 *
	 * @return the new base version
	 * @throws ESUpdateRequiredException if another client committed since this client's last update
	 * @throws ESException on any other failure
	 */
	public ESPrimaryVersionSpec commit() throws ESException {
		return project.commit(name, null, new NullProgressMonitor());
	}

	/**
	 * Updates to the head version. A conflict makes the update fail.
	 *
	 * @return the new base version
	 * @throws ESException if the update fails
	 */
	public ESPrimaryVersionSpec update() throws ESException {
		return update(ConflictPolicy.FAIL);
	}

	/**
	 * Updates to the head version, resolving conflicts with the given policy.
	 *
	 * @param policy the conflict policy
	 * @return the new base version
	 * @throws ESException if the update fails
	 */
	public ESPrimaryVersionSpec update(ConflictPolicy policy) throws ESException {
		return project.update(ESVersionSpec.FACTORY.createHEAD(), new PolicyCallback(policy),
			new NullProgressMonitor());
	}

	/**
	 * Syncs the way a client without server-side locking has to: update, then commit, and update again whenever
	 * another client committed in between. Conflicts are resolved with {@link ConflictPolicy#MINE_WINS}.
	 *
	 * @param maxAttempts the most update and commit rounds to run
	 * @param betweenUpdateAndCommit runs after each update and before the commit that follows it; a test can commit
	 *            from another client here to reproduce the race. May be {@code null}.
	 * @return whether the commit succeeded, and how many rounds ran
	 * @throws ESException on a failure other than an outdated base version
	 */
	public SyncResult syncByRetry(int maxAttempts, Runnable betweenUpdateAndCommit) throws ESException {
		for (int attempt = 1; attempt <= maxAttempts; attempt++) {
			update(ConflictPolicy.MINE_WINS);
			if (betweenUpdateAndCommit != null) {
				betweenUpdateAndCommit.run();
			}
			try {
				commit();
				return new SyncResult(true, attempt);
			} catch (final ESUpdateRequiredException ex) {
				// another client committed between our update and our commit: go round again
			}
		}
		return new SyncResult(false, maxAttempts);
	}

	/** @return whether the client has changes it has not committed */
	/**
	 * Syncs through {@link ESLocalProject#sync(ESSyncOptions, IProgressMonitor)}, resolving conflicts by
	 * the given policy.
	 *
	 * @param policy how conflicts are resolved
	 * @return what the sync did
	 * @throws ESException if the sync fails
	 */
	public ESSyncResult sync(ConflictPolicy policy) throws ESException {
		return sync(new ESSyncOptions(), policy);
	}

	/**
	 * Syncs with the given options, resolving conflicts by the given policy.
	 *
	 * @param options the options; their update callback is replaced by the policy
	 * @param policy how conflicts are resolved
	 * @return what the sync did
	 * @throws ESException if the sync fails
	 */
	public ESSyncResult sync(ESSyncOptions options, ConflictPolicy policy) throws ESException {
		return project.sync(options.setLogMessage(name).setUpdateCallback(new PolicyCallback(policy)),
			new NullProgressMonitor());
	}

	public boolean hasLocalChanges() {
		return project.hasUncommitedChanges();
	}

	@Override
	public String toString() {
		return name;
	}

	/**
	 * Resolves every conflict of an update with one policy.
	 */
	private static final class PolicyCallback implements ESUpdateCallback {
		private final ConflictPolicy policy;

		PolicyCallback(ConflictPolicy policy) {
			this.policy = policy;
		}

		public boolean inspectChanges(ESLocalProject localProject, List<ESChangePackage> changes,
			ESModelElementIdToEObjectMapping idToEObjectMapping) {
			return true;
		}

		public void noChangesOnServer() {
			// nothing to do
		}

		public boolean conflictOccurred(ESConflictSet conflicts, IProgressMonitor monitor) {
			if (policy == ConflictPolicy.FAIL) {
				return false;
			}
			for (final ESConflict conflict : conflicts.getConflicts()) {
				if (policy == ConflictPolicy.MINE_WINS) {
					conflict.resolveConflict(conflict.getLocalOperations(), conflict.getRemoteOperations());
				} else {
					conflict.resolveConflict(Collections.emptySet(), Collections.emptySet());
				}
			}
			return true;
		}
	}
}
