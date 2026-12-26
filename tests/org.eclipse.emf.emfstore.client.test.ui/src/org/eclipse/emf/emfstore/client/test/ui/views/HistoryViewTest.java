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
package org.eclipse.emf.emfstore.client.test.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.emfstore.bowling.BowlingFactory;
import org.eclipse.emf.emfstore.bowling.League;
import org.eclipse.emf.emfstore.bowling.Player;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.ui.controller.UISaveRevisionController;
import org.eclipse.emf.emfstore.internal.client.ui.controller.UIShowHistoryController;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.ListResult;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotToolbarButton;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The view of a project's history. */
public class HistoryViewTest extends AbstractServerViewTest {

	private static final String HISTORY = "org.eclipse.emf.emfstore.client.ui.views.historybrowserview.HistoryBrowserView";
	private static final String LOCAL = "Local revision";

	/** Where versions are saved. */
	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	private ESLocalProject project;
	private Player anna;
	private League league;

	/** Version 1 has Anna and a league; every version up to 45 renames Anna. */
	@Before
	public void createVersions() throws Exception {
		project = ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects().get(0);
		anna = BowlingFactory.eINSTANCE.createPlayer();
		league = BowlingFactory.eINSTANCE.createLeague();
		league.setName("Regatta");
		edit(() -> {
			project.getModelElements().add(anna);
			project.getModelElements().add(league);
			anna.setName("Anna1");
		});
		commit(project, "Create");
		renameUntil(45);
	}

	private void renameUntil(int version) throws Exception {
		while (project.getBaseVersion().getIdentifier() < version) {
			final int next = project.getBaseVersion().getIdentifier() + 1;
			edit(() -> anna.setName("Anna" + next));
			commit(project, "Rename " + next);
		}
	}

	private static void edit(final Runnable change) {
		UIThreadRunnable.syncExec(new VoidResult() {
			public void run() {
				RunESCommand.run(new Callable<Void>() {
					public Void call() throws Exception {
						change.run();
						return null;
					}
				});
			}
		});
	}

	private static void commit(ESLocalProject project, String message) throws Exception {
		project.commit(message, null, new NullProgressMonitor());
	}

	private ESLocalProject checkout(int version) throws Exception {
		return project.getRemoteProject().checkout("Copy", session, ESVersionSpec.FACTORY.createPRIMARY(version),
			new NullProgressMonitor());
	}

	private static void show(final Object projectOrElement) {
		UIThreadRunnable.syncExec(new VoidResult() {
			public void run() {
				final Shell shell = Display.getDefault().getActiveShell();
				if (projectOrElement instanceof ESLocalProject) {
					new UIShowHistoryController(shell, (ESLocalProject) projectOrElement).execute();
				} else {
					new UIShowHistoryController(shell, (EObject) projectOrElement).execute();
				}
			}
		});
	}

	private SWTBotTree tree() {
		return bot.viewById(HISTORY).bot().tree();
	}

	private List<String> rows() {
		return column(0).stream().map(text -> text.replaceAll(".*Version ", "")).toList();
	}

	/** Reads a column in one step, as the view may replace its rows at any time. */
	private List<String> column(final int index) {
		final Tree tree = tree().widget;
		return UIThreadRunnable.syncExec(new ListResult<String>() {
			public List<String> run() {
				return Arrays.stream(tree.getItems()).map(item -> item.getText(index)).toList();
			}
		});
	}

	private SWTBotTreeItem row(String version) {
		return tree().getAllItems()[rows().indexOf(version)];
	}

	private static List<String> versions(int newest, int oldest) {
		final List<String> result = new ArrayList<String>();
		for (int i = newest; i >= oldest; i--) {
			result.add(String.valueOf(i));
		}
		return result;
	}

	private void awaitRows(List<String> expected) {
		await("expected " + expected, () -> expected.equals(rows()));
	}

	private String description() {
		return bot.viewById(HISTORY).getViewReference().getContentDescription();
	}

	private void click(String toolTip) {
		for (final SWTBotToolbarButton button : bot.viewById(HISTORY).getToolbarButtons()) {
			if (toolTip.equals(button.getToolTipText())) {
				button.click();
				return;
			}
		}
		throw new IllegalStateException("no button " + toolTip);
	}

