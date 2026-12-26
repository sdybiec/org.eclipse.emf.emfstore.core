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
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.core.helper.AssembledVersions;
import org.eclipse.emf.emfstore.internal.server.core.subinterfaces.ProjectSubInterfaceImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Version;
import org.eclipse.emf.emfstore.internal.server.storage.XMIServerURIConverter;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.After;
import org.junit.Test;

/**
 * Past versions, which the server assembles from a saved project and the changes after it, and keeps for a while.
 */
@SuppressWarnings("nls")
public class PastVersionsTest extends AbstractAdministrationTest {

	private static final int VERSIONS = 65;
	/** New servers save the whole project this often. */
	private static final int SAVED = 50;

	/** What the client had after each commit. */
	private final List<Long> checksums = new ArrayList<Long>();

	/** Leaves nothing for other tests. */
	@Override
	@After
	public void after() throws Exception {
		System.clearProperty(ServerConfiguration.ASSEMBLED_VERSIONS_MAX);
		AssembledVersions.getInstance().clear();
		super.after();
	}

	private ESLocalProject commitVersions() throws Exception {
		final ESLocalProject project = share("past");
		final Project model = ((ESLocalProjectImpl) project).toInternalAPI().getProject();
		checksums.add(ModelUtil.computeChecksum(model));
		for (int i = 1; i <= VERSIONS; i++) {
			change(project, i);
			project.commit(new NullProgressMonitor());
			checksums.add(ModelUtil.computeChecksum(model));
		}
		AssembledVersions.getInstance().clear();
		return project;
	}

	/* adds, renames, nests and deletes elements */
	private static void change(ESLocalProject project, int number) {
		RunESCommand.run(() -> {
			final TestElement element = Create.testElement();
			element.setName("element " + number);
			project.getModelElements().add(element);
			final TestElement first = (TestElement) project.getModelElements().get(0);
			first.setName("changed " + number);
			if (number % 3 == 0) {
				first.getContainedElements().add(element);
			}
			if (number % 7 == 0) {
				project.getModelElements().remove(1);
			}
			return null;
		});
	}

	private static Version version(int number) {
		return EMFStoreController.getInstance().getServerSpace().getProjects().get(0).getVersions().get(number);
	}

	private static Project get(int number) throws Exception {
		return ProjectSubInterfaceImpl.getProjectFromVersion(version(number));
	}

	private void assertRight(int number) throws Exception {
		assertEquals("version " + number, checksums.get(number).longValue(), ModelUtil.computeChecksum(get(number)));
	}

	/**
	 * Every version is right, in whatever order they are asked for, and with or without kept ones.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void everyVersionIsRightInAnyOrder() throws Exception {
		commitVersions();
		for (final String limit : new String[] { "8", "1", "0" }) {
			System.setProperty(ServerConfiguration.ASSEMBLED_VERSIONS_MAX, limit);
			AssembledVersions.getInstance().clear();
			for (int number = VERSIONS; number >= 0; number--) {
				assertRight(number);
			}
			for (int number = 0; number <= VERSIONS; number++) {
				assertRight(number);
			}
			final Random random = new Random(1);
			for (int i = 0; i < VERSIONS; i++) {
				assertRight(random.nextInt(VERSIONS + 1));
			}
			assertTrue(AssembledVersions.getInstance().size() <= Integer.parseInt(limit));
		}
	}

	/**
	 * A version that was just assembled is there at once.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void keepsWhatWasAssembled() throws Exception {
		commitVersions();
		final Project late = get(SAVED - 1);
		assertSame(late, get(SAVED - 1));
		assertEquals(1, AssembledVersions.getInstance().size());
		get(SAVED);
		assertEquals("a saved version needs no place", 1, AssembledVersions.getInstance().size());
		System.setProperty(ServerConfiguration.ASSEMBLED_VERSIONS_MAX, "0");
		AssembledVersions.getInstance().clear();
		assertNotSame(get(SAVED - 1), get(SAVED - 1));
	}

	/**
	 * What is kept isn't touched when history is trimmed, and doesn't bring back what was trimmed.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void trimmingAndKeptVersions() throws Exception {
		commitVersions();
		final Project kept = get(30);
		get(20);
		assertEquals(30L, trim("--keep-versions", String.valueOf(VERSIONS - 30), "--force", "--yes")
			.get("completeFrom"));
		assertEquals("saving a version must not use the kept project", null, kept.eResource());
		assertTrimmed(20);
		assertRight(30);
		assertRight(31);
		assertRight(VERSIONS);
	}

	/**
	 * A project's folder goes with its last file, and not before.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void deletesOnlyAnEmptyFolder() throws Exception {
		final File folder = Files.createDirectory(temp.resolve("project-x")).toFile();
		final File one = new File(folder, "projectstate-1.ups");
		final File two = new File(folder, "version-1.upv");
		assertTrue(one.createNewFile() && two.createNewFile());
		final XMIServerURIConverter converter = new XMIServerURIConverter();
		converter.delete(URI.createFileURI(one.getPath()), null);
		assertFalse(one.exists());
		assertTrue(two.exists());
		converter.delete(URI.createFileURI(two.getPath()), null);
		assertFalse(folder.exists());
	}
}
