/*******************************************************************************
 * Copyright (c) 2012-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Edgar Mueller - initial API and implementation
 * Johannes Faltermeier - ESCompositeOperationHandle support
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.impl.api;

import static org.eclipse.emf.emfstore.internal.common.APIUtil.copy;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.emfstore.client.ESAttachments;
import org.eclipse.emf.emfstore.client.ESCompositeOperationHandle;
import org.eclipse.emf.emfstore.client.ESDuplicateKey;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESProjectWatch;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServerChangeListener;
import org.eclipse.emf.emfstore.client.ESSyncOptions;
import org.eclipse.emf.emfstore.client.ESSyncResult;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.exceptions.ESDependentOperationsException;
import org.eclipse.emf.emfstore.client.exceptions.ESProjectNotSharedException;
import org.eclipse.emf.emfstore.client.util.ESVoidCallable;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.common.model.ESObjectContainer;
import org.eclipse.emf.emfstore.internal.client.model.controller.SyncController;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceBinding;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ServerCall;
import org.eclipse.emf.emfstore.internal.client.model.controller.CommitController;
import org.eclipse.emf.emfstore.internal.client.model.exceptions.ChangeConflictException;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.client.model.keys.KeyCheck;
import org.eclipse.emf.emfstore.internal.client.model.impl.WorkspaceBase;
import org.eclipse.emf.emfstore.internal.client.model.merge.OperationSelection;
import org.eclipse.emf.emfstore.internal.client.model.merge.ProjectStates;
import org.eclipse.emf.emfstore.internal.common.APIUtil;
import org.eclipse.emf.emfstore.internal.common.api.AbstractAPIImpl;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.impl.ESModelElementIdImpl;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.impl.ProjectStateImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidVersionSpecException;
import org.eclipse.emf.emfstore.internal.server.model.ProjectInfo;
import org.eclipse.emf.emfstore.internal.server.model.impl.api.ESElementChangeImpl;
import org.eclipse.emf.emfstore.internal.server.model.impl.api.ESLocalProjectIdImpl;
import org.eclipse.emf.emfstore.internal.server.model.impl.api.versionspec.ESBranchVersionSpecImpl;
import org.eclipse.emf.emfstore.internal.server.model.impl.api.versionspec.ESPrimaryVersionSpecImpl;
import org.eclipse.emf.emfstore.internal.server.model.impl.api.versionspec.ESTagVersionSpecImpl;
import org.eclipse.emf.emfstore.internal.server.model.impl.api.versionspec.ESVersionSpecImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.BranchInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.BranchVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.TagVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.ESBranchInfo;
import org.eclipse.emf.emfstore.server.model.ESElementChange;
import org.eclipse.emf.emfstore.server.model.ESGlobalProjectId;
import org.eclipse.emf.emfstore.server.model.ESHistoryInfo;
import org.eclipse.emf.emfstore.server.model.ESLocalProjectId;
import org.eclipse.emf.emfstore.server.model.ESOperation;
import org.eclipse.emf.emfstore.server.model.query.ESHistoryQuery;
import org.eclipse.emf.emfstore.server.model.versionspec.ESBranchVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESTagVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;

/**
 * <p>
 * Mapping between {@link ESLocalProject} and {@link ProjectSpace}.
 * </p>
 * <p>
 * All methods except {@code getModelElements()} are wrapped in commands by default.
 * </p>
 *
 * @author emueller
 * @author jfaltermeier
 *
 */
