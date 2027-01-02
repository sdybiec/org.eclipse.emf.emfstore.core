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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.admin.AdminCli;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESServerMaintenanceException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.junit.Test;

/**
 * Tests that deleted, replaced and damaged projects aren't lost: the trash, the restore of one project, the check of the
 * stored data, and a server whose disk is full.
 */
public class DataProtectionTest extends AbstractAdministrationTest {

	private static String id(ESLocalProject project) {
		return projectId(project).getId();
	}

	private static Path folder(String id) {
		return home().toPath().resolve("project-" + id);
	}

	private void delete(ESLocalProject project, boolean withFiles) throws ESException {
		connection().deleteProject(id(admin), projectId(project), withFiles);
	}

	private String onlyEntry() {
		final List<Map<String, Object>> trash = list("trash");
		assertEquals(trash.toString(), 1, trash.size());
		return (String) trash.get(0).get("entry");
	}

	private static Path kept(String entry, String id) {
		return home().toPath().resolve("trash").resolve(entry).resolve("project-" + id);
	}

	private ESLocalProject checkout(String name) throws ESException {
		for (final ESRemoteProject project : server.getRemoteProjects(admin)) {
			if (project.getProjectName().equals(name)) {
				return project.checkout("copy of " + name, admin, new NullProgressMonitor());
			}
		}
		throw new AssertionError("there is no project " + name);
	}

	private ESLocalProject shareWithAttachment(String name) throws Exception {
		final ESLocalProject project = share(name);
		final File file = File.createTempFile("attachment", ".txt");
		try {
			FileUtils.writeStringToFile(file, "attached", StandardCharsets.UTF_8);
			((ESLocalProjectImpl) project).toInternalAPI().addFile(file);
			commitElement(project);
		} finally {
			file.delete();
		}
		return project;
	}

	private static int attachments(Path folder) {
		final File[] files = folder.resolve("attachment").toFile().listFiles(File::isFile);
		return files == null ? 0 : files.length;
	}

	@SuppressWarnings("unchecked")
	private static List<String> problems(Map<String, Object> check, String id) {
		for (final Map<String, Object> project : (List<Map<String, Object>>) check.get("projects")) {
			if (project.get("id").equals(id)) {
				return (List<String>) project.get("problems");
			}
		}
		throw new AssertionError(id + " was not checked");
	}

	private Map<String, Object> checkFails(String... arguments) {
		final List<String> all = new ArrayList<String>(List.of("check"));
		all.addAll(List.of(arguments));
		all.addAll(List.of("--json", "--home", home().getPath()));
		assertEquals(errors, AdminCli.FAILED, run(all.toArray(new String[0])));
		assertEquals("", errors);
		final Map<String, Object> result = Json.parseObject(output);
		assertEquals(Boolean.FALSE, result.get("ok"));
		return result;
	}

	// ---- trash