	private void enter(String title, String text) {
		final SWTBotShell dialog = bot.shell(title);
		dialog.bot().text().setText(text);
		dialog.bot().button("OK").click();
	}

	/** A copy that is far behind sees the newest versions, too. */
	@Test
	public void showsTheNewestVersionsFirst() throws Exception {
		show(checkout(3));
		awaitRows(versions(45, 15));
		assertEquals("[HEAD,HEAD: trunk] Version 45", column(0).get(0));
		assertEquals("Rename 45", column(2).get(0));
		assertTrue(column(3).get(0), column(3).get(0).contains("super"));
	}

	/** Older pages can be reached and left again. */
	@Test
	public void pages() throws Exception {
		show(project);
		awaitRows(versions(45, 15));
		click("Previous items");
		awaitRows(versions(25, 0));
		click("Next items");
		awaitRows(versions(35, 5));
	}

	/** Commits appear without a click, and the page and the selection stay. */
	@Test
	public void followsCommits() throws Exception {
		final ESLocalProject copy = checkout(45);
		show(copy);
		awaitRows(versions(45, 15));
		row("44").select();
		// another client
		renameUntil(46);
		awaitRows(versions(46, 16));
		assertEquals("Version 44", tree().selection().get(0, 0));
		// this one
		copy.update(new NullProgressMonitor());
		edit(() -> ((Player) copy.getModelElements().get(0)).setName("Mine again"));
		commit(copy, "From the copy");
		awaitRows(versions(47, 17));
		assertTrue(row("47").getText(), row("47").getText().contains("BASE"));
		// someone who reads old versions isn't disturbed
		click("Previous items");
		awaitRows(versions(27, 0));
		project.update(new NullProgressMonitor());
		renameUntil(48);
		bot.sleep(1500);
		assertEquals(versions(27, 0), rows());
	}

	/** Changes that weren't sent are listed, but nothing can be done with them that needs a version. */
	@Test
	public void listsWhatWasNotSent() throws Exception {
		show(project);
		awaitRows(versions(45, 15));
		edit(() -> anna.setName("Unsent"));
		click("Refresh");
		await("no local changes", () -> LOCAL.equals(rows().get(0)));
		await("not loaded", () -> rows().size() > 1);
		final SWTBotTreeItem local = tree().getAllItems()[0];
		assertEquals("1 changes not sent yet", local.cell(2));
		local.expand();
		assertEquals("Set name in Player Unsent from 'Anna45' to 'Unsent'", local.getItems()[0].getText());
		assertFalse(local.select().contextMenu().menuItems().contains("Checkout this revision"));
		// they are still the project's
		assertTrue(project.hasUncommitedChanges());
		show(league);
		await("shows changes of others", () -> List.of("1").equals(rows()));
	}

	/** Every command is offered once, however often the menu is opened. */
	@Test
	public void offersEachCommandOnce() throws Exception {
		show(project);
		awaitRows(versions(45, 15));
		for (int i = 0; i < 3; i++) {
			final List<String> menu = row("40").select().contextMenu().menuItems();
			for (final String command : List.of("Add tag", "Remove tag", "Checkout this revision",
				"Save this revision as...", "Revert to this revision...")) {
				assertEquals(command + " in " + menu, 1, Collections.frequency(menu, command));
			}
		}
	}

	/** Two versions can be compared if the bundle that does it is installed, as it is in this test. */
	@Test
	public void comparesTwoVersions() throws Exception {
		show(project);
		awaitRows(versions(45, 15));
		tree().select(5, 1);
		tree().contextMenu("Compare Revisions").click();
		await("no comparison", () -> !bot.editors().isEmpty());
		await("no differences", () -> {
			final SWTBotTree differences = bot.activeEditor().bot().tree();
			return differences.hasItems() && !differences.getAllItems()[0].getText().startsWith("Please wait");
		});
		bot.closeAllEditors();
	}

