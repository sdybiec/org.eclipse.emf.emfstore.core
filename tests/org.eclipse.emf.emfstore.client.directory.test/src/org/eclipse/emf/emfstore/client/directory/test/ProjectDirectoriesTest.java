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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.edit.command.ChangeCommand;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.directory.Directory;
import org.eclipse.emf.emfstore.client.directory.DirectoryException;
import org.eclipse.emf.emfstore.client.directory.DirectoryFactory;
import org.eclipse.emf.emfstore.client.directory.Element;
import org.eclipse.emf.emfstore.client.directory.Node;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectories;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectory;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithTwoClients;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests the folder API with two clients of one shared project: folder changes are recorded, synced and merged
 * like any other change, entries keep their ids, and refused changes leave the tree unchanged.
 */
public class ProjectDirectoriesTest extends ESTestWithTwoClients {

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

	/** Both clients get the same root: alice creates it and commits, bob updates. */
	private void shareRoot() throws ESException {
		ProjectDirectories.ensureRoot(project(alice()));
		alice().commit();
		bob().update();
	}

	private Element file(TestClient client, String directoryPath, String name) throws DirectoryException {
		final TestElement document = client.addElement(name);
		final Directory directory = ProjectDirectories.mkdirs(project(client), directoryPath);
		return ProjectDirectories.add(project(client), directory, name, document);
	}

	private static String name(final Node node) {
		return RunESCommand.runReadOnly(new Callable<String>() {
			public String call() {
				return node.getPath();
			}
		});
	}

	@Test
	public void treeCreatedByOneClientReachesTheOther() throws Exception {
		shareRoot();
		final Element doc = file(alice(), "/reports/2026", "summary"); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("/reports/2026/summary", name(doc)); //$NON-NLS-1$
		alice().commit();
		bob().update();

		final Node found = ProjectDirectories.find(project(bob()), "/reports/2026/summary"); //$NON-NLS-1$
		assertTrue(found instanceof Element);
		assertEquals("summary", ((TestElement) ((Element) found).getContent()).getName()); //$NON-NLS-1$
		assertEquals(alice().idOf(doc), bob().idOf(found));
		assertSame(ProjectDirectories.getRoot(project(bob())), ProjectDirectories.find(project(bob()), "/")); //$NON-NLS-1$
		assertConverged();
	}

	@Test
	public void filedContentLeavesTheTopLevel() throws Exception {
		shareRoot();
		final TestElement unfiled = alice().addElement("loose"); //$NON-NLS-1$
		final Element doc = file(alice(), "/a", "doc"); //$NON-NLS-1$ //$NON-NLS-2$

		final List<EObject> loose = ProjectDirectories.getUnfiled(project(alice()));
		assertTrue(loose.contains(unfiled));
		assertFalse(loose.contains(doc.getContent()));
		assertFalse(loose.contains(ProjectDirectories.getRoot(project(alice()))));
		assertSame(doc, ProjectDirectories.findElement(doc.getContent()));
		assertNull(ProjectDirectories.findElement(unfiled));
		alice().commit();
		bob().update();
		assertConverged();
	}

	@Test
	public void moveAndRenameKeepIdsAcrossClients() throws Exception {
		shareRoot();
		final Element doc = file(alice(), "/drafts", "doc"); //$NON-NLS-1$ //$NON-NLS-2$
		final Directory drafts = (Directory) ProjectDirectories.find(project(alice()), "/drafts"); //$NON-NLS-1$
		alice().commit();
		bob().update();

		final Directory published = ProjectDirectories.mkdirs(project(alice()), "/published"); //$NON-NLS-1$
		ProjectDirectories.move(project(alice()), doc, published, "final"); //$NON-NLS-1$
		ProjectDirectories.rename(project(alice()), drafts, "old-drafts"); //$NON-NLS-1$
		alice().commit();
		bob().update();

		final Node moved = ProjectDirectories.find(project(bob()), "/published/final"); //$NON-NLS-1$
		assertNotNull(moved);
		assertEquals(alice().idOf(doc), bob().idOf(moved));
		assertNotNull(ProjectDirectories.find(project(bob()), "/old-drafts")); //$NON-NLS-1$
		assertNull(ProjectDirectories.find(project(bob()), "/drafts")); //$NON-NLS-1$
		assertConverged();
	}