public class ESLocalProjectImpl extends AbstractAPIImpl<ESLocalProjectImpl, ProjectSpace>
	implements ESLocalProject {

	/**
	 * Constructor.
	 *
	 * @param projectSpace
	 *            the delegate
	 */
	public ESLocalProjectImpl(ProjectSpace projectSpace) {
		super(projectSpace);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESProject#getGlobalProjectId()
	 */
	public ESGlobalProjectId getGlobalProjectId() {
		checkIsShared();
		return RunESCommand.runReadOnly(new Callable<ESGlobalProjectId>() {
			public ESGlobalProjectId call() throws Exception {
				return toInternalAPI().getProjectId().toAPI();
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESProject#getProjectName()
	 */
	public String getProjectName() {
		return RunESCommand.runReadOnly(new Callable<String>() {
			public String call() throws Exception {
				return toInternalAPI().getProjectName();
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESProject#delete(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void delete(final IProgressMonitor monitor) throws IOException {
		RunESCommand.WithException.run(IOException.class, new Callable<Void>() {
			public Void call() throws Exception {
				toInternalAPI().delete(monitor);
				return null;
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESProject#resolveVersionSpec(org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public ESPrimaryVersionSpec resolveVersionSpec(ESVersionSpec versionSpec, final IProgressMonitor monitor)
		throws ESException {

		checkIsShared();

		final ESVersionSpecImpl<?, ? extends VersionSpec> versionSpecImpl = (ESVersionSpecImpl<?, ?>) versionSpec;

		final PrimaryVersionSpec resolvedVersionSpec = new ServerCall<PrimaryVersionSpec>(toInternalAPI(), monitor) {
			@Override
			protected PrimaryVersionSpec run() throws ESException {
				return getConnectionManager().resolveVersionSpec(
					getSessionId(),
					toInternalAPI().getProjectId(),
					versionSpecImpl.toInternalAPI());
			}
		}.execute();

		return resolvedVersionSpec.toAPI();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESProject#getBranches(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public List<ESBranchInfo> getBranches(final IProgressMonitor monitor) throws ESException {
		checkIsShared();
		final List<BranchInfo> branchInfos = new ServerCall<List<BranchInfo>>(toInternalAPI(), monitor) {
			@Override
			protected List<BranchInfo> run() throws ESException {
				return getConnectionManager().getBranches(
					getSessionId(),
					toInternalAPI().getProjectId());
			}
		}.execute();
		return APIUtil.mapToAPI(ESBranchInfo.class, branchInfos);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESProject#addTag(org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec,
	 *      org.eclipse.emf.emfstore.server.model.versionspec.ESTagVersionSpec,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void addTag(ESPrimaryVersionSpec versionSpec, ESTagVersionSpec tag, final IProgressMonitor monitor)
		throws ESException {

		checkIsShared();

		final PrimaryVersionSpec primaryVersionSpec = ((ESPrimaryVersionSpecImpl) versionSpec).toInternalAPI();
		final TagVersionSpec tagVersionSpec = ((ESTagVersionSpecImpl) tag).toInternalAPI();

		new ServerCall<Void>(toInternalAPI(), monitor) {
			@Override
			protected Void run() throws ESException {
				getConnectionManager().addTag(
					getUsersession().getSessionId(),
					toInternalAPI().getProjectId(),
					primaryVersionSpec,
					tagVersionSpec);
				return null;
			}
		}.execute();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESProject#removeTag(org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec,
	 *      org.eclipse.emf.emfstore.server.model.versionspec.ESTagVersionSpec,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void removeTag(ESPrimaryVersionSpec versionSpec, ESTagVersionSpec tag, final IProgressMonitor monitor)
		throws ESException {

		checkIsShared();

		final PrimaryVersionSpec primaryVersionSpec = ((ESPrimaryVersionSpecImpl) versionSpec).toInternalAPI();
		final TagVersionSpec tagVersionSpec = ((ESTagVersionSpecImpl) tag).toInternalAPI();

		new ServerCall<Void>(toInternalAPI(), monitor) {
			@Override
			protected Void run() throws ESException {
				getConnectionManager().removeTag(
					getSessionId(),
					toInternalAPI().getProjectId(),
					primaryVersionSpec,
					tagVersionSpec);
				return null;
			}
		}.execute();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#getModelElement(java.lang.Object)
	 */
	public EObject getModelElement(ESModelElementId modelElementId) {
		final ModelElementId internalId = ((ESModelElementIdImpl) modelElementId).toInternalAPI();
		return RunESCommand.runReadOnly(new Callable<EObject>() {
			public EObject call() throws Exception {
				return toInternalAPI().getProject().get(internalId);
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#getModelElementId(org.eclipse.emf.ecore.EObject)
	 */
	public ESModelElementIdImpl getModelElementId(EObject modelElement) {
		final ModelElementId modelElementId = toInternalAPI().getProject().getModelElementId(modelElement);

		if (modelElementId == null) {
			return null;
		}

		return modelElementId.toAPI();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#getModelElements()
	 */
	public EList<EObject> getModelElements() {
		return RunESCommand.runReadOnly(new Callable<EList<EObject>>() {
			public EList<EObject> call() throws Exception {
				return toInternalAPI().getProject().getModelElements();
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#getAllModelElements()
	 */
	public Set<EObject> getAllModelElements() {
		return RunESCommand.runReadOnly(new Callable<Set<EObject>>() {
			public Set<EObject> call() throws Exception {
				return toInternalAPI().getProject().getAllModelElements();
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#getAllModelElementsByClass(java.lang.Class,
	 *      java.lang.Boolean)
	 */
	public <T extends EObject> Set<T> getAllModelElementsByClass(final Class<T> modelElementClass,
		final Boolean includeSubclasses) {
		return RunESCommand.runReadOnly(new Callable<Set<T>>() {
			public Set<T> call() throws Exception {
				return toInternalAPI().getProject().getAllModelElementsByClass(modelElementClass, includeSubclasses);
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#getAllModelElementsByClass(java.lang.Class)
	 */
	public <T extends EObject> Set<T> getAllModelElementsByClass(final Class<T> modelElementClass) {
		return RunESCommand.runReadOnly(new Callable<Set<T>>() {
			public Set<T> call() throws Exception {
				return toInternalAPI().getProject().getAllModelElementsByClass(modelElementClass);
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#contains(java.lang.Object)
	 */
	public boolean contains(ESModelElementId modelElementId) {
		final ModelElementId id = ((ESModelElementIdImpl) modelElementId).toInternalAPI();
		return toInternalAPI().getProject().contains(id);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#contains(org.eclipse.emf.ecore.EObject)
	 */
	public boolean contains(EObject modelElement) {
		return toInternalAPI().getProject().contains(modelElement);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#commit(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public ESPrimaryVersionSpec commit(final IProgressMonitor monitor) throws ESException {
		// no outer command: the commit takes write transactions only around its local changes
		return toInternalAPI().commit(monitor).toAPI();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#commit(java.lang.String,
	 *      org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback, org.eclipse.core.runtime.IProgressMonitor)
	 */
	public ESPrimaryVersionSpec commit(final String logMessage, final ESCommitCallback callback,
		final IProgressMonitor monitor) throws ESUpdateRequiredException, ESException {

		checkIsShared();

		// No surrounding command: the commit controller writes to the model in short commands of its
		// own, so that the server call does not hold the editing domain's write lock.
		return toInternalAPI().commit(logMessage, callback, monitor).toAPI();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#commitToBranch(org.eclipse.emf.emfstore.server.model.versionspec.ESBranchVersionSpec,
	 *      java.lang.String, org.eclipse.emf.emfstore.client.callbacks.ESCommitCallback,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public ESPrimaryVersionSpec commitToBranch(final ESBranchVersionSpec branch, final String logMessage,
		final ESCommitCallback callback, final IProgressMonitor monitor) throws InvalidVersionSpecException,
		ESUpdateRequiredException, ESException {

		BranchVersionSpec versionSpec = null;
		if (branch != null) {
			versionSpec = ((ESBranchVersionSpecImpl) branch).toInternalAPI();
		}
		// No surrounding command, as in commit.
		return toInternalAPI().commitToBranch(versionSpec, logMessage, callback, monitor).toAPI();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#update(org.eclipse.core.runtime.IProgressMonitor)
	 */
	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#sync(org.eclipse.emf.emfstore.client.ESSyncOptions,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public ESSyncResult sync(ESSyncOptions options, IProgressMonitor monitor) throws ChangeConflictException,
		ESException {
		final ProjectSpaceBase projectSpace = (ProjectSpaceBase) toInternalAPI();
		// a sync runs for the project's own workspace, whichever thread calls it
		final ESWorkspaceBinding binding = ESWorkspaceProviderImpl.bind(projectSpace.getWorkspaceProvider());
		try {
			checkIsShared();
			// No surrounding command: the update and the commit take short commands of their own.
			projectSpace.serverActionStarted();
			try {
				return new SyncController(projectSpace, options, monitor).execute();
			} finally {
				projectSpace.serverActionEnded();
			}
		} finally {
			binding.close();
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#findDuplicateKeys()
	 */
	public List<ESDuplicateKey> findDuplicateKeys() {
		return RunESCommand.runReadOnly(new Callable<List<ESDuplicateKey>>() {
			public List<ESDuplicateKey> call() throws Exception {
				return KeyCheck.findAll(toInternalAPI().getProject());
			}
		});
	}

	public ESPrimaryVersionSpec update(final IProgressMonitor monitor) throws ChangeConflictException, ESException {
		// No surrounding command: the update controller runs its server calls outside a transaction
		// and its local work in a command of its own.
		return toInternalAPI().update(monitor).toAPI();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#update(org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec,
	 *      org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback, org.eclipse.core.runtime.IProgressMonitor)
	 */
	public ESPrimaryVersionSpec update(ESVersionSpec versionSpec, final ESUpdateCallback callback,
		final IProgressMonitor monitor)
		throws ChangeConflictException, ESException {

		final VersionSpec version;

		if (versionSpec == null) {
			version = null;
		} else {
			final ESVersionSpecImpl<?, ? extends VersionSpec> versionSpecImpl = (ESVersionSpecImpl<?, ?>) versionSpec;
			version = versionSpecImpl.toInternalAPI();
		}

		// No surrounding command, as in update(IProgressMonitor).
		return toInternalAPI().update(version, callback, monitor).toAPI();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#merge(org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec,
	 *      org.eclipse.emf.emfstore.client.ESChangeConflict,
	 *      org.eclipse.emf.emfstore.client.changetracking.merging.ConflictResolver,
	 *      org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback, org.eclipse.core.runtime.IProgressMonitor)
	 */
	// public boolean merge(ESPrimaryVersionSpec target, final ESChangeConflict changeConflict,
	// final ESConflictResolver conflictResolver, final ESUpdateCallback callback, final IProgressMonitor monitor)
	// throws ESException {
	//
	// final ESPrimaryVersionSpecImpl primaryVersionSpecImpl = (ESPrimaryVersionSpecImpl) target;
	//
	// return RunESCommand.WithException.runWithResult(ESException.class, new Callable<Boolean>() {
	// public Boolean call() throws Exception {
	// return toInternalAPI().merge(
	// primaryVersionSpecImpl.toInternalAPI(),
	// changeConflict,
	// conflictResolver,
	// callback,
	// monitor);
	// }
	// });
	// }

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#mergeBranch(org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec,
	 *      org.eclipse.emf.emfstore.client.changetracking.merging.ConflictResolver,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	// public void mergeBranch(ESPrimaryVersionSpec branchSpec, final ESConflictResolver conflictResolver,
	// final IProgressMonitor monitor) throws ESException {
	//
	// final ESPrimaryVersionSpecImpl primaryVersionSpecImpl = (ESPrimaryVersionSpecImpl) branchSpec;
	//
	// RunESCommand.WithException.run(ESException.class, new Callable<Void>() {
	// public Void call() throws Exception {
	// toInternalAPI().mergeBranch(
	// primaryVersionSpecImpl.toInternalAPI(),
	// conflictResolver,
	// monitor);
	// return null;
	// }
	// });
	// }

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#addToWorkspace(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void addToWorkspace(final IProgressMonitor progressMonitor) {
		RunESCommand.run(new Callable<Void>() {

			public Void call() throws Exception {
				final ProjectSpaceBase projectSpace = (ProjectSpaceBase) ESLocalProjectImpl.this.toInternalAPI();

				final WorkspaceBase workspace = (WorkspaceBase) ESWorkspaceProviderImpl.getInstance()
					.getInternalWorkspace();
				projectSpace.initResources(workspace.getResourceSet());
				workspace.addProjectSpace(projectSpace);
				workspace.save();

				ESWorkspaceProviderImpl.getObserverBus().register(projectSpace);

				return null;
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#shareProject(org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void shareProject(final IProgressMonitor monitor) throws ESException {
		RunESCommand.WithException.run(ESException.class, new Callable<Void>() {
			public Void call() throws Exception {
				toInternalAPI().shareProject(monitor);
				return null;
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#shareProject(org.eclipse.emf.emfstore.client.ESUsersession,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public ESRemoteProject shareProject(final ESUsersession session, final IProgressMonitor monitor)
		throws ESException {

		final ESUsersessionImpl usersessionImpl = (ESUsersessionImpl) session;

		return RunESCommand.WithException.runWithResult(ESException.class, new Callable<ESRemoteProject>() {
			public ESRemoteProject call() throws Exception {
				final ProjectInfo projectInfo = toInternalAPI().shareProject(
					usersessionImpl != null ? usersessionImpl.toInternalAPI() : null,
					monitor);
				return new ESRemoteProjectImpl(getUsersession().toInternalAPI().getServerInfo(), projectInfo);

			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#isShared()
	 */
	public boolean isShared() {
		return toInternalAPI().isShared();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#isApplyingChanges()
	 */
	public boolean isApplyingChanges() {
		return ((ProjectSpaceBase) toInternalAPI()).isApplyingChanges();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#runAfterIncomingChanges(java.lang.Runnable)
	 */
	public void runAfterIncomingChanges(final Runnable work) {
		if (isApplyingChanges()) {
			((ProjectSpaceBase) toInternalAPI()).runAfterIncomingChanges(work);
			return;
		}
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				work.run();
				return null;
			}
		});
	}
	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getUsersession()
	 */
	public ESUsersessionImpl getUsersession() {
		return RunESCommand.runReadOnly(new Callable<ESUsersessionImpl>() {
			public ESUsersessionImpl call() throws Exception {
				if (toInternalAPI().getUsersession() == null) {
					return null;
				}
				return toInternalAPI().getUsersession().toAPI();
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getBaseVersion()
	 */
	public ESPrimaryVersionSpec getBaseVersion() {
		checkIsShared();
		return RunESCommand.runReadOnly(new Callable<ESPrimaryVersionSpec>() {
			public ESPrimaryVersionSpec call() throws Exception {
				final PrimaryVersionSpec baseVersion = toInternalAPI().getBaseVersion();
				return baseVersion != null ? baseVersion.toAPI() : null;
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getLastUpdated()
	 */
	public Date getLastUpdated() {
		checkIsShared();
		return RunESCommand.runReadOnly(new Callable<Date>() {
			public Date call() throws Exception {
				return toInternalAPI().getLastUpdated();
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getRecentLogMessages()
	 */
	public List<String> getRecentLogMessages() {
		checkIsShared();
		return RunESCommand.runReadOnly(new Callable<List<String>>() {
			public List<String> call() throws Exception {
				return toInternalAPI().getOldLogMessages();
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#undoLastOperation()
	 */
	public void undoLastOperation() {
		RunESCommand.run(new ESVoidCallable() {
			@Override
			public void run() {
				toInternalAPI().undoLastOperation();
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#undoLastOperations(int)
	 */
	public void undoLastOperations(final int nrOperations) {
		RunESCommand.run(new ESVoidCallable() {
			@Override
			public void run() {
				toInternalAPI().undoLastOperations(nrOperations);
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#isUpdated()
	 */
	public boolean isUpdated() throws ESException {
		checkIsShared();
		return toInternalAPI().isUpdated();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#watch(ESServerChangeListener)
	 */
	public ESProjectWatch watch(ESServerChangeListener listener) {
		checkIsShared();
		return ((ProjectSpaceBase) toInternalAPI()).watch(listener);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#revert()
	 */
	public void revert() {
		RunESCommand.run(new Callable<Void>() {
			public Void call() throws Exception {
				toInternalAPI().revert();
				return null;
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#save()
	 */
	public void save() {
		RunESCommand.run(new Callable<Void>() {
			public Void call() throws Exception {
				toInternalAPI().save();
				return null;
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#hasUnsavedChanges()
	 */
	public boolean hasUnsavedChanges() {
		return toInternalAPI().hasUnsavedChanges();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#hasUncommitedChanges()
	 */
	public boolean hasUncommitedChanges() {
		return toInternalAPI().isDirty();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getRemoteProject()
	 */
	public ESRemoteProjectImpl getRemoteProject() throws ESException {
		checkIsShared();
		return RunESCommand.WithException.runReadOnly(ESException.class, new Callable<ESRemoteProjectImpl>() {
			public ESRemoteProjectImpl call() throws Exception {
				// TODO OTS only return if server is available
				if (getUsersession() == null || getUsersession().getServer() == null) {
					throw new ESException(Messages.ESLocalProjectImpl_No_Usersession_Found);
				}

				final ProjectInfo projectInfo = org.eclipse.emf.emfstore.internal.server.model.ModelFactory.eINSTANCE
					.createProjectInfo();
				projectInfo.setProjectId(ModelUtil.clone(toInternalAPI().getProjectId()));
				projectInfo.setName(getProjectName());
				projectInfo.setVersion(ModelUtil.clone(toInternalAPI().getBaseVersion()));

				return new ESRemoteProjectImpl(getUsersession().toInternalAPI().getServerInfo(), projectInfo);
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getLocalProjectId()
	 */
	public ESLocalProjectId getLocalProjectId() {
		return RunESCommand.runReadOnly(new Callable<ESLocalProjectId>() {
			public ESLocalProjectId call() throws Exception {
				return new ESLocalProjectIdImpl(toInternalAPI().getIdentifier());
			}
		});
	}

	private void checkIsShared() {
		if (!isShared()) {
			throw new ESProjectNotSharedException();
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESProject#getHistoryInfos(org.eclipse.emf.emfstore.server.model.query.ESHistoryQuery,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public List<ESHistoryInfo> getHistoryInfos(final ESHistoryQuery<? extends ESHistoryQuery<?>> query,
		final IProgressMonitor monitor) throws ESException {
		return copy(getRemoteProject().getHistoryInfos(getUsersession(), query, monitor));
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#beginCompositeOperation()
	 */
	public ESCompositeOperationHandle beginCompositeOperation() {
		return RunESCommand.runWithResult(new Callable<ESCompositeOperationHandle>() {
			public ESCompositeOperationHandle call() throws Exception {
				return toInternalAPI().beginCompositeOperation().toAPI();
			}
		});
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getUncommittedChanges()
	 */
	public List<ESElementChange> getUncommittedChanges() {
		return RunESCommand.runReadOnly(new Callable<List<ESElementChange>>() {
			public List<ESElementChange> call() throws Exception {
				final AbstractChangePackage changes = toInternalAPI().getLocalChangePackage();
				if (changes == null) {
					return Collections.emptyList();
				}
				final ESCloseableIterable<AbstractOperation> operations = changes.operations();
				try {
					return ESElementChangeImpl.of(operations.iterable());
				} finally {
					operations.close();
				}
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#setLinksToOtherResourcesAllowed(boolean)
	 */
	public void setLinksToOtherResourcesAllowed(boolean allowed) {
		((IdEObjectCollectionImpl) toInternalAPI().getProject()).setLinksToOtherResourcesAllowed(allowed);
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getUncommittedOperationCount()
	 */
	public int getUncommittedOperationCount() {
		return RunESCommand.runReadOnly(new Callable<Integer>() {
			public Integer call() throws Exception {
				final AbstractChangePackage changes = toInternalAPI().getLocalChangePackage();
				return changes == null ? 0 : changes.size();
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getUncommittedOperations(int)
	 */
	public List<ESOperation> getUncommittedOperations(final int from) {
		return RunESCommand.runReadOnly(new Callable<List<ESOperation>>() {
			public List<ESOperation> call() throws Exception {
				final AbstractChangePackage changes = toInternalAPI().getLocalChangePackage();
				final List<ESOperation> result = new ArrayList<ESOperation>();
				if (changes == null || changes.size() <= from) {
					return result;
				}
				// from the end, because callers ask for the newest few of what can be a long file
				final int count = changes.size() - Math.max(0, from);
				final ESCloseableIterable<AbstractOperation> operations = changes.reversedOperations();
				try {
					final Iterator<AbstractOperation> newest = operations.iterable().iterator();
					while (result.size() < count && newest.hasNext()) {
						result.add(newest.next().toAPI());
					}
				} finally {
					operations.close();
				}
				Collections.reverse(result);
				return result;
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#canCommitOperations(Collection)
	 */
	public boolean canCommitOperations(final Collection<String> operationIds) {
		return RunESCommand.runReadOnly(new Callable<Boolean>() {
			public Boolean call() throws Exception {
				try {
					new OperationSelection(toInternalAPI().getProject(), toInternalAPI().getLocalChangePackage(),
						operationIds).checkChosenFirst();
					return Boolean.TRUE;
				} catch (final ESDependentOperationsException e) {
					return Boolean.FALSE;
				}
			}
		});
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#commitOperations(Collection, String, ESCommitCallback,
	 *      IProgressMonitor)
	 */
	public ESPrimaryVersionSpec commitOperations(Collection<String> operationIds, String logMessage,
		ESCommitCallback callback, IProgressMonitor monitor) throws ESException {
		checkIsShared();
		// No surrounding command, as in commit.
		return new CommitController((ProjectSpaceBase) toInternalAPI(), logMessage, callback, monitor)
			.setOperations(operationIds).execute().toAPI();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#undoOperations(Collection)
	 */
	public void undoOperations(final Collection<String> operationIds) throws ESDependentOperationsException {
		RunESCommand.WithException.run(ESDependentOperationsException.class, new Callable<Void>() {
			public Void call() throws Exception {
				((ProjectSpaceBase) toInternalAPI()).undoOperations(operationIds);
				return null;
			}
		});
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getCommittedState()
	 */
	public ESObjectContainer<ESModelElementId> getCommittedState() {
		return RunESCommand.runReadOnly(new Callable<ESObjectContainer<ESModelElementId>>() {
			public ESObjectContainer<ESModelElementId> call() throws Exception {
				return new ProjectStateImpl(
					ProjectStates.copyBase(toInternalAPI().getProject(), toInternalAPI().getLocalChangePackage()));
			}
		});
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getAttachments()
	 */
	public ESAttachments getAttachments() {
		return ((ProjectSpaceBase) toInternalAPI()).getAttachments();
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#setUsersession(org.eclipse.emf.emfstore.client.ESUsersession)
	 */
	public void setUsersession(final ESUsersession session) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() throws Exception {
				toInternalAPI().setUsersession(session == null ? null : ((ESUsersessionImpl) session).toInternalAPI());
				return null;
			}
		});
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESLocalProject#getResourceSet()
	 */
	public ResourceSet getResourceSet() {
		return toInternalAPI().getResourceSet();
	}
}
