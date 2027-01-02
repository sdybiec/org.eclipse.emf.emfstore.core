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
package org.eclipse.emf.emfstore.internal.client.test.workspace;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.commons.io.FileUtils;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.WorkspaceLocator;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Two processes can't use the same workspace directory: the one that saves last would drop the other's projects.
 */
public class WorkspaceLockTest {

	private static final String ID = "locked"; //$NON-NLS-1$
	private static final String PROPERTY = "emfstore.workspace.lock"; //$NON-NLS-1$

	/** Locks the file as another EMFStore does, says whether it could, and keeps it until it is killed. */
	private static final String OTHER = """
		import java.nio.channels.FileChannel;
		import java.nio.file.*;
		public class Other {
			public static void main(String[] args) throws Exception {
				Path file = Path.of(args[0]);
				Files.createDirectories(file.getParent());
				FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
				System.out.println(channel.tryLock() != null ? "locked" : "refused");
				System.in.read();
			}
		}
		"""; //$NON-NLS-1$

	private File directory;
	private Process other;
	private Path source;

	@Before
	public void before() throws IOException {
		directory = new File(Configuration.getFileInfo().getWorkspaceDirectory(), WorkspaceLocator.toDirectoryName(ID));
		FileUtils.deleteDirectory(directory);
		source = Files.createTempDirectory("other").resolve("Other.java"); //$NON-NLS-1$ //$NON-NLS-2$
		Files.writeString(source, OTHER);
	}

	@After
	public void after() throws Exception {
		System.clearProperty(PROPERTY);
		if (other != null) {
			other.destroyForcibly().waitFor();
		}
		final ESWorkspaceProviderImpl workspace = WorkspaceLocator.find(ID);
		if (workspace != null) {
			workspace.dispose();
		}
		FileUtils.deleteDirectory(directory);
		FileUtils.deleteDirectory(source.getParent().toFile());
	}

	/** @return what another process says when it locks the workspace */
	private String otherLocks() throws IOException {
		final ProcessBuilder builder = new ProcessBuilder(
			Path.of(System.getProperty("java.home"), "bin", "java").toString(), source.toString(), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			new File(directory, "workspace.lock").getPath()); //$NON-NLS-1$
		other = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start();
		return other.inputReader(StandardCharsets.UTF_8).readLine();
	}

	@Test
	public void aWorkspaceOfAnotherProcessIsRefusedAndLeftAlone() throws Exception {
		assertEquals("locked", otherLocks()); //$NON-NLS-1$
		try {
			WorkspaceLocator.getWorkspaceById(ID);
			fail("Two processes use the same workspace"); //$NON-NLS-1$
		} catch (final IllegalStateException expected) {
			assertTrue(expected.getMessage(), expected.getMessage().contains("Another program uses the workspace")); //$NON-NLS-1$
			assertTrue(expected.getMessage(), expected.getMessage().contains(directory.getName()));
		}
		assertFalse(new File(directory, "workspace.ucw").exists()); //$NON-NLS-1$

		// the lock ends with the process, however it ends
		other.destroyForcibly().waitFor();
		assertEquals(0, WorkspaceLocator.getWorkspaceById(ID).getWorkspace().getLocalProjects().size());
	}

	@Test
	public void anOpenWorkspaceIsLockedUntilItIsDisposed() throws Exception {
		final ESWorkspaceProviderImpl workspace = WorkspaceLocator.getWorkspaceById(ID);
		assertEquals("refused", otherLocks()); //$NON-NLS-1$
		other.destroyForcibly().waitFor();

		workspace.dispose();
		assertEquals("locked", otherLocks()); //$NON-NLS-1$
	}

	@Test
	public void theLockCanBeTurnedOff() throws Exception {
		System.setProperty(PROPERTY, "false"); //$NON-NLS-1$
		assertEquals("locked", otherLocks()); //$NON-NLS-1$
		assertEquals(0, WorkspaceLocator.getWorkspaceById(ID).getWorkspace().getLocalProjects().size());
	}
}
