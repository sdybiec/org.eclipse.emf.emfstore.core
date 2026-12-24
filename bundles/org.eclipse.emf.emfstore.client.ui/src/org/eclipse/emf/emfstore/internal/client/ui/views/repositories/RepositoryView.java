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
package org.eclipse.emf.emfstore.internal.client.ui.views.repositories;

import java.text.MessageFormat;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.commands.IExecutionListener;
import org.eclipse.core.commands.NotHandledException;
import org.eclipse.core.commands.common.CommandException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.observer.ESLoginObserver;
import org.eclipse.emf.emfstore.client.observer.ESLogoutObserver;
import org.eclipse.emf.emfstore.client.observer.ESShareObserver;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.ModelPackage;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.client.model.Usersession;
import org.eclipse.emf.emfstore.internal.client.model.Workspace;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.client.ui.Activator;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.ProjectInfo;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.resource.LocalResourceManager;
import org.eclipse.jface.resource.ResourceManager;
import org.eclipse.jface.viewers.IElementComparer;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.jface.viewers.ViewerComparator;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.part.ViewPart;

/**
 * Shows the known servers and the projects on them. The commands in the context menu are contributed in the plugin.xml.
 * The view only talks to a server with an existing session and in the background, so it never blocks the workbench and
 * never asks for a password by itself.
 */
public class RepositoryView extends ViewPart implements ESLoginObserver, ESLogoutObserver, ESShareObserver {

	/** The id of the view, which other plug-ins may contribute commands to. */
	public static final String ID = "org.eclipse.emf.emfstore.client.ui.views.RepositoryView"; //$NON-NLS-1$

	private static final String COMMANDS = "org.eclipse.emf.emfstore.client.ui.repositorybrowser."; //$NON-NLS-1$

	private final Map<ServerInfo, String> messages = new HashMap<ServerInfo, String>();
	private final Map<ServerInfo, Job> loading = new HashMap<ServerInfo, Job>();
	private final AdapterImpl serverListener = new AdapterImpl() {
		@Override
		public void notifyChanged(Notification notification) {
			if (notification.getFeature() == ModelPackage.Literals.WORKSPACE__SERVER_INFOS) {
				refreshLater(false);
			}
		}
	};
	private final IExecutionListener commandListener = new CommandListener();

	private Workspace workspace;
	private Display display;
	private TreeViewer viewer;

	@Override
	public void createPartControl(Composite parent) {
		display = parent.getDisplay();
		workspace = ESWorkspaceProviderImpl.getInstance().getInternalWorkspace();
		viewer = new TreeViewer(parent, SWT.SINGLE | SWT.H_SCROLL | SWT.V_SCROLL);
		viewer.setContentProvider(new RepositoryContentProvider());
		viewer.setLabelProvider(new RepositoryLabelProvider());
		viewer.setComparator(new ViewerComparator());
		viewer.setComparer(new ProjectComparer());
		viewer.addDoubleClickListener(event -> open(((IStructuredSelection) event.getSelection()).getFirstElement()));

		final MenuManager menu = new MenuManager();
		menu.add(new Separator(IWorkbenchActionConstants.MB_ADDITIONS));
		viewer.getControl().setMenu(menu.createContextMenu(viewer.getControl()));
		getSite().registerContextMenu(menu, viewer);
		getSite().setSelectionProvider(viewer);

		final Action refresh = new Action(Messages.RepositoryView_Refresh,
			Activator.getImageDescriptor("icons/refresh.png")) { //$NON-NLS-1$
			@Override
			public void run() {
				refresh(true);
			}
		};
		getViewSite().getActionBars().getToolBarManager().add(refresh);

		viewer.setInput(workspace);
		workspace.eAdapters().add(serverListener);
		ESWorkspaceProviderImpl.getObserverBus().register(this);
		getSite().getService(ICommandService.class).addExecutionListener(commandListener);
		refresh(true);
	}

	@Override
	public void dispose() {
		if (workspace != null) {
			workspace.eAdapters().remove(serverListener);
			ESWorkspaceProviderImpl.getObserverBus().unregister(this);
			getSite().getService(ICommandService.class).removeExecutionListener(commandListener);
		}
		for (final Job job : loading.values()) {
			job.cancel();
		}
		super.dispose();
	}

