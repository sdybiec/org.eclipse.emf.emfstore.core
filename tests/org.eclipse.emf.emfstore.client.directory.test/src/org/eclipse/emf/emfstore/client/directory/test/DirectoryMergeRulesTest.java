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
package org.eclipse.emf.emfstore.client.directory.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.directory.Directory;
import org.eclipse.emf.emfstore.client.directory.Element;
import org.eclipse.emf.emfstore.client.directory.Node;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectories;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectory;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests the folder tree's merge rules: concurrent offline changes that EMFStore merges without a conflict but that
 * break the tree's rules are repaired by the sync that brings them together, under the project lease, and the
 * repair reaches the other client as an ordinary change.
 */
public class DirectoryMergeRulesTest extends ESTestWithTwoClients {

	/** Starts the test server. */
	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	/** Stops the test server. */
	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	private static ESLocalProject project(TestClient client) {
		return client.getProject();
	}

	private void shareRoot() throws ESException {
		ProjectDirectories.ensureRoot(project(alice()));
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);
	}

	private static List<String> names(final TestClient client, final String path) {
		return RunESCommand.runReadOnly(new Callable<List<String>>() {
			public List<String> call() {
				final List<String> names = new ArrayList<String>();
				for (final Node child : ((Directory) ProjectDirectories.find(project(client), path)).getChildren()) {
					names.add(child.getName());
				}
				Collections.sort(names);
				return names;
			}
		});
	}

	private static int rootCount(TestClient client) {
		int roots = 0;
		for (final EObject element : project(client).getModelElements()) {
			if (element instanceof ProjectDirectory) {
				roots++;
			}
		}
		return roots;
	}

	@Test
	public void sameNameCreatedOfflineIsRenamedOnceBySync() throws Exception {
		shareRoot();
		final String alicesX = alice().idOf(ProjectDirectories.mkdirs(project(alice()), "/x")).getId(); //$NON-NLS-1$
		final String bobsX = bob().idOf(ProjectDirectories.mkdirs(project(bob()), "/x")).getId(); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);
		alice().sync(ConflictPolicy.FAIL);

		final List<String> expected = Arrays.asList("x", "x (2)"); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(expected, names(alice(), "/")); //$NON-NLS-1$
		assertEquals(expected, names(bob(), "/")); //$NON-NLS-1$
		final String keeper = alicesX.compareTo(bobsX) < 0 ? alicesX : bobsX;
		assertEquals(keeper, alice().idOf(ProjectDirectories.find(project(alice()), "/x")).getId()); //$NON-NLS-1$
		assertEquals(0, ProjectDirectories.repair(project(alice())));
		assertConverged();
	}

	@Test
	public void elementAndDirectoryWithTheSameNameAreRepaired() throws Exception {
		shareRoot();
		final TestElement doc = alice().addElement("report"); //$NON-NLS-1$
		ProjectDirectories.add(project(alice()), ProjectDirectories.getRoot(project(alice())), "report", doc); //$NON-NLS-1$
		ProjectDirectories.mkdirs(project(bob()), "/report"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);
		alice().sync(ConflictPolicy.FAIL);

		assertEquals(Arrays.asList("report", "report (2)"), names(alice(), "/")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		assertConverged();
	}

	@Test
	public void rootsCreatedOfflineAreFoldedBySync() throws Exception {
		ProjectDirectories.mkdirs(project(alice()), "/a/shared"); //$NON-NLS-1$
		ProjectDirectories.mkdirs(project(bob()), "/b"); //$NON-NLS-1$
		ProjectDirectories.mkdirs(project(bob()), "/a"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);
		alice().sync(ConflictPolicy.FAIL);

		assertEquals(1, rootCount(alice()));
		assertEquals(1, rootCount(bob()));
		assertEquals(Arrays.asList("a", "a (2)", "b"), names(bob(), "/")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		assertConverged();
	}

	@Test
	public void plainUpdateRenamesOnlyTheOwnEntry() throws Exception {
		shareRoot();
		final String alicesX = alice().idOf(ProjectDirectories.mkdirs(project(alice()), "/x")).getId(); //$NON-NLS-1$
		ProjectDirectories.mkdirs(project(bob()), "/x"); //$NON-NLS-1$
		alice().commit();
		bob().update();
		assertEquals(Arrays.asList("x", "x (2)"), names(bob(), "/")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		assertEquals(alicesX, bob().idOf(ProjectDirectories.find(project(bob()), "/x")).getId()); //$NON-NLS-1$

		bob().commit();
		alice().update();
		assertFalse(project(alice()).hasUncommitedChanges());
		assertEquals(Arrays.asList("x", "x (2)"), names(alice(), "/")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		assertConverged();
	}

	@Test
	public void plainUpdateRenamesARenamedAndAMovedEntry() throws Exception {
		shareRoot();
		final Directory a = ProjectDirectories.mkdirs(project(alice()), "/a"); //$NON-NLS-1$
		ProjectDirectories.mkdirs(project(alice()), "/b/c"); //$NON-NLS-1$
		alice().commit();
		bob().update();
		ProjectDirectories.rename(project(alice()), a, "x"); //$NON-NLS-1$
		ProjectDirectories.mkdirs(project(alice()), "/c"); //$NON-NLS-1$
		alice().commit();
		ProjectDirectories.rename(project(bob()), ProjectDirectories.find(project(bob()), "/b"), "x"); //$NON-NLS-1$ //$NON-NLS-2$
		ProjectDirectories.move(project(bob()), ProjectDirectories.find(project(bob()), "/x/c"), //$NON-NLS-1$
			ProjectDirectories.getRoot(project(bob())), null);
		bob().update();
		final List<String> expected = Arrays.asList("c", "c (2)", "x", "x (2)"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		assertEquals(expected, names(bob(), "/")); //$NON-NLS-1$
		bob().commit();
		alice().update();
		assertEquals(expected, names(alice(), "/")); //$NON-NLS-1$
		assertConverged();
	}

	@Test
	public void clashesOfCommittedEntriesWaitForASync() throws Exception {
		shareRoot();
		final Directory a = ProjectDirectories.mkdirs(project(alice()), "/a"); //$NON-NLS-1$
		final Directory b = ProjectDirectories.mkdirs(project(alice()), "/b"); //$NON-NLS-1$
		alice().edit(new Callable<Void>() {
			public Void call() {
				// around the check of rename()
				a.setName("x"); //$NON-NLS-1$
				b.setName("x"); //$NON-NLS-1$
				return null;
			}
		});
		alice().commit();
		bob().update();
		assertFalse(project(bob()).hasUncommitedChanges());

		alice().addElement("more"); //$NON-NLS-1$
		alice().commit();
		bob().addElement("other"); //$NON-NLS-1$
		bob().update();
		assertEquals(Arrays.asList("x", "x"), names(bob(), "/")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		bob().sync(ConflictPolicy.FAIL);
		alice().sync(ConflictPolicy.FAIL);
		assertEquals(Arrays.asList("x", "x (2)"), names(alice(), "/")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		assertConverged();
	}

	@Test
	public void anEntryMovedOutOfADeletedDirectoryKeepsItsDocument() throws Exception {
		shareRoot();
		final TestElement content = alice().addElement("doc"); //$NON-NLS-1$
		final Element doc = ProjectDirectories.add(project(alice()),
			ProjectDirectories.mkdirs(project(alice()), "/a"), "doc", content); //$NON-NLS-1$ //$NON-NLS-2$
		ProjectDirectories.mkdirs(project(alice()), "/b"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);

		ProjectDirectories.move(project(alice()), doc, (Directory) ProjectDirectories.find(project(alice()), "/b"), //$NON-NLS-1$
			null);
		ProjectDirectories.delete(project(bob()), ProjectDirectories.find(project(bob()), "/a")); //$NON-NLS-1$
		bob().sync(ConflictPolicy.FAIL);
		alice().sync(ConflictPolicy.MINE_WINS);
		bob().sync(ConflictPolicy.FAIL);

		final Element moved = (Element) ProjectDirectories.find(project(bob()), "/b/doc"); //$NON-NLS-1$
		assertEquals("doc", ((TestElement) moved.getContent()).getName()); //$NON-NLS-1$
		assertConverged();
	}

	@Test
	public void aDirectoryMovedOutOfADeletedDirectoryKeepsItsDocuments() throws Exception {
		aKeptDirectoryKeepsItsDocuments(true);
	}

	@Test
	public void aRenamedDirectoryKeepsItsDocuments() throws Exception {
		aKeptDirectoryKeepsItsDocuments(false);
	}

	private void aKeptDirectoryKeepsItsDocuments(boolean move) throws Exception {
		shareRoot();
		ProjectDirectories.add(project(alice()), ProjectDirectories.mkdirs(project(alice()), "/a/sub/deep"), "doc", //$NON-NLS-1$ //$NON-NLS-2$
			alice().addElement("doc")); //$NON-NLS-1$
		ProjectDirectories.mkdirs(project(alice()), "/b"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);

		final Node sub = ProjectDirectories.find(project(alice()), "/a/sub"); //$NON-NLS-1$
		if (move) {
			ProjectDirectories.move(project(alice()), sub,
				(Directory) ProjectDirectories.find(project(alice()), "/b"), null); //$NON-NLS-1$
		} else {
			ProjectDirectories.rename(project(alice()), sub, "new"); //$NON-NLS-1$
		}
		ProjectDirectories.delete(project(bob()), ProjectDirectories.find(project(bob()), "/a")); //$NON-NLS-1$
		bob().sync(ConflictPolicy.FAIL);
		alice().sync(ConflictPolicy.MINE_WINS);
		bob().sync(ConflictPolicy.FAIL);

		final Element kept = (Element) ProjectDirectories.find(project(bob()),
			move ? "/b/sub/deep/doc" : "/a/new/deep/doc"); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("doc", ((TestElement) kept.getContent()).getName()); //$NON-NLS-1$
		assertConverged();
	}

	@Test
	public void moveIntoADirectoryDeletedOffline() throws Exception {
		shareRoot();
		final TestElement content = alice().addElement("doc"); //$NON-NLS-1$
		final Element doc = ProjectDirectories.add(project(alice()),
			ProjectDirectories.mkdirs(project(alice()), "/a"), "doc", content); //$NON-NLS-1$ //$NON-NLS-2$
		ProjectDirectories.mkdirs(project(alice()), "/b"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);

		ProjectDirectories.move(project(alice()), doc, (Directory) ProjectDirectories.find(project(alice()), "/b"), //$NON-NLS-1$
			null);
		ProjectDirectories.delete(project(bob()), ProjectDirectories.find(project(bob()), "/b")); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.MINE_WINS);
		alice().sync(ConflictPolicy.FAIL);

		// bob's delete wins the conflict, so the document's new directory is gone, and it goes to the root
		assertNull(ProjectDirectories.find(project(alice()), "/b")); //$NON-NLS-1$
		assertNull(ProjectDirectories.find(project(alice()), "/a/doc")); //$NON-NLS-1$
		assertTrue(ProjectDirectories.find(project(alice()), "/doc") instanceof Element); //$NON-NLS-1$
		assertTrue(project(alice()).contains(content));
		assertConverged();
	}

	@Test
	public void deleteAgainstAnOfflineAdd() throws Exception {
		shareRoot();
		ProjectDirectories.mkdirs(project(alice()), "/a"); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);

		ProjectDirectories.delete(project(alice()), ProjectDirectories.find(project(alice()), "/a")); //$NON-NLS-1$
		final TestElement content = bob().addElement("new"); //$NON-NLS-1$
		ProjectDirectories.add(project(bob()), (Directory) ProjectDirectories.find(project(bob()), "/a"), "new", //$NON-NLS-1$ //$NON-NLS-2$
			content);
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.MINE_WINS);
		alice().sync(ConflictPolicy.FAIL);

		// bob's add wins the conflict, so alice's delete is dropped and the directory comes back with the new entry
		assertTrue(ProjectDirectories.find(project(alice()), "/a") instanceof Directory); //$NON-NLS-1$
		assertTrue(ProjectDirectories.find(project(alice()), "/a/new") instanceof Element); //$NON-NLS-1$
		assertConverged();
	}
}
