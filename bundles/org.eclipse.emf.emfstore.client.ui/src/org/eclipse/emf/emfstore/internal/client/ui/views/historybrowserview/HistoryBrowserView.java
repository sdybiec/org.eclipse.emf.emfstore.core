/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.ui.views.historybrowserview;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.ui.provider.AdapterFactoryLabelProvider;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESProjectWatch;
import org.eclipse.emf.emfstore.client.ESServerChangeListener;
import org.eclipse.emf.emfstore.client.observer.ESCommitObserver;
import org.eclipse.emf.emfstore.client.observer.ESShareObserver;
import org.eclipse.emf.emfstore.client.observer.ESUpdateObserver;
import org.eclipse.emf.emfstore.client.util.ESVoidCallable;
import org.eclipse.emf.emfstore.common.ESObserver;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPoint;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPointException;
import org.eclipse.emf.emfstore.internal.client.common.UnknownEMFStoreWorkloadCommand;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESWorkspaceImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.ProjectSpaceContainer;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.client.observers.DeleteProjectSpaceObserver;
import org.eclipse.emf.emfstore.internal.client.ui.Activator;
import org.eclipse.emf.emfstore.internal.client.ui.common.RunInUI;
import org.eclipse.emf.emfstore.internal.client.ui.controller.AbstractEMFStoreUIController;
import org.eclipse.emf.emfstore.internal.client.ui.views.changes.ChangePackageVisualizationHelper;
import org.eclipse.emf.emfstore.internal.client.ui.views.historybrowserview.graph.IPlotCommit;
import org.eclipse.emf.emfstore.internal.client.ui.views.historybrowserview.graph.PlotCommitProvider;
import org.eclipse.emf.emfstore.internal.client.ui.views.historybrowserview.graph.PlotLane;
import org.eclipse.emf.emfstore.internal.client.ui.views.historybrowserview.graph.SWTPlotRenderer;
import org.eclipse.emf.emfstore.internal.client.ui.views.scm.SCMContentProvider;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.conflictDetection.ModelElementIdToEObjectMappingImpl;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidVersionSpecException;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.HistoryInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.LogMessage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.TagVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuListener;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.ColumnViewerToolTipSupport;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.TreeViewerColumn;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.jface.viewers.ViewerFilter;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.eclipse.swt.widgets.Widget;
import org.eclipse.ui.IActionBars;
import org.eclipse.ui.ISelectionListener;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.ui.part.ViewPart;

/**
 * This eclipse views displays the version history of EMFStore.
 *
 * @author wesendon
 * @author Aumann
 * @author Hodaie
 * @author Shterev
 *
 */
// TODO: review setInput methods
public class HistoryBrowserView extends ViewPart implements ProjectSpaceContainer {

	// icons
	private static final String EXPAND_ALL_GIF = "icons/expandall.gif"; //$NON-NLS-1$
	private static final String COLLAPSE_ALL_GIF = "icons/collapseall.gif"; //$NON-NLS-1$

	/** how many changes that weren't sent are listed */
	private static final int MAX_LOCAL_CHANGES = 1000;
	/** how long to wait for further clicks before the view follows the selection */
	private static final int SELECTION_DELAY_MS = 300;

	private static final String LINKED = "HistoryBrowserView.linkedWithNavigator"; //$NON-NLS-1$

	// model state
	private ProjectSpace projectSpace;
	private EObject modelElement;

	private ModelElementId modelElementId;
	private List<HistoryInfo> infos = new ArrayList<HistoryInfo>();
	/** whether the page follows the newest version; otherwise it stays around the center */
	private boolean showNewest = true;
	private PrimaryVersionSpec centerVersion;
	private boolean showAllVersions;

	// viewer
	private TreeViewerWithModelElementSelectionProvider viewer;
	private SWTPlotRenderer renderer;
	private Link noProjectHint;

	// Columns
	private TreeViewerColumn changeColumn;
	private TreeViewerColumn branchColumn;
	private TreeViewerColumn commitColumn;
	private TreeViewerColumn authorColumn;
	private static final int BRANCH_COLUMN = 1;

	// content/label provider
	private SCMContentProvider contentProvider;
	private PlotCommitProvider commitProvider;
	private AdapterFactoryLabelProvider adapterFactoryLabelProvider;
	private HistorySCMLabelProvider changeLabel;
	private LogMessageColumnLabelProvider commitLabel;

	// actions
	private ExpandCollapseAction expandAndCollapse;
	private boolean isLinkedWithNavigator;
	private Action showAllBranches;
	private Action filterTagAction;

	private String filteredTag;

	// installed listeners/observers
	private DeleteProjectSpaceObserver deleteProjectSpaceObserver;
	private ESObserver ownVersionsObserver;
	private ISelectionListener selectionListener;
	private ESProjectWatch watch;
	private Job loadJob;

	// changes can be transferred with historyInfos. However, this must be avoided if the server sends
	// FileBasedChangePackages which the client can not open
	private final static Boolean isLazyLoadingChanges;
	private static final String ENABLE_LAZY_LOADING_OF_CHANGE_PACKAGES_EXTENSION_POINT = "org.eclipse.emf.emfstore.client.ui.enableLazyLoadingOfChangePackages"; //$NON-NLS-1$

