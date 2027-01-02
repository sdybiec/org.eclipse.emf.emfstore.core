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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.admin.AdminCli;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.CompressedFiles;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.junit.After;
import org.junit.Test;

/**
 * Stored changes and project states can be compressed, and the server reads them either way.
 */
public class StorageCompressionTest extends AbstractAdministrationTest {

	private static final String EVERY = ServerConfiguration.PROJECTSTATE_VERSION_PERSISTENCE_EVERYXVERSIONS_X;

	/** Leaves nothing for other tests. */
	@After
	public void removeListener() {
		AtomicFileGroup.setStepListener(null);
		System.clearProperty(ServerConfiguration.STORAGE_COMPRESSION);
	}

	private static Path folder(ESLocalProject project) {
		return home().toPath().resolve("project-" + projectId(project).getId());
	}

	private static Set<String> compressed(Path folder) throws IOException {
		final Set<String> result = new TreeSet<String>();
		try (Stream<Path> files = Files.list(folder)) {
			for (final Path file : files.filter(Files::isRegularFile).toList()) {
				if (CompressedFiles.isCompressed(file)) {
					result.add(file.getFileName().toString());
				}
			}
		}
		return result;
	}

	private static Map<String, byte[]> content(Path folder) throws IOException {
		final Map<String, byte[]> result = new TreeMap<String, byte[]>();
		try (Stream<Path> files = Files.list(folder)) {
			for (final Path file : files.filter(Files::isRegularFile).toList()) {
				if (file.toString().endsWith(".ucp") || file.toString().endsWith(".ups")) {
					result.put(file.getFileName().toString(), Files.readAllBytes(file));
				}
			}
		}
		return result;
	}

	private static Set<String> names(String... names) {
		return new TreeSet<String>(Arrays.asList(names));
	}