	@Override
	public void setFocus() {
		viewer.getControl().setFocus();
	}

	private void open(Object element) {
		if (element instanceof String) {
			// a message below a server
			final Object parent = viewer.getTree().getSelectionCount() == 1
				&& viewer.getTree().getSelection()[0].getParentItem() != null
					? viewer.getTree().getSelection()[0].getParentItem().getData()
					: null;
			if (parent instanceof ServerInfo) {
				viewer.setSelection(new StructuredSelection(parent));
				open(parent);
			}
		} else if (element instanceof ServerInfo && !isLoggedIn((ServerInfo) element)) {
			try {
				getSite().getService(IHandlerService.class).executeCommand(COMMANDS + "Login", null); //$NON-NLS-1$
			} catch (final CommandException ex) {
				WorkspaceUtil.logException(ex.getMessage(), ex);
			}
		} else if (element instanceof ServerInfo) {
			viewer.setExpandedState(element, !viewer.getExpandedState(element));
		}
	}

	private static boolean isLoggedIn(ServerInfo server) {
		return server.getLastUsersession() != null && server.getLastUsersession().isLoggedIn();
	}

	// ---- what the server holds

	/* may be called by any thread */
	private void refreshLater(final boolean load) {
		if (!display.isDisposed()) {
			display.asyncExec(() -> refresh(load));
		}
	}

	private void refresh(boolean load) {
		if (viewer.getControl().isDisposed()) {
			return;
		}
		messages.keySet().retainAll(workspace.getServerInfos());
		if (load) {
			for (final ServerInfo server : workspace.getServerInfos()) {
				load(server);
			}
		}
		viewer.refresh();
	}