	/** Changes that weren't sent don't get in the way of paging. */
	@Test
	public void pagesWithChangesThatWereNotSent() throws Exception {
		edit(() -> anna.setName("Unsent"));
		show(project);
		final List<String> newest = versions(45, 15);
		newest.add(0, LOCAL);
		awaitRows(newest);
		click("Previous items");
		final List<String> older = versions(25, 0);
		older.add(0, LOCAL);
		awaitRows(older);
	}

	/** An element's changes are found, however old they are. */
	@Test
	public void findsOldChangesOfAnElement() throws Exception {
		renameUntil(215);
		show(league);
		awaitRows(List.of("1"));
		assertEquals("History for League Regatta", description());
	}

	/** A version is found by its number and by a tag. */
	@Test
	public void goesToAVersion() throws Exception {
		project.addTag(ESVersionSpec.FACTORY.createPRIMARY(5), ESVersionSpec.FACTORY.createTAG("start", "trunk"),
			new NullProgressMonitor());
		show(project);
		awaitRows(versions(45, 15));
		click("Go to revision...");
		enter("Go to revision", "start");
		awaitRows(versions(15, 0));
		click("Go to revision...");
		enter("Go to revision", "20");
		awaitRows(versions(30, 0));
		click("Go to revision...");
		enter("Go to revision", "700");
		final SWTBotShell message = bot.shell("Go to revision");
		assertEquals("The project has no version or tag \"700\".", message.bot().label(1).getText());
		message.bot().button("OK").click();
		// the tag isn't on the newest page
		click("Filter by Tag");
		enter("Filter by Tag", "start");
		awaitRows(List.of("5"));
	}

	/** A version can be checked out from the view. */
	@Test
	public void checksOutAVersion() throws Exception {
		show(project);
		awaitRows(versions(45, 15));
		row("40").select().contextMenu("Checkout this revision").click();
		bot.text().setText("At 40");
		bot.button("OK").click();
		await("not checked out", () -> ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects().size() == 2);
		final ESLocalProject copy = ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects().get(1);
		assertEquals(40, copy.getBaseVersion().getIdentifier());
		assertEquals("Anna40", ((Player) copy.getModelElements().get(0)).getName());
	}

	/** A version can be saved to a file, with the ids of its elements, and nothing else changes. */
	@Test
	public void savesAVersion() throws Exception {
		edit(() -> league.getPlayers().add(anna));
		commit(project, "Join");
		edit(() -> anna.setName("Unsent"));
		final File file = new File(folder.getRoot(), "state.xmi");
		UIThreadRunnable.syncExec(new VoidResult() {
			public void run() {
				new UISaveRevisionController(Display.getDefault().getActiveShell(), project,
					ESVersionSpec.FACTORY.createPRIMARY(46), file).execute();
			}
		});
		final XMIResource resource = new XMIResourceImpl(URI.createFileURI(file.getAbsolutePath()));
		resource.load(null);
		assertEquals(1, resource.getContents().size());
		final League saved = (League) resource.getContents().get(0);
		assertEquals("Regatta", saved.getName());
		assertEquals("Anna45", saved.getPlayers().get(0).getName());
		assertEquals(project.getModelElementId(league).getId(), resource.getID(saved));
		assertEquals(project.getModelElementId(anna).getId(), resource.getID(saved.getPlayers().get(0)));
		assertEquals("Unsent", anna.getName());
		assertEquals(1, ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects().size());
	}

	/** Without the server, the view says so in its title and still lists what wasn't sent. */
	@Test
	public void saysWhenTheServerDoesNotAnswer() throws Exception {
		edit(() -> anna.setName("Unsent"));
		ServerUtil.stopServer();
		show(project);
		await("no reason", () -> description().contains("the server's versions could not be loaded: "));
		assertEquals(List.of(LOCAL), rows());
		for (final SWTBotShell shell : bot.shells()) {
			assertFalse(shell.getText(), shell.isOpen() && "Error".equals(shell.getText()));
		}
	}

	/** A project that was never shared has no versions. */
	@Test
	public void showsAProjectThatIsNotShared() throws Exception {
		show(ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("Alone"));
		await("no hint", () -> description().endsWith("the project isn't on a server yet"));
	}
}
