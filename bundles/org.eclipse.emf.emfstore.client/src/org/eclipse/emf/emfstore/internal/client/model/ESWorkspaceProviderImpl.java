/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Maximilian Koegel, Edgar Mueller - initial API and implementation
 * Johannes Faltermeier - EMFStore specific URI migration
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model;

import java.io.File;
import java.io.IOException;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.notify.Adapter;
import org.eclipse.emf.common.notify.AdapterFactory;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.observer.ESCheckoutObserver;
import org.eclipse.emf.emfstore.client.observer.ESCommitObserver;
import org.eclipse.emf.emfstore.client.observer.ESShareObserver;
import org.eclipse.emf.emfstore.client.observer.ESUpdateObserver;
import org.eclipse.emf.emfstore.client.observer.ESWorkspaceInitObserver;
import org.eclipse.emf.emfstore.client.provider.ESEditingDomainProvider;
import org.eclipse.emf.emfstore.client.sessionprovider.ESAbstractSessionProvider;
import org.eclipse.emf.emfstore.client.util.ESClientURIUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.ESResourceSetProvider;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionElement;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPoint;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPointException;
import org.eclipse.emf.emfstore.common.extensionpoint.ESPriorityComparator;
import org.eclipse.emf.emfstore.internal.client.model.changeTracking.commands.EMFStoreBasicCommandStack;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.SessionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpAdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.HttpConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.WorkspaceImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESWorkspaceImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.client.provider.ClientXMIResourceSetProvider;
import org.eclipse.emf.emfstore.internal.client.startup.ClientHrefMigrator;
import org.eclipse.emf.emfstore.internal.common.ESDisposable;
import org.eclipse.emf.emfstore.internal.common.ESRunnableWrapperProvider;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.observer.ObserverBus;
import org.eclipse.emf.emfstore.server.ESServerURIUtil;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * Controller for workspaces. Different threads can have a different instances associated with them.
 * This is useful in the situation common where the client is a webserver,
 * and different user sessions have different threads associated with them.
 *
 * @author mkoegel
 * @author emueller
 * @author jfaltermeier
 */