	private void load(final ServerInfo server) {
		final Job previous = loading.remove(server);
		if (previous != null) {
			previous.cancel();
		}
		if (!isLoggedIn(server)) {
			messages.put(server, Messages.RepositoryView_NotLoggedIn);
			return;
		}
		if (server.getProjectInfos().isEmpty() || messages.containsKey(server)) {
			messages.put(server, Messages.RepositoryView_Loading);
		}
		final ConnectionManager connection = ESWorkspaceProviderImpl.getInstance().getConnectionManager();
		final SessionId session = ModelUtil.clone(server.getLastUsersession().getSessionId());
		final Job job = new Job(MessageFormat.format(Messages.RepositoryView_LoadingFrom, server.getName())) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				List<ProjectInfo> projects = null;
				String problem = null;
				// BEGIN SUPRESS CATCH EXCEPTION
				try {
					projects = connection.getProjectList(session);
				} catch (final ESException | RuntimeException ex) {
					// END SUPRESS CATCH EXCEPTION
					problem = MessageFormat.format(Messages.RepositoryView_LoadingFailed, ex.getMessage());
				}
				if (!monitor.isCanceled() && !display.isDisposed()) {
					final List<ProjectInfo> loaded = projects;
					final String message = problem;
					display.asyncExec(() -> show(server, this, loaded, message));
				}
				return Status.OK_STATUS;
			}
		};
		loading.put(server, job);
		job.schedule();
	}

	private void show(final ServerInfo server, Job job, final List<ProjectInfo> projects, String problem) {
		if (viewer.getControl().isDisposed() || loading.get(server) != job) {
			return;
		}
		loading.remove(server);
		final boolean first = messages.containsKey(server);
		if (projects == null) {
			messages.put(server, problem);
		} else {
			messages.remove(server);
			new EMFStoreCommand() {
				@Override
				protected void doRun() {
					// the commands find the server of a project as its container
					server.getProjectInfos().clear();
					server.getProjectInfos().addAll(projects);
				}
			}.run(false);
		}
		viewer.refresh();
		if (first) {
			viewer.setExpandedState(server, true);
		}
	}

	/**
	 * {@inheritDoc}
	 */
	public void loginCompleted(ESUsersession session) {
		refreshLater(true);
	}

	/**
	 * {@inheritDoc}
	 */
	public void logoutCompleted(ESUsersession session) {
		refreshLater(true);
	}

	/**
	 * {@inheritDoc}
	 */
	public void shareDone(ESLocalProject localProject) {
		refreshLater(true);
	}

	/** Shows the effect of the commands in the context menu. */
	private final class CommandListener implements IExecutionListener {

		public void postExecuteSuccess(String commandId, Object returnValue) {
			if (commandId.startsWith(COMMANDS)) {
				refreshLater(true);
			}
		}

		public void postExecuteFailure(String commandId, ExecutionException exception) {
			postExecuteSuccess(commandId, null);
		}

		public void notHandled(String commandId, NotHandledException exception) {
			// nothing happened
		}

		public void preExecute(String commandId, ExecutionEvent event) {
			// nothing happened yet
		}
	}

	/** The servers, the projects, and messages in their place. */
	private final class RepositoryContentProvider implements ITreeContentProvider {

		public Object[] getElements(Object input) {
			return workspace.getServerInfos().isEmpty() ? new Object[] { Messages.RepositoryView_NoServers }
				: workspace.getServerInfos().toArray();
		}

		public Object[] getChildren(Object parent) {
			if (!(parent instanceof ServerInfo)) {
				return new Object[0];
			}
			final ServerInfo server = (ServerInfo) parent;
			if (messages.containsKey(server)) {
				return new Object[] { messages.get(server) };
			}
			return server.getProjectInfos().isEmpty() ? new Object[] { Messages.RepositoryView_NoProjects }
				: server.getProjectInfos().toArray();
		}

		public Object getParent(Object element) {
			return element instanceof ProjectInfo ? ((ProjectInfo) element).eContainer() : null;
		}

		public boolean hasChildren(Object element) {
			return element instanceof ServerInfo;
		}

		@Override
		public void inputChanged(Viewer changed, Object oldInput, Object newInput) {
			// the view refreshes itself
		}

		@Override
		public void dispose() {
			// nothing to dispose
		}
	}

	/** Names and icons. */
	private final class RepositoryLabelProvider extends LabelProvider {

		private final ResourceManager images = new LocalResourceManager(JFaceResources.getResources());

		@Override
		public String getText(Object element) {
			if (element instanceof ServerInfo) {
				final ServerInfo server = (ServerInfo) element;
				final String address = server.getUrl() + ':' + server.getPort();
				final String name = server.getName() == null || server.getName().isEmpty() ? address
					: server.getName() + " [" + address + ']'; //$NON-NLS-1$
				final Usersession session = server.getLastUsersession();
				return isLoggedIn(server)
					? MessageFormat.format(Messages.RepositoryView_LoggedInAs, name, session.getUsername())
					: name;
			} else if (element instanceof ProjectInfo) {
				final ProjectInfo project = (ProjectInfo) element;
				return isCheckedOut(project)
					? MessageFormat.format(Messages.RepositoryView_CheckedOut, project.getName())
					: project.getName();
			}
			return super.getText(element);
		}

		private boolean isCheckedOut(ProjectInfo project) {
			for (final ProjectSpace projectSpace : workspace.getProjectSpaces()) {
				if (project.getProjectId().equals(projectSpace.getProjectId())) {
					return true;
				}
			}
			return false;
		}

		@Override
		public Image getImage(Object element) {
			if (element instanceof ServerInfo) {
				return images.create(Activator.getImageDescriptor("icons/ServerInfo.gif")); //$NON-NLS-1$
			}
			return element instanceof ProjectInfo
				? images.create(Activator.getImageDescriptor("icons/prj_obj.gif")) //$NON-NLS-1$
				: null;
		}

		@Override
		public void dispose() {
			images.dispose();
			super.dispose();
		}
	}

	/** A project that was loaded again is the same project, so it stays selected. */
	private static final class ProjectComparer implements IElementComparer {

		public boolean equals(Object a, Object b) {
			if (a instanceof ProjectInfo && b instanceof ProjectInfo) {
				return ((ProjectInfo) a).getProjectId().equals(((ProjectInfo) b).getProjectId());
			}
			return a.equals(b);
		}

		public int hashCode(Object element) {
			return element instanceof ProjectInfo ? ((ProjectInfo) element).getProjectId().hashCode()
				: element.hashCode();
		}
	}
}