	/**
	 * A deleted project comes back with its history, its attachments and the roles of its users, and clients go on with it.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aDeletedProjectComesBack() throws Exception {
		createAlice();
		final ESLocalProject project = shareWithAttachment("precious");
		final String id = id(project);
		cli("user-role", "alice", "writer", id);
		commitElement(project);
		final ESLocalProject other = share("other");

		delete(project, true);
		assertFalse(Files.exists(folder(id)));
		assertEquals(1, list("projects").size());
		assertFalse(list("users").toString(), list("users").toString().contains("writer"));
		final Map<String, Object> deleted = list("trash").get(0);
		assertEquals("precious", deleted.get("name"));
		assertEquals(Duration.ofDays(30), Duration.between(Instant.parse((String) deleted.get("deleted")),
			Instant.parse((String) deleted.get("until"))));
		assertTrue((Long) object("storage").get("trashBytes") > 0);

		// the trash is still there after a restart
		ServerUtil.stopServer();
		start();
		assertEquals(2L, object("trash-restore", onlyEntry()).get("version"));
		assertEquals(Collections.emptyList(), list("trash"));
		assertEquals(2, list("projects").size());
		assertTrue(list("users").toString(), list("users").toString().contains("writer: precious"));
		assertEquals(1, attachments(folder(id)));
		assertEquals(Boolean.TRUE, object("check").get("ok"));

		project.getUsersession().refresh();
		commitElement(project);
		ServerUtil.stopServer();
		start();
		final ESLocalProject checkout = checkout("precious");
		assertEquals(3, checkout.getBaseVersion().getIdentifier());
		assertEquals(3, checkout.getModelElements().size());
		assertTrue(list("users").toString(), list("users").toString().contains("writer: precious"));
		assertEquals(0, other.getBaseVersion().getIdentifier());
	}

	/**
	 * Attachments that stay on the server become part of the project again.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void attachmentsThatStayComeBack() throws Exception {
		final ESLocalProject project = shareWithAttachment("attached");
		delete(project, false);
		assertEquals(1, attachments(folder(id(project))));
		assertEquals(0, attachments(kept(onlyEntry(), id(project))));
		cli("trash-restore", onlyEntry());
		assertEquals(1, attachments(folder(id(project))));
		assertEquals(1, checkout("attached").getModelElements().size());
	}

	/**
	 * What was deleted long ago or purged is gone, and nothing else.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void theTrashIsEmptied() throws Exception {
		for (final String name : new String[] { "old", "new", "purged" }) {
			delete(share(name), true);
		}
		refused("nothing called", "trash-purge", "../project-x");
		refused("nothing called", "trash-restore", "..");
		String old = null;
		for (final Map<String, Object> entry : list("trash")) {
			if ("purged".equals(entry.get("name"))) {
				cli("trash-purge", (String) entry.get("entry"));
			} else if ("old".equals(entry.get("name"))) {
				old = (String) entry.get("entry");
			}
		}
		assertEquals(2, list("trash").size());
		ServerUtil.stopServer();
		final Path note = home().toPath().resolve("trash").resolve(old).resolve("deleted.json");
		final Map<String, Object> content = Json.parseObject(Files.readString(note));
		content.put("deleted", Instant.now().minus(Duration.ofDays(31)));
		Files.writeString(note, Json.write(content));
		start();
		// the timer runs on its own
		for (int i = 0; i < 100 && list("trash").size() > 1; i++) {
			Thread.sleep(50);
		}
		assertEquals("new", list("trash").get(0).get("name"));
		onlyEntry();
		cli("trash-purge", "all");
		assertEquals(Collections.emptyList(), list("trash"));

		restartWith(ServerConfiguration.TRASH_KEEP_DAYS, "0");
		final ESLocalProject project = share("at once");
		delete(project, true);
		assertEquals(Collections.emptyList(), list("trash"));
		assertFalse(Files.exists(folder(id(project))));
	}

	/**
	 * After a crash while a project is deleted, restored or replaced, it is either on the server or in the trash.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aCrashLosesNoProject() throws Exception {
		final ESLocalProject project = shareWithAttachment("crash");
		final String id = id(project);
		final Path before = temp.resolve("before");
		FileUtils.copyDirectory(folder(id).toFile(), before.toFile());
		final byte[] listed = Files.readAllBytes(home().toPath().resolve("storage.uss"));
		delete(project, true);
		final String entry = onlyEntry();

		// no longer listed, but the files are still there: deleting or restoring stopped half-way
		ServerUtil.stopServer();
		Files.move(kept(entry, id), folder(id));
		start();
		assertEquals(entry, onlyEntry());
		assertFalse(Files.exists(folder(id)));
		assertTrue(Files.exists(kept(entry, id)));

		// still listed, but its files are in the trash: replacing stopped half-way, which can happen without a trash, too
		ServerUtil.stopServer();
		Files.write(home().toPath().resolve("storage.uss"), listed);
		restartWith(ServerConfiguration.TRASH_KEEP_DAYS, "0");
		assertEquals(Collections.emptyList(), list("trash"));
		assertEquals(1, checkout("crash").getModelElements().size());
		assertEquals(1, attachments(folder(id)));

		// noted, but not yet deleted
		restartWith(ServerConfiguration.TRASH_KEEP_DAYS, "30");
		delete(project, true);
		ServerUtil.stopServer();
		FileUtils.deleteDirectory(kept(onlyEntryOnDisk(), id).toFile());
		FileUtils.copyDirectory(before.toFile(), folder(id).toFile());
		Files.write(home().toPath().resolve("storage.uss"), listed);
		start();
		assertEquals(Collections.emptyList(), list("trash"));
		assertEquals(1, checkout("crash").getModelElements().size());
		assertEquals(Boolean.TRUE, object("check").get("ok"));
	}

	private static String onlyEntryOnDisk() {
		final String[] names = home().toPath().resolve("trash").toFile().list();
		assertEquals(1, names.length);
		return names[0];
	}

	// ---- one project from a backup

	/**
	 * One project goes back to a backup while the others stay as they are, and even that can be undone.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void oneProjectGoesBack() throws Exception {
		final ESLocalProject project = shareWithAttachment("one");
		final ESLocalProject other = share("other");
		commitElement(project);
		commitElement(other);
		final ESLocalProject early = checkout("one");
		cli("backup");
		commitElement(project);
		commitElement(project);
		commitElement(other);

		final Map<String, Object> restored = object("project-restore", "latest", id(project));
		assertEquals(2L, restored.get("version"));
		assertEquals(4L, restored.get("replacedVersion"));
		assertTrue(restored.toString(), ((String) restored.get("warning")).contains(ServerUtil.superUser()));
		assertEquals(1, attachments(folder(id(project))));
		assertEquals(2, checkout("other").getBaseVersion().getIdentifier());

		// a copy that isn't ahead goes on, one that is ahead can't, not even after the server has caught up
		for (int i = 0; i < 3; i++) {
			commitElement(early);
			final int elements = project.getModelElements().size();
			try {
				project.update(new NullProgressMonitor());
				fail("updated from another history to version " + project.getBaseVersion().getIdentifier());
			} catch (final ESException ex) {
				assertEquals(elements, project.getModelElements().size());
			}
		}
		assertEquals(5, early.getBaseVersion().getIdentifier());
		assertEquals(5, checkout("one").getModelElements().size());
		assertEquals(Boolean.TRUE, object("check").get("ok"));

		// undo
		refused("Delete that one first", "trash-restore", (String) restored.get("trash"));
		delete(early, true);
		cli("trash-restore", (String) restored.get("trash"));
		assertEquals(4, checkout("one").getModelElements().size());
		commitElement(project);
		ServerUtil.stopServer();
		start();
		assertEquals(5, checkout("one").getModelElements().size());
	}

	/**
	 * A copy is a project of its own.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aCopyIsAnotherProject() throws Exception {
		final ESLocalProject project = shareWithAttachment("original");
		cli("backup");
		commitElement(project);
		final Map<String, Object> restored = object("project-restore", "latest", id(project), "--copy", "--name",
			"from the backup");
		assertNotEquals(id(project), restored.get("restored"));
		assertEquals("original (restored)",
			object("project-restore", "latest", id(project), "--copy").get("name"));
		assertEquals(Collections.emptyList(), list("trash"));

		ServerUtil.stopServer();
		start();
		assertEquals(3, list("projects").size());
		final ESLocalProject copy = checkout("from the backup");
		assertEquals(restored.get("restored"), id(copy));
		assertEquals(1, copy.getModelElements().size());
		assertEquals(1, attachments(folder(id(copy))));
		commitElement(copy);
		commitElement(copy);
		project.getUsersession().refresh();
		commitElement(project);
		assertEquals(3, checkout("original").getModelElements().size());
		assertEquals(3, checkout("from the backup").getModelElements().size());
		assertEquals(Boolean.TRUE, object("check").get("ok"));
	}

	/**
	 * A project that isn't on the server any more comes back with the roles it had.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aProjectThatIsGoneComesBackFromABackup() throws Exception {
		createAlice();
		final ESLocalProject project = share("gone");
		commitElement(project);
		cli("user-role", "alice", "reader", id(project));
		final String backup = (String) object("backup").get("backup");
		delete(project, true);
		cli("trash-purge", "all");
		refused("no backup", "project-restore", "../../secret.zip", id(project));
		refused("gone", "project-restore", backup, "nonsense");
		cli("project-restore", Path.of(backup).getFileName().toString(), id(project));
		assertTrue(list("users").toString(), list("users").toString().contains("reader: gone"));
		assertEquals(1, checkout("gone").getModelElements().size());
		commitElement(project);
	}

	// ---- check

	private static void change(Path file, String from, String to) throws IOException {
		final String text = AbstractAdministrationTest.read(file);
		assertTrue(text, text.contains(from));
		Files.writeString(file, text.replace(from, to));
	}

	/**
	 * The check finds missing, unreadable and changed files, on the server and in a backup, and nothing else.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void theCheckFindsDamage() throws Exception {
		final ESLocalProject project = shareWithVersions(4);
		final ESLocalProject healthy = share("healthy");
		commitElement(healthy);
		final ESLocalProject branch = checkout("trimmed");
		commitElement(branch);
		final ESLocalProject side = server.getRemoteProjects(admin).stream()
			.filter(remote -> "trimmed".equals(remote.getProjectName())).findFirst().get()
			.checkout("side", admin, ESVersionSpec.FACTORY.createPRIMARY(2), new NullProgressMonitor());
		side.commitToBranch(ESVersionSpec.FACTORY.createBRANCH("side"), "a branch", null, new NullProgressMonitor());
		commitElement(side);
		final Map<String, Object> good = object("check");
		assertEquals(good.toString(), Boolean.TRUE, good.get("ok"));
		assertEquals(good.toString(), 0L, good.get("damaged"));
		assertTrue(output, output.contains("\"checked\":8"));

		final Path folder = folder(id(project));
		final Path version = folder.resolve("version-3.upv");
		final String original = Files.readString(version);
		Files.writeString(version, original.replaceAll("projectStateChecksum=\"-?\\d+\"", "projectStateChecksum=\"7\""));
		Map<String, Object> bad = checkFails(id(project));
		assertEquals(Collections.singletonList("version 3: the result of the changes doesn't match the checksum"),
			problems(bad, id(project)));
		Files.writeString(version, original);

		final Path changes = folder.resolve("changepackage-2.ucp");
		Files.move(changes, temp.resolve("changes"));
		bad = checkFails();
		assertTrue(bad.toString(), problems(bad, id(project)).get(0).startsWith("version 2: the changes are missing"));
		assertEquals(Collections.emptyList(), problems(bad, id(healthy)));

		// the same in a backup, which has the same damage
		cli("backup");
		Files.move(temp.resolve("changes"), changes);
		assertEquals(Boolean.TRUE, object("check").get("ok"));
		bad = checkFails("--backup", "latest");
		assertEquals(1L, bad.get("damaged"));
		assertEquals(Collections.emptyList(), problems(bad, id(healthy)));
		refused("damaged in this backup", "project-restore", "latest", id(project));
		assertEquals(Collections.emptyList(), list("trash"));

		final Path state = Files.list(folder(id(healthy))).filter(file -> file.toString().endsWith("-1.ups")).findFirst()
			.get();
		change(state, "</", "<");
		assertEquals(Collections.singletonList("version 1: the stored state can't be read"),
			problems(checkFails(id(healthy)), id(healthy)));
		refused("no project with the id", "check", "../x");
	}

	/**
	 * History that an administrator deleted isn't damage.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void trimmedHistoryIsNotDamage() throws Exception {
		shareWithVersions(5);
		assertEquals(3L, trim("--keep-versions", "2", "--force", "--yes").get("completeFrom"));
		final Map<String, Object> check = object("check");
		assertEquals(check.toString(), Boolean.TRUE, check.get("ok"));
	}

	/**
	 * A server whose folder was moved finds changes that are in files of their own.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void changesInFilesCanBeMoved() throws Exception {
		assumeTrue(ServerConfiguration.useFileBasedChangePackageOnServer());
		final ESLocalProject project = shareWithVersions(3);
		ServerUtil.stopServer();
		final Path changes = folder(id(project)).resolve("changepackage-2.ucp");
		Files.writeString(changes, Files.readString(changes).replaceAll("filePath=\"[^\"]*\"",
			"filePath=\"/moved/changepackage-2.ucp.1\""));
		start();
		assertComplete(1);
		assertComplete(2);
	}

	// ---- a full disk

	/**
	 * A server without space refuses changes before anything breaks, but lets clients read and delete.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aFullDiskRefusesChanges() throws Exception {
		final ESLocalProject project = share("full");
		commitElement(project);
		assertEquals(100L * 1024 * 1024, object("status").get("diskMinFreeBytes"));
		restartWith(ServerConfiguration.DISK_MIN_FREE, "1000000000");
		project.getUsersession().refresh();
		try {
			commitElement(project);
			fail("committed to a full disk");
		} catch (final ESServerMaintenanceException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains("disk space"));
		}
		assertEquals(Boolean.FALSE, object("status").get("acceptsChanges"));
		assertNull(object("status").get("maintenance"));
		assertEquals(AdminCli.FAILED, run("ready", "--home", home().getPath()));
		refused("not enough space", "backup");
		assertEquals(1, checkout("full").getModelElements().size());

		restartWith(ServerConfiguration.DISK_MIN_FREE, "0");
		project.getUsersession().refresh();
		project.commit(new NullProgressMonitor());
		restartWith(ServerConfiguration.DISK_MIN_FREE, "1000000000");
		delete(project, true);
		assertEquals(1, list("trash").size());
	}
}