	static {
		Boolean result;
		try {
			result = new ESExtensionPoint(ENABLE_LAZY_LOADING_OF_CHANGE_PACKAGES_EXTENSION_POINT, true)
				.getBoolean("enabled", false); //$NON-NLS-1$
			// set system property to be in sync with extension point and to be queryable for menu point enablement
			System.setProperty(ENABLE_LAZY_LOADING_OF_CHANGE_PACKAGES_EXTENSION_POINT, result.toString()); // $NON-NLS-1$
		} catch (final ESExtensionPointException e) {
			// if no extension is available, check for system property
			result = Boolean.getBoolean(ENABLE_LAZY_LOADING_OF_CHANGE_PACKAGES_EXTENSION_POINT); // $NON-NLS-1$
		}
		isLazyLoadingChanges = result;
	}

	/**
	 * {@inheritDoc}
	 */
	public ProjectSpace getProjectSpace() {
		return projectSpace;
	}

	@Override
	public void createPartControl(Composite parent) {

		GridLayoutFactory.fillDefaults().applyTo(parent);

		initNoProjectHint(parent);

		// init viewer
		viewer = new TreeViewerWithModelElementSelectionProvider(parent);
		viewer.setFilters(new ViewerFilter[] { new ViewerFilter() {

			@Override
			public boolean select(Viewer viewer, Object parentElement, Object element) {
				if (filteredTag == null || filteredTag.length() == 0) {
					return true;
				}
				if (!HistoryInfo.class.isInstance(element)) {
					return true;
				}
				for (final TagVersionSpec tagVersionSpec : HistoryInfo.class.cast(element).getTagSpecs()) {
					if (filteredTag.equalsIgnoreCase(tagVersionSpec.getName())) {
						return true;
					}
				}
				return false;
			}
		} });
		GridDataFactory.fillDefaults().grab(true, true).applyTo(viewer.getControl());
		final Tree tree = viewer.getTree();
		tree.setHeaderVisible(true);
		ColumnViewerToolTipSupport.enableFor(viewer);
		getSite().setSelectionProvider(viewer);

		initMenuManager();

		changeColumn = createColumn(Messages.HistoryBrowserView_Changes, 250);
		branchColumn = createColumn(Messages.HistoryBrowserView_Branches, 150);
		commitColumn = createColumn(Messages.HistoryBrowserView_CommitMessage, 250);
		authorColumn = createColumn(Messages.HistoryBrowserView_AuthorAndDate, 250);

		initContentAndLabelProvider();
		initGraphRenderer();
		initToolBar();
		initProjectDeleteListener();
		initOwnVersionsObserver();
		initSelectionListener();
	}

	private void initContentAndLabelProvider() {
		contentProvider = new SCMContentProvider();
		commitProvider = new PlotCommitProvider();
		viewer.setContentProvider(contentProvider);

		changeLabel = new HistorySCMLabelProvider();
		changeColumn.setLabelProvider(changeLabel);
		branchColumn.setLabelProvider(new BranchGraphLabelProvider());
		commitLabel = new LogMessageColumnLabelProvider();
		commitColumn.setLabelProvider(commitLabel);
		authorColumn.setLabelProvider(new CommitInfoColumnLabelProvider());

		adapterFactoryLabelProvider = new AdapterFactoryLabelProvider(new ComposedAdapterFactory(
			ComposedAdapterFactory.Descriptor.Registry.INSTANCE));
	}

	private void initGraphRenderer() {
		renderer = new SWTPlotRenderer(viewer.getTree().getDisplay());
		// XXX SWT.PaintItem is not available in RAP, so we are using the numerical constant here
		viewer.getTree().addListener(/* SWT.PaintItem */42, new Listener() {
			public void handleEvent(Event event) {
				doPaint(event);
			}

		});
	}

	private void doPaint(Event event) {
		if (event.index != BRANCH_COLUMN) {
			return;
		}

		Object data;
		TreeItem currItem = (TreeItem) event.item;
		data = currItem.getData();
		boolean isCommitItem = true;

		while (!(data instanceof HistoryInfo)) {
			isCommitItem = false;
			currItem = currItem.getParentItem();
			if (currItem == null) {
				// no history info in parent hierarchy, do not draw.
				// Happens e.g. if the user deactivates showing the commits
				return;
			}
			data = currItem.getData();
		}

		final IPlotCommit c = commitProvider.getCommitFor((HistoryInfo) data, !isCommitItem);
		final PlotLane lane = c.getLane();
		if (lane != null && lane.getSaturatedColor().isDisposed()) {
			return;
		}
		// if (highlight != null && c.has(highlight))
		// event.gc.setFont(hFont);
		// else
		event.gc.setFont(PlatformUI.getWorkbench().getDisplay().getSystemFont());

		renderer.paint(event, c);
	}

	private TreeViewerColumn createColumn(String label, int width) {
		final TreeViewerColumn column = new TreeViewerColumn(viewer, SWT.MULTI);
		column.getColumn().setText(label);
		column.getColumn().setWidth(width);
		return column;
	}