	@Test
	public void offlineChangesInDifferentDirectoriesMerge() throws Exception {
		shareRoot();
		ProjectDirectories.mkdirs(project(alice()), "/a"); //$NON-NLS-1$
		ProjectDirectories.mkdirs(project(alice()), "/b"); //$NON-NLS-1$
		alice().commit();
		bob().update();

		file(alice(), "/a", "from-alice"); //$NON-NLS-1$ //$NON-NLS-2$
		file(bob(), "/b", "from-bob"); //$NON-NLS-1$ //$NON-NLS-2$
		alice().commit();
		bob().update(TestClient.ConflictPolicy.FAIL);
		bob().commit();
		alice().update();

		for (final TestClient client : new TestClient[] { alice(), bob() }) {
			assertNotNull(ProjectDirectories.find(project(client), "/a/from-alice")); //$NON-NLS-1$
			assertNotNull(ProjectDirectories.find(project(client), "/b/from-bob")); //$NON-NLS-1$
		}
		assertConverged();
	}

	@Test
	public void deletingADirectoryDeletesItsContent() throws Exception {
		shareRoot();
		final Element doc = file(alice(), "/old/nested", "doc"); //$NON-NLS-1$ //$NON-NLS-2$
		final EObject content = doc.getContent();
		alice().commit();
		bob().update();
		final EObject bobsContent = bob().find(content, alice());
		assertNotNull(bobsContent);

		ProjectDirectories.delete(project(alice()), ProjectDirectories.find(project(alice()), "/old")); //$NON-NLS-1$
		alice().commit();
		bob().update();

		assertNull(ProjectDirectories.find(project(bob()), "/old")); //$NON-NLS-1$
		assertFalse(project(bob()).contains(bobsContent));
		assertConverged();
	}

	@Test
	public void twoRootsCreatedOfflineResolveToTheSameRoot() throws Exception {
		// ids, not objects: an update re-creates the local root as a new object
		final String alicesRoot = alice().idOf(ProjectDirectories.ensureRoot(project(alice()))).getId();
		final String bobsRoot = bob().idOf(ProjectDirectories.ensureRoot(project(bob()))).getId();
		alice().commit();
		bob().update(TestClient.ConflictPolicy.FAIL);
		bob().commit();
		alice().update();

		final ProjectDirectory aliceSees = ProjectDirectories.getRoot(project(alice()));
		final ProjectDirectory bobSees = ProjectDirectories.getRoot(project(bob()));
		assertEquals(alice().idOf(aliceSees), bob().idOf(bobSees));
		final String expected = alicesRoot.compareTo(bobsRoot) < 0 ? alicesRoot : bobsRoot;
		assertEquals(expected, alice().idOf(aliceSees).getId());
		int roots = 0;
		for (final EObject element : project(alice()).getModelElements()) {
			if (element instanceof ProjectDirectory) {
				roots++;
			}
		}
		assertEquals("both roots are kept until the merge rules fold them", 2, roots); //$NON-NLS-1$
		assertConverged();
	}

