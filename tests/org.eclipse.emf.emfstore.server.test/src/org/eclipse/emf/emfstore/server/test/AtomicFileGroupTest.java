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
package org.eclipse.emf.emfstore.server.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.TreeSet;

import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Tests that a group of files saved with {@link AtomicFileGroup} lands together or not at all.
 */
public class AtomicFileGroupTest {

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private File directory;

	@Before
	public void setUp() throws IOException {
		directory = folder.newFolder("ps"); //$NON-NLS-1$
		write(new File(directory, "a"), "old a"); //$NON-NLS-1$ //$NON-NLS-2$
		write(new File(directory, "b"), "old b"); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void aCommittedGroupReplacesEveryFile() throws IOException {
		final AtomicFileGroup group = AtomicFileGroup.begin(directory);
		try {
			writeThroughGroup("a", "new a"); //$NON-NLS-1$ //$NON-NLS-2$
			writeThroughGroup("b", "new b"); //$NON-NLS-1$ //$NON-NLS-2$
			assertEquals("old a", read("a")); //$NON-NLS-1$ //$NON-NLS-2$
			group.commit();
		} finally {
			group.close();
		}
		assertEquals("new a", read("a")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("new b", read("b")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(new TreeSet<String>(Arrays.asList("a", "b")), names()); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void aGroupClosedWithoutCommittingKeepsTheOldFiles() throws IOException {
		final AtomicFileGroup group = AtomicFileGroup.begin(directory);
		try {
			writeThroughGroup("a", "new a"); //$NON-NLS-1$ //$NON-NLS-2$
		} finally {
			group.close();
		}
		assertEquals("old a", read("a")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(new TreeSet<String>(Arrays.asList("a", "b")), names()); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void aFailedWriteDiscardsTheWholeGroup() throws IOException {
		final AtomicFileGroup group = AtomicFileGroup.begin(directory);
		try {
			writeThroughGroup("a", "new a"); //$NON-NLS-1$ //$NON-NLS-2$
			AtomicFileGroup.fail();
			group.commit();
			fail("a failed group must not commit"); //$NON-NLS-1$
		} catch (final IOException expected) {
			// the group was discarded
		} finally {
			group.close();
		}
		assertEquals("old a", read("a")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(new TreeSet<String>(Arrays.asList("a", "b")), names()); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void aNestedGroupWritesOnlyWithTheOutermostCommit() throws IOException {
		final AtomicFileGroup outer = AtomicFileGroup.begin(directory);
		try {
			final AtomicFileGroup inner = AtomicFileGroup.begin(directory);
			try {
				writeThroughGroup("a", "new a"); //$NON-NLS-1$ //$NON-NLS-2$
				inner.commit();
			} finally {
				inner.close();
			}
			assertEquals("old a", read("a")); //$NON-NLS-1$ //$NON-NLS-2$
			writeThroughGroup("b", "new b"); //$NON-NLS-1$ //$NON-NLS-2$
			outer.commit();
		} finally {
			outer.close();
		}
		assertEquals("new a", read("a")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("new b", read("b")); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void aNestedGroupClosedWithoutCommittingDiscardsTheOuterOne() throws IOException {
		final AtomicFileGroup outer = AtomicFileGroup.begin(directory);
		try {
			writeThroughGroup("a", "new a"); //$NON-NLS-1$ //$NON-NLS-2$
			AtomicFileGroup.begin(directory).close();
			outer.commit();
			fail("the outer group must not commit"); //$NON-NLS-1$
		} catch (final IOException expected) {
			// the group was discarded
		} finally {
			outer.close();
		}
		assertEquals("old a", read("a")); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void filesOutsideTheDirectoryAreWrittenDirectly() throws IOException {
		final File other = folder.newFile("other"); //$NON-NLS-1$
		final AtomicFileGroup group = AtomicFileGroup.begin(directory);
		try {
			assertEquals(other, AtomicFileGroup.target(other));
		} finally {
			group.close();
		}
		assertEquals(new File(directory, "a"), AtomicFileGroup.target(new File(directory, "a"))); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void recoveryFinishesAGroupWhoseMarkerWasWritten() throws IOException {
		// a crash after the marker and the rename of a, before the rename of b
		write(new File(directory, "a"), "new a"); //$NON-NLS-1$ //$NON-NLS-2$
		write(new File(directory, "b" + AtomicFileGroup.STAGED_SUFFIX), "new b"); //$NON-NLS-1$ //$NON-NLS-2$
		write(new File(directory, AtomicFileGroup.MARKER), "a\nb"); //$NON-NLS-1$
		AtomicFileGroup.recover(directory);
		assertEquals("new a", read("a")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("new b", read("b")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(new TreeSet<String>(Arrays.asList("a", "b")), names()); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void recoveryDiscardsAGroupWithoutMarker() throws IOException {
		// a crash after a was staged, before the marker
		write(new File(directory, "a" + AtomicFileGroup.STAGED_SUFFIX), "new a"); //$NON-NLS-1$ //$NON-NLS-2$
		write(new File(directory, AtomicFileGroup.MARKER + ".new"), "a"); //$NON-NLS-1$ //$NON-NLS-2$
		AtomicFileGroup.recover(directory);
		assertEquals("old a", read("a")); //$NON-NLS-1$ //$NON-NLS-2$
		assertFalse(new File(directory, "a" + AtomicFileGroup.STAGED_SUFFIX).exists()); //$NON-NLS-1$
		assertTrue(names().contains("b")); //$NON-NLS-1$
	}

	private void writeThroughGroup(String name, String content) throws IOException {
		final OutputStream out = AtomicFileGroup.openOutputStream(new File(directory, name));
		try {
			out.write(content.getBytes(StandardCharsets.UTF_8));
		} finally {
			out.close();
		}
	}

	private static void write(File file, String content) throws IOException {
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
	}

	private String read(String name) throws IOException {
		return new String(Files.readAllBytes(new File(directory, name).toPath()), StandardCharsets.UTF_8);
	}

	private TreeSet<String> names() {
		return new TreeSet<String>(Arrays.asList(directory.list()));
	}
}