	private void initMenuManager() {
		final MenuManager menuMgr = new MenuManager();
		// otherwise the entries are added again each time the menu opens
		menuMgr.setRemoveAllWhenShown(true);
		menuMgr.addMenuListener(new IMenuListener() {
			public void menuAboutToShow(IMenuManager manager) {
				manager.add(new Separator("additions")); //$NON-NLS-1$
			}
		});
		final Control control = viewer.getControl();
		control.setMenu(menuMgr.createContextMenu(control));
		getSite().registerContextMenu(menuMgr, viewer);
	}

	/**
	 * Loads the shown part of the history again. The server is asked in the background.
	 */
	public void refresh() {
		RunInUI.run(new ESVoidCallable() {
			@Override
			public void run() {
				load();
			}
		});
	}

	private void load() {
		if (viewer.getControl().isDisposed()) {
			return;
		}
		if (loadJob != null) {
			loadJob.cancel();
			loadJob = null;
		}
		resetExpandCollapse();
		if (projectSpace == null || modelElement == null) {
			setDescription(null);
			infos = new ArrayList<HistoryInfo>();
			viewer.setInput(infos);
			return;
		}
		final List<HistoryInfo> local = getLocalChanges();
		if (!projectSpace.isShared()) {
			show(local, Messages.HistoryBrowserView_NotShared);
			return;
		}
		setDescription(Messages.HistoryBrowserView_Loading);
		final HistoryLoader loader = new HistoryLoader(projectSpace, showAllVersions, !isLazyLoadingChanges);
		final PrimaryVersionSpec center = showNewest ? null : centerVersion;
		final ModelElementId elementId = modelElementId;
		loadJob = new Job(Messages.HistoryBrowserView_FetchingHistory) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				HistoryLoader.Page page = null;
				String problem = null;
				try {
					page = loader.load(center, elementId, monitor);
					// BEGIN SUPRESS CATCH EXCEPTION
				} catch (final ESException | RuntimeException ex) {
					// END SUPRESS CATCH EXCEPTION
					WorkspaceUtil.logException(ex.getMessage(), ex);
					problem = MessageFormat.format(Messages.HistoryBrowserView_LoadFailed, ex.getMessage());
				}
				showLater(this, local, page, problem);
				return Status.OK_STATUS;
			}
		};
		loadJob.schedule();
	}

	private void showLater(final Job job, final List<HistoryInfo> local, final HistoryLoader.Page page,
		final String problem) {
		inUI(new Runnable() {
			public void run() {
				if (job != loadJob) {
					// something else is shown by now
					return;
				}
				loadJob = null;
				if (page != null) {
					centerVersion = page.center();
					local.addAll(page.infos());
				}
				show(local, problem);
			}
		});
	}

	/** Runs something in the UI thread, unless the view has been closed. */
	private void inUI(final Runnable runnable) {
		final Display display = PlatformUI.getWorkbench().getDisplay();
		if (display.isDisposed()) {
			return;
		}
		display.asyncExec(new Runnable() {
			public void run() {
				if (!viewer.getControl().isDisposed()) {
					runnable.run();
				}
			}
		});
	}

	private void show(List<HistoryInfo> newInfos, String note) {
		final Set<Integer> selected = versionsOf(((IStructuredSelection) viewer.getStructuredSelection()).toArray());
		final Set<Integer> expanded = versionsOf(viewer.getExpandedElements());
		infos = newInfos;
		addBaseVersionTag();
		resetProviders(infos);
		viewer.setInput(infos);
		viewer.setExpandedElements(infosOf(expanded).toArray());
		viewer.setSelection(new StructuredSelection(infosOf(selected)));
		setDescription(note);
	}

	private static Set<Integer> versionsOf(Object[] elements) {
		final Set<Integer> result = new LinkedHashSet<Integer>();
		for (final Object element : elements) {
			if (element instanceof HistoryInfo) {
				result.add(((HistoryInfo) element).getPrimarySpec().getIdentifier());
			}
		}
		return result;
	}

	private List<HistoryInfo> infosOf(Set<Integer> versions) {
		final List<HistoryInfo> result = new ArrayList<HistoryInfo>();
		for (final HistoryInfo info : infos) {
			if (versions.contains(info.getPrimarySpec().getIdentifier())) {
				result.add(info);
			}
		}
		return result;
	}

	/**
	 * Refresh a history info. Useful if a change package has been loaded lazily.
	 *
	 * @param historyInfo the {@link HistoryInfo} to refresh
	 */
	public void refresh(HistoryInfo historyInfo) {
		viewer.refresh(historyInfo);
	}

	private void addBaseVersionTag() {
		final HistoryInfo historyInfo = projectSpace.getBaseVersion() == null ? null
			: getHistoryInfo(projectSpace.getBaseVersion());
		if (historyInfo != null) {
			historyInfo.getTagSpecs().add(Versions.createTAG(
				ESVersionSpec.BASE, ESVersionSpec.GLOBAL));
		}
	}

	private void resetExpandCollapse() {
		expandAndCollapse.setChecked(false);
		expandAndCollapse.setImage(true);
	}

	private void setDescription(String note) {
		if (projectSpace == null) {
			setContentDescription(Messages.HistoryBrowserView_NoSelection);
			showNoProjectHint(true);
			return;
		}
		String label = Messages.HistoryBrowserView_HistoryFor;
		if (modelElement == projectSpace) {
			label += projectSpace.getProjectName();
			if (projectSpace.getBaseVersion() != null) {
				label += " [" + projectSpace.getBaseVersion().getBranch() + "]"; //$NON-NLS-1$ //$NON-NLS-2$
			}
		} else {
			label += adapterFactoryLabelProvider.getText(modelElement);
		}
		if (filteredTag != null && filteredTag.length() > 0) {
			label += MessageFormat.format(" [{0}]", //$NON-NLS-1$
				MessageFormat.format(Messages.HistoryBrowserView_TaggedWithOnly, filteredTag));
		}
		if (note != null) {
			label += " - " + note; //$NON-NLS-1$
		}
		showNoProjectHint(false);
		setContentDescription(label);
	}

	/** @return an entry with the changes that weren't sent to the server; empty if there are none */
	private List<HistoryInfo> getLocalChanges() {
		final List<HistoryInfo> result = new ArrayList<HistoryInfo>();
		final AbstractChangePackage local = projectSpace.getLocalChangePackage(false);
		if (local == null || local.isEmpty()) {
			return result;
		}
		// a copy, because the recorder goes on adding to the original
		final ChangePackage changes = VersioningFactory.eINSTANCE.createChangePackage();
		int count = 0;
		final ESCloseableIterable<AbstractOperation> operations = local.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				if (modelElementId == null || operation.getAllInvolvedModelElements().contains(modelElementId)) {
					count++;
					if (count <= MAX_LOCAL_CHANGES) {
						changes.add(ModelUtil.clone(operation));
					}
				}
			}
		} finally {
			operations.close();
		}
		if (count == 0) {
			return result;
		}
		final HistoryInfo info = VersioningFactory.eINSTANCE.createHistoryInfo();
		info.setChangePackage(changes);
		final PrimaryVersionSpec versionSpec = VersioningFactory.eINSTANCE.createPrimaryVersionSpec();
		versionSpec.setIdentifier(-1);
		info.setPrimarySpec(versionSpec);
		if (projectSpace.getBaseVersion() != null) {
			info.setPreviousSpec(ModelUtil.clone(projectSpace.getBaseVersion()));
		}
		final LogMessage message = VersioningFactory.eINSTANCE.createLogMessage();
		message.setMessage(MessageFormat.format(count <= MAX_LOCAL_CHANGES ? Messages.HistoryBrowserView_NotSent
			: Messages.HistoryBrowserView_NotSentShortened, count, MAX_LOCAL_CHANGES));
		info.setLogMessage(message);
		result.add(info);
		return result;
	}

	private void resetProviders(List<HistoryInfo> infos) {
		// TODO: LCP
		final ArrayList<AbstractChangePackage> cps = new ArrayList<AbstractChangePackage>();
		for (final HistoryInfo info : infos) {
			if (info.getChangePackage() != null) {
				cps.add(info.getChangePackage());
			}
		}

		final ModelElementIdToEObjectMappingImpl mapping = new ModelElementIdToEObjectMappingImpl(
			projectSpace.getProject(), cps);
		final ChangePackageVisualizationHelper newHelper = new ChangePackageVisualizationHelper(mapping);
		contentProvider.setIdToEObjectMapping(mapping);
		changeLabel.setProject(projectSpace.getProject());
		changeLabel.setChangePackageVisualizationHelper(newHelper);
		commitLabel.setProject(projectSpace.getProject());
		commitLabel.setChangePackageVisualizationHelper(newHelper);
		commitProvider.reset(infos);
	}

	/**
	 * Displays the history for the given input.
	 *
	 * @param input eobject in projectspace or projectspace itself
	 */
	public void setInput(EObject input) {
		if (viewer.getControl().isDisposed()) {
			return;
		}
		try {
			if (input instanceof ProjectSpace) {
				projectSpace = (ProjectSpace) input;
			} else if (input != null) {
				final ESWorkspaceImpl workspace = ESWorkspaceProviderImpl.getInstance().getWorkspace();
				projectSpace = workspace.toInternalAPI().getProjectSpace(ModelUtil.getProject(input));
			} else {
				projectSpace = null;
			}
			modelElement = input;
			modelElementId = input == null || input == projectSpace ? null : ModelUtil.getModelElementId(input);
			showAll(true);
			showNewest = true;
			centerVersion = projectSpace == null ? null : projectSpace.getBaseVersion();
			watchServer();
			refresh();
		} catch (final ESException e) {
			WorkspaceUtil.logException(e.getMessage(), e);
		}
	}

	/**
	 * Sets a {@link ESLocalProject} as an input for the view. The history for the input will be shown.
	 *
	 * @param localProject the project to show the history for.
	 */
	public void setInput(ESLocalProject localProject) {
		setInput((EObject) ((ESLocalProjectImpl) localProject).toInternalAPI());
	}

	private void showAll(boolean show) {
		showAllVersions = show;
		showAllBranches.setChecked(show);
	}

	/** Shows new versions as soon as the server has them. */
	private void watchServer() {
		if (watch != null) {
			watch.close();
			watch = null;
		}
		if (projectSpace == null || !projectSpace.isShared()) {
			return;
		}
		watch = projectSpace.toAPI().watch(new ESServerChangeListener() {
			public void newVersion(ESLocalProject project, ESPrimaryVersionSpec version, String author) {
				inUI(new Runnable() {
					public void run() {
						if (project.equals(shownProject()) && showNewest) {
							load();
						}
					}
				});
			}
		});
	}

	private ESLocalProject shownProject() {
		return projectSpace == null ? null : projectSpace.toAPI();
	}

	/** The server doesn't tell a client about its own commits, and an update moves the base version. */
	private void initOwnVersionsObserver() {
		ownVersionsObserver = new OwnVersionsObserver();
		ESWorkspaceProviderImpl.getObserverBus().register(ownVersionsObserver);
	}

	/** Shows what this client committed or received. */
	private final class OwnVersionsObserver implements ESCommitObserver, ESUpdateObserver, ESShareObserver {

		private void changed(final ESLocalProject project) {
			inUI(new Runnable() {
				public void run() {
					if (project.equals(shownProject())) {
						if (watch == null) {
							watchServer();
						}
						load();
					}
				}
			});
		}

		public boolean inspectChanges(ESLocalProject project, ESChangePackage changePackage,
			IProgressMonitor monitor) {
			return true;
		}

		public void commitCompleted(ESLocalProject project, ESPrimaryVersionSpec newRevision,
			IProgressMonitor monitor) {
			changed(project);
		}

		public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changePackages,
			IProgressMonitor monitor) {
			return true;
		}

		public void updateCompleted(ESLocalProject project, IProgressMonitor monitor) {
			changed(project);
		}

		public void shareDone(ESLocalProject localProject) {
			changed(localProject);
		}
	}

	private void initSelectionListener() {
		selectionListener = new ISelectionListener() {
			private EObject latest;

			public void selectionChanged(IWorkbenchPart part, ISelection selection) {
				if (!isLinkedWithNavigator || part == HistoryBrowserView.this) {
					return;
				}
				latest = historyOf(selection);
				if (latest == null) {
					return;
				}
				final EObject selected = latest;
				getSite().getShell().getDisplay().timerExec(SELECTION_DELAY_MS, new Runnable() {
					public void run() {
						if (selected == latest && selected != modelElement && !viewer.getControl().isDisposed()) {
							setInput(selected);
						}
					}
				});
			}
		};
		getSite().getPage().addSelectionListener(selectionListener);
	}

	/** @return the selected project or element, or {@code null} if nothing is selected that has a history */
	private static EObject historyOf(ISelection selection) {
		if (!(selection instanceof IStructuredSelection) || ((IStructuredSelection) selection).size() != 1) {
			return null;
		}
		final Object selected = ((IStructuredSelection) selection).getFirstElement();
		if (selected instanceof ESLocalProjectImpl) {
			return ((ESLocalProjectImpl) selected).toInternalAPI();
		}
		if (selected instanceof ProjectSpace) {
			return (ProjectSpace) selected;
		}
		if (!(selected instanceof EObject)) {
			return null;
		}
		final EObject element = (EObject) selected;
		final Project project = ModelUtil.getProject(element);
		if (project == null || !(project.eContainer() instanceof ProjectSpace)) {
			return null;
		}
		if (element == project) {
			return project.eContainer();
		}
		return project.contains(element) ? element : null;
	}

	private void showNoProjectHint(boolean b) {
		noProjectHint.setVisible(b);
		noProjectHint.getParent().layout();
	}

	private void initNoProjectHint(final Composite parent) {
		noProjectHint = new Link(parent, SWT.WRAP);
		GridDataFactory.fillDefaults().align(SWT.CENTER, SWT.CENTER).grab(true, false).applyTo(noProjectHint);

		noProjectHint
			.setText(Messages.HistoryBrowserView_SelectProjectOrCallHistory);
		noProjectHint.addSelectionListener(new SelectionListener() {
			public void widgetSelected(SelectionEvent e) {
				final ElementListSelectionDialog elsd = new ElementListSelectionDialog(parent.getShell(),
					new ESBrowserLabelProvider());
				final List<ProjectSpace> relevantProjectSpaces = new ArrayList<ProjectSpace>();
				final ESWorkspaceImpl workspace = ESWorkspaceProviderImpl.getInstance().getWorkspace();
				for (final ProjectSpace ps : workspace.toInternalAPI().getProjectSpaces()) {
					if (ps.getUsersession() != null) {
						relevantProjectSpaces.add(ps);
					}
				}
				elsd.setElements(relevantProjectSpaces.toArray());
				elsd.setMultipleSelection(false);
				elsd.setTitle(Messages.HistoryBrowserView_SelectProjectTitle);
				elsd.setMessage(Messages.HistoryBrowserView_SelectProjectMsg);
				if (Window.OK == elsd.open()) {
					for (final Object o : elsd.getResult()) {
						final ProjectSpace resultSelection = (ProjectSpace) o;
						if (resultSelection != null) {
							setInput(resultSelection);
						}
						break;
					}
				}
			}

			public void widgetDefaultSelected(SelectionEvent e) {
				widgetSelected(e);
			}
		});
	}

	private void initProjectDeleteListener() {
		deleteProjectSpaceObserver = new DeleteProjectSpaceObserver() {
			public void projectSpaceDeleted(ProjectSpace projectSpace) {
				if (HistoryBrowserView.this.projectSpace == projectSpace) {
					setInput((EObject) null);
				}
			}
		};
		ESWorkspaceProviderImpl.getObserverBus().register(deleteProjectSpaceObserver);
	}

	@Override
	public void dispose() {
		if (deleteProjectSpaceObserver != null) {
			ESWorkspaceProviderImpl.getObserverBus().unregister(deleteProjectSpaceObserver);
		}
		if (ownVersionsObserver != null) {
			ESWorkspaceProviderImpl.getObserverBus().unregister(ownVersionsObserver);
		}
		if (selectionListener != null) {
			getSite().getPage().removeSelectionListener(selectionListener);
		}
		if (watch != null) {
			watch.close();
		}
		if (loadJob != null) {
			loadJob.cancel();
		}
		adapterFactoryLabelProvider.dispose();
		changeLabel.dispose();
		commitLabel.dispose();
		super.dispose();
	}

	@Override
	public void setFocus() {
		viewer.getControl().setFocus();
	}

	/**
	 * ====================================================================
	 *
	 * TOOLBAR.
	 *
	 * ====================================================================
	 */

	private void initToolBar() {
		final IActionBars bars = getViewSite().getActionBars();
		final IToolBarManager menuManager = bars.getToolBarManager();

		addRefreshAction(menuManager);
		addShowAllBranchesAction(menuManager);
		addExpandAllAndCollapseAllAction(menuManager);
		addNextAndPreviousAction(menuManager);
		addJumpToRevisionAction(menuManager);
		addFilterTagAction(menuManager);
		addLinkWithNavigatorAction(menuManager);
	}

	private void addRefreshAction(IToolBarManager menuManager) {
		final Action refresh = new Action() {
			@Override
			public void run() {
				refresh();
			}

		};
		refresh.setImageDescriptor(Activator.getImageDescriptor("/icons/refresh.png")); //$NON-NLS-1$
		refresh.setToolTipText(Messages.HistoryBrowserView_Refresh);
		menuManager.add(refresh);
	}

	private void addNextAndPreviousAction(IToolBarManager menuManager) {
		final Action prev = new Action() {
			@Override
			public void run() {
				page(false);
			}

		};
		prev.setImageDescriptor(Activator.getImageDescriptor("/icons/prev.png")); //$NON-NLS-1$
		prev.setToolTipText(Messages.HistoryBrowserView_PreviousItems);
		menuManager.add(prev);

		final Action next = new Action() {
			@Override
			public void run() {
				page(true);
			}

		};
		next.setImageDescriptor(Activator.getImageDescriptor("/icons/next.png")); //$NON-NLS-1$
		next.setToolTipText(Messages.HistoryBrowserView_NextItems);
		menuManager.add(next);
	}

	private void page(boolean newer) {
		if (projectSpace == null || centerVersion == null) {
			return;
		}
		final PrimaryVersionSpec next = prevNextCenter(newer);
		if (next == null) {
			return;
		}
		// the page below an element's versions can't be centered, and at the newest version follow what comes
		showNewest = newer && (modelElementId != null || showNewest || next.equals(centerVersion));
		centerVersion = next;
		refresh();
	}

	private PrimaryVersionSpec prevNextCenter(boolean next) {
		if (projectSpace == null || centerVersion == null) {
			return null;
		}
		// all versions pages only based on version numbers
		if (showAllVersions) {
			return biggestOrSmallesInfo(next);
		}
		// if center is not on the selected branch (base version of ps) jump to base before paging
		if (!projectSpace.getBaseVersion().getBranch().equals(centerVersion.getBranch())) {
			return projectSpace.getBaseVersion();
		}

		// search next or prev version on given branch
		HistoryInfo current = getHistoryInfo(centerVersion);
		while (current != null) {
			if (next) {
				if (current.getNextSpec().size() > 0) {
					final HistoryInfo nextInfo = getHistoryInfo(current.getNextSpec().get(0));
					if (nextInfo == null) {
						return current.getPrimarySpec();
					}
					current = nextInfo;
				} else {
					break;
				}
			} else {
				if (current.getPreviousSpec() != null
					&& current.getPreviousSpec().getBranch().equals(projectSpace.getBaseVersion().getBranch())) {
					final HistoryInfo prevInfo = getHistoryInfo(current.getPreviousSpec());
					if (prevInfo == null) {
						return current.getPrimarySpec();
					}
					current = prevInfo;
				} else {
					break;
				}
			}
		}

		if (current == null) {
			return centerVersion;
		}
		return current.getPrimarySpec();
	}

	private HistoryInfo getHistoryInfo(PrimaryVersionSpec version) {
		if (version == null) {
			return null;
		}
		for (final HistoryInfo info : infos) {
			if (version.equals(info.getPrimarySpec())) {
				return info;
			}
		}
		return null;
	}

	private PrimaryVersionSpec biggestOrSmallesInfo(boolean biggest) {
		@SuppressWarnings("unchecked")
		final List<HistoryInfo> input = (List<HistoryInfo>) viewer.getInput();
		if (input == null) {
			return centerVersion;
		}
		final ArrayList<HistoryInfo> resultCandidates = new ArrayList<HistoryInfo>(input);
		PrimaryVersionSpec result = centerVersion;
		for (final HistoryInfo info : resultCandidates) {
			if (info.getPrimarySpec().getIdentifier() != -1
				&& (biggest && info.getPrimarySpec().compareTo(result) == 1 || !biggest && info.getPrimarySpec()
					.compareTo(result) == -1)) {
				result = info.getPrimarySpec();
			}
		}
		return result;
	}

	private void addLinkWithNavigatorAction(IToolBarManager menuManager) {
		// not the key of the older button, which did nothing
		isLinkedWithNavigator = Activator.getDefault().getDialogSettings().getBoolean(LINKED);
		final Action linkWithNavigator = new Action(Messages.HistoryBrowserView_LinkWithNavigator, SWT.TOGGLE) {

			@Override
			public void run() {
				isLinkedWithNavigator = isChecked();
				Activator.getDefault().getDialogSettings().put(LINKED, isLinkedWithNavigator);
			}

		};
		linkWithNavigator.setImageDescriptor(Activator.getImageDescriptor("icons/link_with_editor.gif")); //$NON-NLS-1$
		linkWithNavigator.setToolTipText("Link with Navigator"); //$NON-NLS-1$
		linkWithNavigator.setChecked(isLinkedWithNavigator);
		menuManager.add(linkWithNavigator);
	}

	private void addShowAllBranchesAction(IToolBarManager menuManager) {
		showAllBranches = new Action("", SWT.TOGGLE) { //$NON-NLS-1$
			@Override
			public void run() {
				showAllVersions = isChecked();
				refresh();
			}

		};
		showAllBranches.setImageDescriptor(Activator.getImageDescriptor("icons/arrow_branch.png")); //$NON-NLS-1$
		showAllBranches.setToolTipText(Messages.HistoryBrowserView_ShowAllBranches);
		showAllBranches.setChecked(true);
		menuManager.add(showAllBranches);
	}

	private void addFilterTagAction(IToolBarManager menuManager) {
		filterTagAction = new Action("", SWT.TOGGLE) { //$NON-NLS-1$

			@Override
			public void run() {
				if (filterTagAction.isChecked()) {
					final InputDialog inputDialog = new InputDialog(getSite().getShell(),
						Messages.HistoryBrowserView_FilterByTagDialog,
						Messages.HistoryBrowserView_TagDialog,
						StringUtils.EMPTY,
						null);
					if (inputDialog.open() == Window.OK) {
						filteredTag = inputDialog.getValue();
						// its version may be on another page
						goTo(filteredTag);
						return;
					} else {
						filterTagAction.setChecked(false);
					}
				} else {
					filteredTag = null;
				}
				refresh();
			}

		};
		filterTagAction.setImageDescriptor(Activator.getImageDescriptor("icons/find.png")); //$NON-NLS-1$
		filterTagAction.setToolTipText(Messages.HistoryBrowserView_FilterByTagAction);
		filterTagAction.setChecked(false);
		menuManager.add(filterTagAction);
	}

	private void addJumpToRevisionAction(IToolBarManager menuManager) {
		final Action jumpTo = new Action() {
			@Override
			public void run() {
				final InputDialog inputDialog = new InputDialog(getSite().getShell(),
					Messages.HistoryBrowserView_GoToRevision,
					Messages.HistoryBrowserView_Revision,
					StringUtils.EMPTY,
					null);
				if (inputDialog.open() == Window.OK) {
					goTo(inputDialog.getValue());
				}
			}

		};
		jumpTo.setImageDescriptor(Activator.getImageDescriptor("/icons/magnifier.png")); //$NON-NLS-1$
		jumpTo.setToolTipText(Messages.HistoryBrowserView_GoToRevisionToolTip);
		menuManager.add(jumpTo);
	}

	/** Shows the versions around one that is given by its number or by a tag. */
	private void goTo(String versionOrTag) {
		if (projectSpace == null || !projectSpace.isShared()) {
			return;
		}
		final PrimaryVersionSpec versionSpec = resolveVersion(versionOrTag.trim());
		if (versionSpec != null) {
			showAll(true);
			showNewest = false;
			centerVersion = versionSpec;
		}
		refresh();
	}

	private PrimaryVersionSpec resolveVersion(final String value) {
		return new AbstractEMFStoreUIController<PrimaryVersionSpec>(getViewSite().getShell()) {
			@Override
			public PrimaryVersionSpec doRun(IProgressMonitor monitor) throws ESException {
				return new UnknownEMFStoreWorkloadCommand<PrimaryVersionSpec>(monitor) {
					@Override
					public PrimaryVersionSpec run(IProgressMonitor monitor) throws ESException {
						try {
							return projectSpace.resolveVersionSpec(value.matches("\\d{1,9}") //$NON-NLS-1$
								? Versions.createPRIMARY(VersionSpec.GLOBAL, Integer.parseInt(value))
								: Versions.createTAG(value, projectSpace.getBaseVersion().getBranch()),
								new NullProgressMonitor());
						} catch (final InvalidVersionSpecException e) {
							MessageDialog.openInformation(getSite().getShell(), Messages.HistoryBrowserView_GoToRevision,
								MessageFormat.format(Messages.HistoryBrowserView_VersionDoesNotExist, value));
						}
						return null;
					}
				}.execute();
			}
		}.execute();
	}

	private void addExpandAllAndCollapseAllAction(IToolBarManager menuManager) {
		final ImageDescriptor expandImg = Activator.getImageDescriptor(EXPAND_ALL_GIF);
		final ImageDescriptor collapseImg = Activator.getImageDescriptor(COLLAPSE_ALL_GIF);

		expandAndCollapse = new ExpandCollapseAction(StringUtils.EMPTY, SWT.TOGGLE, expandImg, collapseImg);
		expandAndCollapse.setImageDescriptor(expandImg);
		expandAndCollapse.setToolTipText(Messages.HistoryBrowserView_ExpandCollapseToggle);
		menuManager.add(expandAndCollapse);
	}

	/**
	 * Expand/Collapse action.
	 *
	 * @author wesendon
	 */
	private final class ExpandCollapseAction extends Action {
		private final ImageDescriptor expandImg;
		private final ImageDescriptor collapseImg;

		private ExpandCollapseAction(String text, int style, ImageDescriptor expandImg, ImageDescriptor collapseImg) {
			super(text, style);
			this.expandImg = expandImg;
			this.collapseImg = collapseImg;
		}

		@Override
		public void run() {
			if (!isChecked()) {
				setImage(true);
				viewer.collapseAll();
			} else {
				setImage(false);
				viewer.expandToLevel(2);
			}
		}

		public void setImage(boolean expand) {
			setImageDescriptor(expand ? expandImg : collapseImg);
		}
	}

	/**
	 * Treeviewer that provides a model element selection for selected
	 * operations and mode element ids.
	 *
	 * @author koegel
	 */
	private final class TreeViewerWithModelElementSelectionProvider extends TreeViewer {
		private TreeViewerWithModelElementSelectionProvider(Composite parent) {
			super(parent, SWT.MULTI);
		}

		@Override
		protected Widget internalExpand(Object elementOrPath, boolean expand) {
			// TODO Auto-generated method stub
			return super.internalExpand(elementOrPath, expand);
		}

		/**
		 * {@inheritDoc}
		 *
		 * @see org.eclipse.jface.viewers.AbstractTreeViewer#getSelection()
		 */
		@Override
		public ISelection getSelection() {
			final Control control = getControl();

			if (control == null || control.isDisposed()) {
				return super.getSelection();
			}

			final Widget[] items = getSelection(getControl());
			if (items.length != 1) {
				return super.getSelection();
			}

			final Widget item = items[0];
			final Object data = item.getData();
			if (data == null) {
				return super.getSelection();
			}

			// TODO: remove assignment
			final Object element = data;
			EObject selectedModelElement = null;

			if (element instanceof CompositeOperation) {
				selectedModelElement = handleCompositeOperation((CompositeOperation) element);
			} else if (projectSpace != null && element instanceof AbstractOperation) {
				selectedModelElement = handleAbstractOperation((AbstractOperation) element);
			} else if (element instanceof ProjectSpace) {
				selectedModelElement = ((ProjectSpace) element).getProject();
			} else if (projectSpace != null && element instanceof ModelElementId
				&& projectSpace.getProject().contains((ModelElementId) element)) {
				selectedModelElement = projectSpace.getProject().getModelElement((ModelElementId) element);
			} else if (projectSpace != null && projectSpace.getProject().contains((EObject) element)) {
				selectedModelElement = (EObject) element;
			}

			if (selectedModelElement != null) {
				return new StructuredSelection(selectedModelElement);
			}

			return super.getSelection();
		}

		private EObject handleCompositeOperation(CompositeOperation op) {
			final AbstractOperation mainOperation = op.getMainOperation();
			if (projectSpace != null && mainOperation != null) {
				final ModelElementId modelElementId = mainOperation.getModelElementId();
				final EObject modelElement = projectSpace.getProject().getModelElement(modelElementId);
				return modelElement;
			}

			return null;
		}

		private EObject handleAbstractOperation(AbstractOperation op) {
			final ModelElementId modelElementId = op.getModelElementId();
			final EObject modelElement = projectSpace.getProject().getModelElement(modelElementId);
			return modelElement;
		}
	}

}