	@Test
	public void refusedChangesLeaveTheTreeUnchanged() throws Exception {
		shareRoot();
		final ESLocalProject project = project(alice());
		final Element doc = file(alice(), "/a/b", "doc"); //$NON-NLS-1$ //$NON-NLS-2$
		final Directory a = (Directory) ProjectDirectories.find(project, "/a"); //$NON-NLS-1$
		final Directory b = (Directory) ProjectDirectories.find(project, "/a/b"); //$NON-NLS-1$
		final ProjectDirectory root = ProjectDirectories.getRoot(project);
		alice().commit();

		for (final String bad : new String[] { "", "x/y", ".", ".." }) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			assertRefused(new Change() {
				public void run() throws DirectoryException {
					ProjectDirectories.rename(project, doc, bad);
				}
			});
		}
		assertRefused(new Change() {
			public void run() throws DirectoryException {
				ProjectDirectories.move(project, a, b, null);
			}
		});
		assertRefused(new Change() {
			public void run() throws DirectoryException {
				ProjectDirectories.move(project, a, a, null);
			}
		});
		assertRefused(new Change() {
			public void run() throws DirectoryException {
				ProjectDirectories.rename(project, root, "root"); //$NON-NLS-1$
			}
		});
		assertRefused(new Change() {
			public void run() throws DirectoryException {
				ProjectDirectories.delete(project, root);
			}
		});
		assertRefused(new Change() {
			public void run() throws DirectoryException {
				ProjectDirectories.mkdirs(project, "/a/b/doc/c"); //$NON-NLS-1$
			}
		});
		assertRefused(new Change() {
			public void run() throws DirectoryException {
				ProjectDirectories.mkdirs(project, "/a"); //$NON-NLS-1$
				ProjectDirectories.add(project, a, "b", alice().addElement("clash")); //$NON-NLS-1$ //$NON-NLS-2$
			}
		});
		assertRefused(new Change() {
			public void run() throws DirectoryException {
				ProjectDirectories.add(project, root, "doc2", doc.getContent()); //$NON-NLS-1$
			}
		});
		assertRefused(new Change() {
			public void run() throws DirectoryException {
				ProjectDirectories.add(project, root, "dir", DirectoryFactory.eINSTANCE.createDirectory()); //$NON-NLS-1$
			}
		});
		assertRefused(new Change() {
			public void run() throws DirectoryException {
				ProjectDirectories.move(project, doc, DirectoryFactory.eINSTANCE.createDirectory(), null);
			}
		});

		assertEquals("/a/b/doc", name(doc)); //$NON-NLS-1$
		assertEquals(1, root.getChildren().size());
		assertEquals(1, a.getChildren().size());
	}

	/** A change expected to be refused. */
	private interface Change {
		void run() throws DirectoryException;
	}

	/** The folder API runs its own commands; inside an application's command they are part of it. */
	@Test
	public void undoRevertsAnApplicationCommandOnce() throws Exception {
		shareRoot();
		final CommandStack stack = ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack();
		stack.flush();
		file(new String[] { "/a", "/b" }, stack); //$NON-NLS-1$ //$NON-NLS-2$
		assertNotNull(ProjectDirectories.find(project(alice()), "/a/doc")); //$NON-NLS-1$
		stack.undo();
		assertNull(ProjectDirectories.find(project(alice()), "/b")); //$NON-NLS-1$
		assertNotNull(ProjectDirectories.find(project(alice()), "/a/doc")); //$NON-NLS-1$
		assertTrue(stack.canUndo());
		stack.undo();
		assertNull(ProjectDirectories.find(project(alice()), "/a")); //$NON-NLS-1$
		assertTrue(ProjectDirectories.getUnfiled(project(alice())).isEmpty());
		assertFalse(stack.canUndo());

		stack.redo();
		stack.redo();
		assertFalse(stack.canRedo());
		assertNotNull(ProjectDirectories.find(project(alice()), "/a/doc")); //$NON-NLS-1$
		assertNotNull(ProjectDirectories.find(project(alice()), "/b/doc")); //$NON-NLS-1$
		alice().sync(ConflictPolicy.FAIL);
		bob().sync(ConflictPolicy.FAIL);
		assertNotNull(ProjectDirectories.find(project(bob()), "/b/doc")); //$NON-NLS-1$
	}

	private void file(String[] directories, CommandStack stack) {
		for (final String directory : directories) {
			stack.execute(new ChangeCommand(alice().getInternalProject()) {
				@Override
				protected void doExecute() {
					try {
						final TestElement content = TestmodelFactory.eINSTANCE.createTestElement();
						project(alice()).getModelElements().add(content);
						ProjectDirectories.add(project(alice()), ProjectDirectories.mkdirs(project(alice()), directory),
							"doc", content); //$NON-NLS-1$
					} catch (final DirectoryException ex) {
						throw new IllegalStateException(ex);
					}
				}
			});
		}
	}

	private static void assertRefused(Change change) {
		try {
			change.run();
			fail("The change was not refused"); //$NON-NLS-1$
		} catch (final DirectoryException expected) {
			// refused
		}
	}
}