public final class ESWorkspaceProviderImpl implements ESWorkspaceProvider, ESCommitObserver, ESUpdateObserver,
	ESShareObserver, ESCheckoutObserver, ESDisposable {

	private static final String WORKSPACE_INIT_EXT_POINT_ID = "org.eclipse.emf.emfstore.client.workspaceInitObserver"; //$NON-NLS-1$

	/**
	 * The workspace bound to each thread. A plain {@link ThreadLocal}, not an inheritable one: a thread created
	 * while a workspace is bound, such as a pool thread, must not keep that workspace for good. Hand a workspace to
	 * another thread with {@link #initRunnable(Runnable)} or {@link #bind(ESWorkspaceProviderImpl)}.
	 */
	private static final ThreadLocal<ESWorkspaceProviderImpl> WS_THREAD_LOCAL = new ThreadLocal<ESWorkspaceProviderImpl>();

	/**
	 * System property that turns on multi-workspace mode: a thread without a bound workspace then gets an error
	 * instead of silently getting the default workspace.
	 */
	public static final String MULTIPLE_WORKSPACES_PROPERTY = "org.eclipse.emf.emfstore.client.multipleWorkspaces"; //$NON-NLS-1$

	/**
	 * Prefix of the URI profile segment of a named workspace. The default workspace uses the configured profile,
	 * such as "default", which never starts with this prefix.
	 */
	public static final String NAMED_PROFILE_PREFIX = "named."; //$NON-NLS-1$

	private static volatile Boolean requireBinding;

	private static final String DEFAULT_WORKSPACE_ID = "default"; //$NON-NLS-1$

	private static ESWorkspaceProviderImpl defaultInstance;
	private String id;

	/** The directory name of a named workspace; <code>null</code> for the default workspace. */
	private final String directoryName;
	private volatile boolean initialized;
	private volatile boolean disposed;
	private final AtomicInteger holders = new AtomicInteger();
	private volatile long lastUsed = System.currentTimeMillis();

	private AdminConnectionManager adminConnectionManager;
	private ConnectionManager connectionManager;
	private EditingDomain editingDomain;
	private ObserverBus observerBus;
	private ResourceSet resourceSet;
	private SessionManager sessionManager;
	private Workspace currentWorkspace;

	/**
	 * Default constructor.
	 */
	public ESWorkspaceProviderImpl() {
		id = StringUtils.EMPTY;
		directoryName = null;
	}

	/**
	 * Constructor that creates an instance with a specific ID.
	 *
	 * @param id
	 *            the workspace identifier for the instance
	 *
	 */
	public ESWorkspaceProviderImpl(String id) {
		this.id = id;
		directoryName = null;
	}

	/**
	 * Creates a named workspace that keeps its files in its own directory.
	 *
	 * @param id the workspace id
	 * @param directoryName the directory name derived from the id
	 */
	ESWorkspaceProviderImpl(String id, String directoryName) {
		this.id = id;
		this.directoryName = directoryName;
	}

	/**
	 * Returns the directory name of a named workspace.
	 *
	 * @return the directory name, or <code>null</code> for the default workspace
	 */
	public String getDirectoryName() {
		return directoryName;
	}

	/**
	 * Returns the profile segment that this workspace's {@code emfstore://workspaces/...} URIs use.
	 *
	 * @return the profile
	 */
	public String getProfile() {
		if (directoryName == null) {
			return ESServerURIUtil.getProfile();
		}
		return NAMED_PROFILE_PREFIX + directoryName;
	}

	/**
	 * Initializes a named workspace once.
	 *
	 * @return <code>false</code> if the workspace has been disposed and cannot be used any more
	 */
	synchronized boolean ensureInitialized() {
		if (disposed) {
			return false;
		}
		if (!initialized) {
			final ESWorkspaceBinding binding = bind(this);
			try {
				initialize();
				notifyPostWorkspaceInitiators();
				// BEGIN SUPRESS CATCH EXCEPTION
			} catch (final RuntimeException e) {
				// END SURPRESS CATCH EXCEPTION
				ModelUtil.logException(Messages.ESWorkspaceProviderImpl_WorkspaceInit_Failed, e);
				disposed = true;
				WorkspaceLocator.remove(this);
				throw e;
			} finally {
				binding.close();
			}
			initialized = true;
		}
		touch();
		return true;
	}

	/**
	 * Binds a workspace to the calling thread until the returned binding is closed, which restores the thread's
	 * previous binding. Use it with try-with-resources around each request or task.
	 *
	 * @param provider the workspace to bind, or <code>null</code> to unbind for the scope
	 * @return the binding
	 */
	public static ESWorkspaceBinding bind(ESWorkspaceProviderImpl provider) {
		final ESWorkspaceProviderImpl previous = WS_THREAD_LOCAL.get();
		set(provider);
		if (provider != null) {
			provider.touch();
		}
		return new ESWorkspaceBinding() {
			private boolean closed;

			public void close() {
				if (!closed) {
					closed = true;
					set(previous);
				}
			}
		};
	}

	private static void set(ESWorkspaceProviderImpl provider) {
		if (provider == null) {
			WS_THREAD_LOCAL.remove();
		} else {
			WS_THREAD_LOCAL.set(provider);
		}
	}

	/**
	 * Returns the workspace bound to the calling thread, without falling back to the default workspace.
	 *
	 * @return the bound workspace, or <code>null</code>
	 */
	public static ESWorkspaceProviderImpl getBoundInstance() {
		return WS_THREAD_LOCAL.get();
	}

	/**
	 * Whether a thread must have a bound workspace. On when the system property
	 * {@value #MULTIPLE_WORKSPACES_PROPERTY} is <code>true</code>, unless set with
	 * {@link #setRequireBinding(Boolean)}.
	 *
	 * @return <code>true</code> in multi-workspace mode
	 */
	public static boolean isRequireBinding() {
		final Boolean value = requireBinding;
		if (value != null) {
			return value;
		}
		return Boolean.getBoolean(MULTIPLE_WORKSPACES_PROPERTY);
	}

	/**
	 * Overrides the system property {@value #MULTIPLE_WORKSPACES_PROPERTY}.
	 *
	 * @param require whether a thread must have a bound workspace, or <code>null</code> to use the property again
	 */
	public static void setRequireBinding(Boolean require) {
		requireBinding = require;
	}

	/**
	 * Returns the workspace that owns the given object: the one whose resource set contains it.
	 *
	 * @param object a workspace, project space, usersession, server info or model element
	 * @return the owning workspace, or <code>null</code> if the object is not in a workspace's resource set
	 */
	public static ESWorkspaceProviderImpl ownerOf(EObject object) {
		EObject current = object;
		while (current != null) {
			final Resource resource = current.eResource();
			if (resource != null && resource.getResourceSet() != null) {
				return ownerOf(resource.getResourceSet());
			}
			current = current.eContainer();
		}
		return null;
	}

	/**
	 * Returns the workspace whose resource set this is.
	 *
	 * @param resourceSet the resource set
	 * @return the owning workspace, or <code>null</code>
	 */
	public static ESWorkspaceProviderImpl ownerOf(ResourceSet resourceSet) {
		if (resourceSet == null) {
			return null;
		}
		for (final Adapter adapter : resourceSet.eAdapters()) {
			if (adapter instanceof OwnerAdapter) {
				return ((OwnerAdapter) adapter).provider;
			}
		}
		return null;
	}

	/**
	 * Returns the workspace that owns the given object, or else the calling thread's workspace.
	 *
	 * @param object the object
	 * @return the workspace
	 */
	public static ESWorkspaceProviderImpl of(EObject object) {
		final ESWorkspaceProviderImpl owner = ownerOf(object);
		return owner != null ? owner : getInstance();
	}

	/**
	 * Returns the profile of the workspace that owns the given resource set, or else of the calling thread's
	 * workspace, or else the default profile.
	 *
	 * @param resourceSet the resource set, may be <code>null</code>
	 * @return the profile
	 */
	public static String profileOf(ResourceSet resourceSet) {
		return profileOrDefault(ownerOf(resourceSet));
	}

	/**
	 * Returns the profile of the workspace that owns the given object, or else of the calling thread's workspace,
	 * or else the default profile.
	 *
	 * @param object the object, may be <code>null</code>
	 * @return the profile
	 */
	public static String profileOf(EObject object) {
		return profileOrDefault(ownerOf(object));
	}

	private static String profileOrDefault(ESWorkspaceProviderImpl owner) {
		final ESWorkspaceProviderImpl provider = owner != null ? owner : WS_THREAD_LOCAL.get();
		return provider != null ? provider.getProfile() : ESServerURIUtil.getProfile();
	}

	/**
	 * Marks a workspace's resource set with its owner.
	 */
	private static final class OwnerAdapter extends AdapterImpl {
		private final ESWorkspaceProviderImpl provider;

		OwnerAdapter(ESWorkspaceProviderImpl provider) {
			this.provider = provider;
		}
	}

	/**
	 * Records that a session uses this workspace. A workspace that a session holds is never disposed by
	 * {@link WorkspaceLocator#disposeUnused(long)}.
	 *
	 * @return this workspace
	 */
	public ESWorkspaceProviderImpl retain() {
		holders.incrementAndGet();
		touch();
		return this;
	}

	/**
	 * Records that a session no longer uses this workspace. The workspace stays open until
	 * {@link WorkspaceLocator#disposeUnused(long)} disposes it.
	 */
	public void release() {
		for (;;) {
			final int current = holders.get();
			if (current == 0 || holders.compareAndSet(current, current - 1)) {
				break;
			}
		}
		touch();
	}

	/**
	 * Returns how many sessions hold this workspace.
	 *
	 * @return the number of sessions
	 */
	public int getHolderCount() {
		return holders.get();
	}

	/**
	 * Returns when this workspace was last bound, retained or released.
	 *
	 * @return the time in milliseconds
	 */
	public long getLastUsed() {
		return lastUsed;
	}

	private void touch() {
		lastUsed = System.currentTimeMillis();
	}

	/**
	 * Disposes this workspace if no session holds it and it has not been used for the given time.
	 *
	 * @param idleMillis the idle time
	 * @return <code>true</code> if it was disposed
	 */
	synchronized boolean disposeIfUnused(long idleMillis) {
		if (disposed || holders.get() > 0 || System.currentTimeMillis() - lastUsed < idleMillis) {
			return false;
		}
		dispose();
		return true;
	}

	/**
	 * This method is used by {@link org.eclipse.emf.emfstore.internal.client.common.ScopedWorkspaceThreadPoolExecutor
	 * ScopedWorkspaceThreadPoolExecutor} which acts as a customized threadpool.
	 * When behavior is run in a
	 * {@link org.eclipse.emf.emfstore.internal.client.common.ScopedWorkspaceThreadPoolExecutor
	 * ScopedWorkspaceThreadPoolExecutor}, the pool
	 * first ensures that the thread local ESWorkspaceProviderImpl is taken from the thread that called for
	 * behavior to be run in the threadpool, and then set as the
	 * threadlocal instance for the thread running in the behavior in the threadpool.
	 *
	 *
	 * @param runnable
	 *            the {@link Runnable} to be executed in the context of the current workspace
	 *
	 * @return the updated {@link Runnable} that accordingly sets the workspace
	 */
	public static Runnable initRunnable(final Runnable runnable) {
		final ESWorkspaceProviderImpl ws = WS_THREAD_LOCAL.get();
		return ESRunnableWrapperProvider.getInstance().embedInContext(new Runnable() {
			public void run() {
				final ESWorkspaceBinding binding = bind(ws);
				try {
					runnable.run();
				} finally {
					binding.close();
				}
			}
		});
	}

	/**
	 * @return the name
	 */
	public String getName() {
		return id;
	}

	/**
	 * @param name the name to set
	 */
	public void setName(String name) {
		id = name;
	}

	/**
	 * This method retrieves the instance of ESWorkspaceProviderImpl associated with this thread.
	 * If there is not yet an associated instance, and no default instance then an instance
	 * is created and associated with the calling thread.
	 *
	 * @return the WorkspaceProvider for this thread
	 */
	public static ESWorkspaceProviderImpl getInstance() {
		final ESWorkspaceProviderImpl bound = WS_THREAD_LOCAL.get();
		if (bound != null) {
			return bound;
		}
		if (isRequireBinding()) {
			throw new IllegalStateException(MessageFormat.format(
				"No EMFStore workspace is bound to thread \"{0}\". In multi-workspace mode, bind one with ESWorkspaceProviderImpl.bind(...) or pass work to other threads with initRunnable(...).", //$NON-NLS-1$
				Thread.currentThread().getName()));
		}
		return getDefaultInstance();
	}

	private static synchronized ESWorkspaceProviderImpl getDefaultInstance() {
		if (defaultInstance == null) {
			final ESWorkspaceProviderImpl created = new ESWorkspaceProviderImpl(DEFAULT_WORKSPACE_ID);
			// the default workspace's own init code must find it, also in multi-workspace mode
			final ESWorkspaceBinding binding = bind(created);
			try {
				created.initialize();
				// BEGIN SUPRESS CATCH EXCEPTION
			} catch (final RuntimeException e) {
				// END SURPRESS CATCH EXCEPTION
				ModelUtil.logException(Messages.ESWorkspaceProviderImpl_WorkspaceInit_Failed, e);
				binding.close();
				throw e;
			}
			defaultInstance = created;
			try {
				// notify post workspace observers
				created.notifyPostWorkspaceInitiators();
			} finally {
				binding.close();
			}
		}
		return defaultInstance;
	}

	/**
	 * This method retrieves the workspace provider instance associated with the given ID.
	 * If there is not yet an associated workspace with the given ID, then an instance
	 * is created and associated with the calling thread.
	 *
	 * @param workspaceProviderId
	 *            the workspace identifier, for example a user name
	 * @return the WorkspaceProvider associated this workspaceIdentifier, now bound to the calling thread
	 */
	public static ESWorkspaceProviderImpl getInstance(String workspaceProviderId) {
		final ESWorkspaceProviderImpl ws = WorkspaceLocator.getWorkspaceById(workspaceProviderId);
		// binds the calling thread, as callers expect; prefer bind(...) to scope the binding
		set(ws);
		return ws;
	}

	/**
	 * Removes a workspace that is no longer needed: unbinds it from the calling thread and disposes it, unless a
	 * session still holds it (see {@link #retain()}). The workspace's files stay on disk.
	 *
	 * @param token the workspace id
	 */
	public static void removeInstance(String token) {
		final ESWorkspaceProviderImpl ws = WorkspaceLocator.find(token);
		if (ws != null && WS_THREAD_LOCAL.get() == ws) {
			WS_THREAD_LOCAL.remove();
		}
		if (ws != null) {
			ws.disposeIfUnused(0);
		}
	}

	/**
	 * Initialize the Workspace Manager.
	 */
	public static synchronized void init() {
		getInstance();
	}

	/**
	 * Retrieve the editing domain.
	 *
	 * @return the workspace editing domain
	 */
	public EditingDomain getEditingDomain() {
		if (editingDomain == null && directoryName == null) {
			ESWorkspaceProviderImpl.getInstance();
		}
		return editingDomain;
	}

	/**
	 * Sets the EditingDomain.
	 *
	 * @param editingDomain
	 *            new domain.
	 */
	public void setEditingDomain(EditingDomain editingDomain) {
		this.editingDomain = editingDomain;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.ESDisposable#dispose()
	 */
	public synchronized void dispose() {
		if (disposed) {
			return;
		}
		final ESWorkspaceBinding binding = bind(this);
		try {
			if (currentWorkspace != null) {
				if (directoryName != null) {
					logoutSessions();
				}
				final boolean saveFirst = directoryName != null;
				RunESCommand.run(new Callable<Void>() {
					public Void call() throws Exception {
						if (saveFirst) {
							// a named workspace is opened again from disk by the user's next session
							for (final ProjectSpace projectSpace : currentWorkspace.getProjectSpaces()) {
								projectSpace.save();
							}
							currentWorkspace.save();
						}
						((WorkspaceImpl) currentWorkspace).dispose();
						return null;
					}
				});
				if (observerBus != null) {
					observerBus.unregister(this);
				}
				currentWorkspace = null;
			}
			if (directoryName != null) {
				releaseResources();
			}
		} finally {
			binding.close();
			if (directoryName != null) {
				// a named workspace is gone for good; the default one can be loaded again
				disposed = true;
				WorkspaceLocator.remove(this);
				if (WS_THREAD_LOCAL.get() == this) {
					WS_THREAD_LOCAL.remove();
				}
			}
		}
	}

	private void logoutSessions() {
		for (final Usersession usersession : new ArrayList<Usersession>(currentWorkspace.getUsersessions())) {
			if (usersession.getSessionId() == null) {
				continue;
			}
			try {
				connectionManager.logout(usersession.getSessionId());
				// BEGIN SUPRESS CATCH EXCEPTION
			} catch (final Exception e) {
				// END SURPRESS CATCH EXCEPTION
				WorkspaceUtil.logWarning("Could not log out a session of workspace " + id, e); //$NON-NLS-1$
			}
		}
	}

	private void releaseResources() {
		final ResourceSet set = resourceSet;
		final EditingDomain domain = editingDomain;
		if (set != null) {
			RunESCommand.run(new Callable<Void>() {
				public Void call() throws Exception {
					for (final Resource resource : new ArrayList<Resource>(set.getResources())) {
						resource.unload();
					}
					set.getResources().clear();
					return null;
				}
			});
		}
		if (domain != null && domain.getCommandStack() != null) {
			domain.getCommandStack().flush();
		}
		final ESEditingDomainProvider domainProvider = getDomainProvider();
		if (domainProvider != null && domain != null) {
			domainProvider.disposeEditingDomain(domain);
		}
		resourceSet = null;
		editingDomain = null;
	}

	/**
	 * Whether this workspace is disposed. A disposed named workspace cannot be used any more; the default workspace
	 * is loaded again on its next use.
	 *
	 * @return {@code true} if the current workspace is disposed, {@code false} otherwise
	 */
	public boolean isDisposed() {
		return disposed || currentWorkspace == null;
	}

	/**
	 * (Re-)Initializes the workspace. Loads workspace from persistent storage
	 * if present. There is always one current Workspace.
	 */
	public void load() {
		final ESExtensionPoint extensionPoint = new ESExtensionPoint(
			"org.eclipse.emf.emfstore.client.resourceSetProvider", //$NON-NLS-1$
			true, new ESPriorityComparator("priority", true)); //$NON-NLS-1$

		final ESResourceSetProvider resourceSetProvider = extensionPoint.getElementWithHighestPriority().getClass(
			"class", //$NON-NLS-1$
			ESResourceSetProvider.class);

		resourceSet = resourceSetProvider.getResourceSet();
		resourceSet.eAdapters().add(new OwnerAdapter(this));

		// register an editing domain on the resource
		setEditingDomain(createEditingDomain(resourceSet));

		final URI workspaceURI = ESClientURIUtil.createWorkspaceURI(getProfile());
		final Workspace workspace;
		final Resource resource;

		// finish or discard saves of project spaces that a crash interrupted, before any of their files are read
		final URI normalizedWorkspaceURI = resourceSet.getURIConverter().normalize(workspaceURI);
		if (normalizedWorkspaceURI.isFile()) {
			final File workspaceDirectory = new File(normalizedWorkspaceURI.toFileString()).getAbsoluteFile()
				.getParentFile();
			if (workspaceDirectory != null) {
				AtomicFileGroup.recoverSubdirectories(workspaceDirectory);
			}
		}

		if (!resourceSet.getURIConverter().exists(workspaceURI, null)) {
			workspace = createNewWorkspace(resourceSet, workspaceURI);
		} else {
			// hrefs are persisted differently in 1.1+ in comparison to 1.0
			// migrate, if needed, before loading
			if (resourceSetProvider instanceof ClientXMIResourceSetProvider && directoryName == null) {
				if (!new ClientHrefMigrator().migrate()) {
					throw new RuntimeException(Messages.ESWorkspaceProviderImpl_Migration_Failed);
				}
			}

			// file exists, load it,
			// check if a migration is needed
			migrateModelIfNeeded(resourceSet);

			resource = resourceSet.createResource(workspaceURI);

			try {
				resource.load(ModelUtil.getResourceLoadOptions());
			} catch (final IOException e) {
				WorkspaceUtil.logException(Messages.ESWorkspaceProviderImpl_Workspace_Loading_Failed, e);
			}

			final EList<EObject> directContents = resource.getContents();
			workspace = (Workspace) directContents.get(0);
		}

		workspace.setResourceSet(resourceSet);

		RunESCommand.run(new Callable<Void>() {
			public Void call() throws Exception {
				workspace.init();
				return null;
			}
		});

		currentWorkspace = workspace;

		getObserverBus().register(this);
	}

	/**
	 * Flushes the command stack.
	 */
	public void flushCommandStack() {
		getEditingDomain().getCommandStack().flush();
	}

	// public void migrate(String absoluteFilename) {
	// FIXME JF
	// final URI projectURI = URI.createFileURI(absoluteFilename);
	//
	// final List<URI> modelURIs = new ArrayList<URI>();
	// modelURIs.add(projectURI);
	//
	// final ModelVersion workspaceModelVersion = getWorkspaceModelVersion();
	// if (!EMFStoreMigratorUtil.isMigratorAvailable()) {
	// ModelUtil.logWarning("No Migrator available to migrate imported file");
	// return;
	// }
	//
	// try {
	// EMFStoreMigratorUtil.getEMFStoreMigrator().migrate(modelURIs, workspaceModelVersion.getReleaseNumber() - 1,
	// new NullProgressMonitor());
	// } catch (final EMFStoreMigrationException e) {
	// WorkspaceUtil.logWarning("The migration of the project in the file " + absoluteFilename + " failed!", e);
	// }
	// }

	/**
	 * Get the admin connection manager. Return the admin connection manager for
	 * this workspace.
	 *
	 * @return the connectionManager
	 */
	public AdminConnectionManager getAdminConnectionManager() {
		return adminConnectionManager;
	}

	/**
	 * Set the admin connection manager.
	 *
	 * @param adminConnectionManager
	 *            the new {@link AdminConnectionManager} to be set
	 */
	public void setAdminConnectionManager(AdminConnectionManager adminConnectionManager) {
		this.adminConnectionManager = adminConnectionManager;
	}

	/**
	 * Retrieve the project space for a model element.
	 *
	 * @param modelElement
	 *            the model element
	 * @return the project space
	 */
	public static ProjectSpace getProjectSpace(EObject modelElement) {

		if (modelElement == null) {
			throw new IllegalArgumentException(Messages.ESWorkspaceProviderImpl_ModelElement_Is_Null);
		} else if (modelElement instanceof ProjectSpace) {
			return (ProjectSpace) modelElement;
		}

		final Project project = ModelUtil.getProject(modelElement);

		if (project == null) {
			throw new IllegalArgumentException(MessageFormat.format(
				Messages.ESWorkspaceProviderImpl_ModelElement_Has_No_Project, modelElement));
		}
		return getProjectSpace(project);
	}

	/**
	 * Retrieve the project space for a project.
	 *
	 * @param project
	 *            the project
	 * @return the project space
	 */
	public static ProjectSpace getProjectSpace(Project project) {
		if (project == null) {
			throw new IllegalArgumentException(Messages.ESWorkspaceProviderImpl_Project_Is_Null);
		}
		// check if my container is a project space
		if (ModelPackage.eINSTANCE.getProjectSpace().isInstance(project.eContainer())) {
			return (ProjectSpace) project.eContainer();
		}

		throw new IllegalStateException(Messages.ESWorkspaceProviderImpl_Project_Not_Contained_By_ProjectSpace);
	}

	/**
	 * Returns the {@link ObserverBus}.
	 *
	 * @return observer bus
	 */
	public static ObserverBus getObserverBus() {
		return getInstance().observerBus;
	}

	/**
	 * Returns the {@link SessionManager}.
	 *
	 * @return session manager
	 */
	public SessionManager getSessionManager() {

		return sessionManager;
	}

	/**
	 * Get the current workspace. There is always one current workspace.
	 *
	 * @return the workspace
	 */
	public ESWorkspaceImpl getWorkspace() {
		return RunESCommand.runWithResult(new Callable<ESWorkspaceImpl>() {
			public ESWorkspaceImpl call() throws Exception {
				return getInternalWorkspace().toAPI();
			}
		});
	}

	/**
	 * Returns the internal workspace.
	 *
	 * @return the workspace
	 */
	public Workspace getInternalWorkspace() {
		if (disposed) {
			throw new IllegalStateException("The EMFStore workspace " + id + " has been disposed."); //$NON-NLS-1$ //$NON-NLS-2$
		}
		if (currentWorkspace == null) {
			load();
		}

		return currentWorkspace;
	}

	/**
	 * Get the connection manager. Return the connection manager for this
	 * workspace.
	 *
	 * @return the connectionManager
	 */
	public ConnectionManager getConnectionManager() {

		return connectionManager;
	}

	/**
	 * Set the connectionmanager.
	 *
	 * @param manager
	 *            connection manager.
	 */
	public void setConnectionManager(ConnectionManager manager) {
		connectionManager = manager;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see ESWorkspaceProvider#setSessionProvider(ESAbstractSessionProvider)
	 */
	public void setSessionProvider(ESAbstractSessionProvider sessionProvider) {
		getSessionManager().setSessionProvider(sessionProvider);
	}

	/**
	 * Initializes the workspace.
	 */
	void initialize() {
		observerBus = new ObserverBus();
		connectionManager = initConnectionManager();
		adminConnectionManager = initAdminConnectionManager();
		sessionManager = new SessionManager(this);
		load();
	}

	/**
	 * Notifies all {@link ESWorkspaceInitObserver} that the workspace initialization is complete.
	 */
	void notifyPostWorkspaceInitiators() {
		final List<ESExtensionElement> extensionElements = new ESExtensionPoint(WORKSPACE_INIT_EXT_POINT_ID, true)
			.getExtensionElements();
		for (final ESExtensionElement element : extensionElements) {
			try {
				element
					.getClass("class", ESWorkspaceInitObserver.class) //$NON-NLS-1$
					.workspaceInitComplete(currentWorkspace.toAPI());
			} catch (final ESExtensionPointException e) {
				WorkspaceUtil.logException(e.getMessage(), e);
			}
		}
	}

	/**
	 * Initialize the connection manager of the workspace. The connection
	 * manager connects the workspace with EMFStore.
	 *
	 * @return the connection manager
	 */
	private ConnectionManager initConnectionManager() {
		KeyStoreManager.getInstance().setupKeys();
		return new HttpConnectionManager();
	}

	/**
	 * Initialize the connection manager of the workspace. The connection
	 * manager connects the workspace with the emf store.
	 *
	 * @return the admin connection manager
	 * @generated NOT
	 */
	private AdminConnectionManager initAdminConnectionManager() {
		return new HttpAdminConnectionManager();
	}

	private EditingDomain createEditingDomain(ResourceSet resourceSet) {
		final ESEditingDomainProvider domainProvider = getDomainProvider();
		if (domainProvider != null) {
			return domainProvider.getEditingDomain(resourceSet);
		}

		AdapterFactory adapterFactory = new ComposedAdapterFactory(
			ComposedAdapterFactory.Descriptor.Registry.INSTANCE);

		adapterFactory = new ComposedAdapterFactory(new AdapterFactory[] { adapterFactory,
			new ReflectiveItemProviderAdapterFactory() });

		final AdapterFactoryEditingDomain domain = new AdapterFactoryEditingDomain(adapterFactory,
			new EMFStoreBasicCommandStack(), resourceSet);
		resourceSet.eAdapters().add(new AdapterFactoryEditingDomain.EditingDomainProvider(domain));
		return domain;
	}

	private ESEditingDomainProvider getDomainProvider() {
		// TODO EXPT PRIO
		return new ESExtensionPoint("org.eclipse.emf.emfstore.client.editingDomainProvider") //$NON-NLS-1$
			.getClass("class", //$NON-NLS-1$
				ESEditingDomainProvider.class);
	}

	private Workspace createNewWorkspace(ResourceSet resourceSet, URI fileURI) {
		final Workspace workspace;
		final Resource resource;
		// no workspace content found, create a workspace
		resource = resourceSet.createResource(fileURI);
		workspace = ModelFactory.eINSTANCE.createWorkspace();
		workspace.getServerInfos().addAll(Configuration.getClientBehavior().getDefaultServerInfos());
		final EList<Usersession> usersessions = workspace.getUsersessions();
		for (final ServerInfo serverInfo : workspace.getServerInfos()) {
			final Usersession lastUsersession = serverInfo.getLastUsersession();
			if (lastUsersession != null) {
				usersessions.add(lastUsersession);
			}
		}

		new EMFStoreCommand() {
			@Override
			protected void doRun() {
				resource.getContents().add(workspace);
			}
		}.run(true);

		try {
			resource.save(ModelUtil.getResourceSaveOptions());
		} catch (final IOException e) {
			WorkspaceUtil.logException(
				Messages.ESWorkspaceProviderImpl_Create_Workspace_Failed
					+ Configuration.getFileInfo().getWorkspaceDirectory(),
				e);
		}
		return workspace;
	}

	private void migrateModelIfNeeded(ResourceSet resourceSet) {
		// FIXME JF: currently we will only support server side migration

		// EMFStoreMigrator migrator = null;
		// try {
		// migrator = EMFStoreMigratorUtil.getEMFStoreMigrator();
		// } catch (final EMFStoreMigrationException e2) {
		// WorkspaceUtil.logWarning(e2.getMessage(), null);
		// return;
		// }
		//
		// for (final List<URI> curModels : getPhysicalURIsForMigration()) {
		// // TODO logging?
		// if (!migrator.canHandle(curModels)) {
		// return;
		// }
		//
		// if (!migrator.needsMigration(curModels)) {
		// return;
		// }
		//
		// try {
		// migrator.migrate(curModels, new NullProgressMonitor());
		// } catch (final EMFStoreMigrationException e) {
		// WorkspaceUtil.logException(MessageFormat.format(
		// Messages.ESWorkspaceProviderImpl_Migration_Of_Project_Failed, curModels.get(0)), e);
		// }
		// }
	}

	private List<List<URI>> getPhysicalURIsForMigration() {
		final ESExtensionPoint extensionPoint = new ESExtensionPoint(
			"org.eclipse.emf.emfstore.client.resourceSetProvider", //$NON-NLS-1$
			true, new ESPriorityComparator("priority", true)); //$NON-NLS-1$

		final ESResourceSetProvider resourceSetProvider = extensionPoint.getElementWithHighestPriority().getClass(
			"class", //$NON-NLS-1$
			ESResourceSetProvider.class);

		final ResourceSet migrationResourceSet = resourceSetProvider.getResourceSet();
		final Resource resource = migrationResourceSet.createResource(ESClientURIUtil.createWorkspaceURI());

		try {
			resource.load(ModelUtil.getResourceLoadOptions());
		} catch (final IOException e) {
			WorkspaceUtil.logException(Messages.ESWorkspaceProviderImpl_Workspace_Loading_Failed, e);
		}

		final List<List<URI>> physicalURIs = new ArrayList<List<URI>>();

		final EList<EObject> directContents = resource.getContents();
		final Workspace workspace = (Workspace) directContents.get(0);
		for (final ProjectSpace ps : workspace.getProjectSpaces()) {
			final List<URI> uris = new ArrayList<URI>();
			final URI projectURI = migrationResourceSet.getURIConverter().normalize(
				ps.getProject().eResource().getURI());
			final URI operationsURI = migrationResourceSet.getURIConverter()
				.normalize(ps.getLocalChangePackage().eResource().getURI());
			uris.add(projectURI);
			uris.add(operationsURI);
			physicalURIs.add(uris);
		}
		return physicalURIs;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESCheckoutObserver#checkoutDone(org.eclipse.emf.emfstore.client.ESLocalProject)
	 */
	public void checkoutDone(ESLocalProject project) {
		flushCommandStack();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESShareObserver#shareDone(org.eclipse.emf.emfstore.client.ESLocalProject)
	 */
	public void shareDone(ESLocalProject localProject) {
		flushCommandStack();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESUpdateObserver#inspectChanges(org.eclipse.emf.emfstore.client.ESLocalProject,
	 *      java.util.List, org.eclipse.core.runtime.IProgressMonitor)
	 */
	public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changePackages,
		IProgressMonitor monitor) {
		return true;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESUpdateObserver#updateCompleted(org.eclipse.emf.emfstore.client.ESLocalProject,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void updateCompleted(ESLocalProject project, IProgressMonitor monitor) {
		// with the history kept, the update has already cut it where its undo would be unsafe
		if (!Configuration.getClientBehavior().isKeepUndoAcrossSync()) {
			flushCommandStack();
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESCommitObserver#inspectChanges(org.eclipse.emf.emfstore.client.ESLocalProject,
	 *      org.eclipse.emf.emfstore.server.model.ESChangePackage, org.eclipse.core.runtime.IProgressMonitor)
	 */
	public boolean inspectChanges(ESLocalProject project, ESChangePackage changePackage, IProgressMonitor monitor) {
		return true;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESCommitObserver#commitCompleted(org.eclipse.emf.emfstore.client.ESLocalProject,
	 *      org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void commitCompleted(ESLocalProject project, ESPrimaryVersionSpec newRevision, IProgressMonitor monitor) {
		// with the history kept, the update has already cut it where its undo would be unsafe
		if (!Configuration.getClientBehavior().isKeepUndoAcrossSync()) {
			flushCommandStack();
		}
	}
}