	private void assertAllComplete(int versions) throws Exception {
		for (int version = 1; version <= versions; version++) {
			assertComplete(version);
		}
		final Map<String, Object> check = object("check");
		assertEquals(check.toString(), Boolean.TRUE, check.get("ok"));
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> convert(String project) {
		return ((List<Map<String, Object>>) object("storage-convert", project).get("projects")).get(0);
	}

	/**
	 * A new server compresses changes at once, and a project state that it keeps when the next version replaces it.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aNewServerCompresses() throws Exception {
		assumeFalse(ServerConfiguration.useFileBasedChangePackageOnServer());
		restartWith(EVERY, "2");
		final ESLocalProject project = shareWithVersions(4);
		assertEquals(names("changepackage-1.ucp", "changepackage-2.ucp", "changepackage-3.ucp", "changepackage-4.ucp",
			"projectstate-0.ups", "projectstate-2.ups"), compressed(folder(project)));
		assertTrue("the latest state is there, uncompressed", Files.exists(folder(project).resolve("projectstate-4.ups")));
		assertFalse(Files.exists(folder(project).resolve("projectstate-3.ups")));
		assertEquals(6L, storage().get("compressedFiles"));

		assertAllComplete(4);
		ServerUtil.stopServer();
		start();
		assertAllComplete(4);
		project.getUsersession().refresh();
		commitElement(project);
		assertAllComplete(5);
	}

	/**
	 * Without the setting, as on a server that was there before, files stay readable for older servers.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void withoutTheSettingNothingIsCompressed() throws Exception {
		for (final String value : new String[] { "", "0", "much" }) {
			restartWith(ServerConfiguration.STORAGE_COMPRESSION, value);
			final ESLocalProject project = share("plain " + value);
			commitElement(project);
			commitElement(project);
			assertEquals(Collections.emptySet(), compressed(folder(project)));
		}
	}

	/**
	 * The command applies the setting to what is there, in both directions, and loses nothing.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void filesAreConverted() throws Exception {
		assumeFalse(ServerConfiguration.useFileBasedChangePackageOnServer());
		restartWith(ServerConfiguration.STORAGE_COMPRESSION, "0");
		restartWith(EVERY, "2");
		final ESLocalProject project = shareWithVersions(4);
		final Map<String, byte[]> before = content(folder(project));
		assertEquals(0L, convert("all").get("files"));

		restartWith(ServerConfiguration.STORAGE_COMPRESSION, "1");
		assertAllComplete(4);
		final Map<String, Object> result = convert((String) storage().get("id"));
		assertEquals(6L, result.get("files"));
		assertTrue(result.toString(), (Long) result.get("bytesAfter") < (Long) result.get("bytesBefore"));
		assertEquals(Collections.emptyList(), result.get("failed"));
		assertEquals(before.keySet(), content(folder(project)).keySet());
		assertEquals(6, compressed(folder(project)).size());
		assertFalse(compressed(folder(project)).contains("projectstate-4.ups"));
		assertAllComplete(4);
		assertEquals("a second run finds nothing to do", 0L, convert("all").get("files"));

		project.getUsersession().refresh();
		commitElement(project);
		restartWith(ServerConfiguration.STORAGE_COMPRESSION, "0");
		assertAllComplete(5);
		assertEquals("six, the new changes and the state they replaced", 8L, convert("all").get("files"));
		assertEquals(Collections.emptySet(), compressed(folder(project)));
		final Map<String, byte[]> after = content(folder(project));
		for (final Map.Entry<String, byte[]> file : before.entrySet()) {
			assertArrayEquals(file.getKey(), file.getValue(), after.get(file.getKey()));
		}
		assertAllComplete(5);
		refused("no project with the id", "storage-convert", "../x");
		assertEquals(AdminCli.USAGE, run("storage-convert"));
	}

	/**
	 * A damaged file is reported and left as it is. The others are converted.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aDamagedFileIsReported() throws Exception {
		assumeFalse(ServerConfiguration.useFileBasedChangePackageOnServer());
		final ESLocalProject project = shareWithVersions(3);
		restartWith(ServerConfiguration.STORAGE_COMPRESSION, "0");
		final Path changes = folder(project).resolve("changepackage-2.ucp");
		final byte[] damaged = Arrays.copyOf(Files.readAllBytes(changes), 200);
		Files.write(changes, damaged);

		assertEquals(AdminCli.FAILED, run("storage-convert", "all", "--json", "--home", home().getPath()));
		assertTrue(output, Json.parseObject(output).toString().contains("changepackage-2.ucp"));
		assertEquals(names("changepackage-2.ucp"), compressed(folder(project)));
		assertArrayEquals(damaged, Files.readAllBytes(changes));
		assertFalse(Files.exists(folder(project).resolve("changepackage-2.ucp" + AtomicFileGroup.STAGED_SUFFIX)));
		assertComplete(1);
		assertEquals(AdminCli.FAILED, run("check", "--home", home().getPath()));
	}

	/**
	 * A project state that is saved because the history before it is trimmed is compressed, too.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void trimmedProjectsAreCompressed() throws Exception {
		assumeFalse(ServerConfiguration.useFileBasedChangePackageOnServer());
		final ESLocalProject project = shareWithVersions(5);
		assertEquals(3L, trim("--keep-versions", "2", "--force", "--yes").get("completeFrom"));
		assertEquals(names("projectstate-3.ups", "changepackage-4.ucp", "changepackage-5.ucp"),
			compressed(folder(project)));
		for (int version = 3; version <= 5; version++) {
			assertComplete(version);
		}
	}

	/**
	 * A server that keeps changes in files of their own reads them from the end, so only project states are compressed.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void changesInFilesOfTheirOwnStayAsTheyAre() throws Exception {
		assumeTrue(ServerConfiguration.useFileBasedChangePackageOnServer());
		restartWith(EVERY, "2");
		final ESLocalProject project = shareWithVersions(4);
		assertEquals(names("projectstate-0.ups", "projectstate-2.ups"), compressed(folder(project)));
		assertEquals(0L, convert("all").get("files"));
		assertAllComplete(4);
		restartWith(ServerConfiguration.STORAGE_COMPRESSION, "0");
		assertEquals(2L, convert("all").get("files"));
		assertAllComplete(4);
	}

	/**
	 * Clients commit while the files are converted back and forth.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void clientsGoOnWorking() throws Exception {
		restartWith(EVERY, "3");
		final ESLocalProject project = shareWithVersions(6);
		final AtomicBoolean done = new AtomicBoolean();
		final AtomicInteger conversions = new AtomicInteger();
		final FutureTask<Void> converter = new FutureTask<Void>(() -> {
			// at least both ways once
			for (int round = 0; round < 2 || !done.get(); round++) {
				System.setProperty(ServerConfiguration.STORAGE_COMPRESSION, String.valueOf(round % 2));
				if (convert("all").get("files").equals(0L)) {
					continue;
				}
				conversions.incrementAndGet();
			}
			return null;
		});
		new Thread(converter, "converter").start();
		try {
			for (int version = 7; version <= 20; version++) {
				commitElement(project);
				assertComplete(version - 5);
			}
		} finally {
			done.set(true);
			converter.get(60, TimeUnit.SECONDS);
		}
		assertTrue(conversions + " conversions", conversions.get() > 1);
		assertAllComplete(20);
	}

	/**
	 * A crash while a file is converted leaves the old one or the new one.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aCrashLosesNothing() throws Exception {
		final byte[] text = "<text/>".repeat(10000).getBytes(StandardCharsets.UTF_8);
		for (int steps = 1; steps <= 3; steps++) {
			final Path folder = Files.createDirectory(temp.resolve("crash" + steps));
			final Path file = Files.write(folder.resolve("projectstate-1.ups"), text);
			final int[] left = { steps };
			AtomicFileGroup.setStepListener(() -> {
				if (--left[0] == 0) {
					throw new IllegalStateException("crash");
				}
			});
			try {
				CompressedFiles.convert(file, 1);
				fail("no crash in step " + steps);
			} catch (final IllegalStateException ex) {
				assertEquals("crash", ex.getMessage());
			}
			AtomicFileGroup.setStepListener(null);
			AtomicFileGroup.recover(folder.toFile());
			assertEquals(List.of(file), Files.list(folder).toList());
			assertArrayEquals(text, CompressedFiles.open(file).readAllBytes());
			assertTrue(CompressedFiles.isCompressed(file));
		}
	}
}
