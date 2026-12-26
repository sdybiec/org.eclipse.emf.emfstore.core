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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.internal.admin.BackupArchive;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.admin.Secrets;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.EnvironmentSettings;
import org.eclipse.emf.emfstore.internal.server.PropertiesFile;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.admin.BackupSchedule;
import org.junit.Test;

/** Tests settings from the environment, planned and encrypted backups, and the diagnosis. */
public class DailyOperationTest extends AbstractAdministrationTest {

	private static final String SECRET = "correct horse";
	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
	private static final int WAIT = 60000;

	// ---- settings

	private static Properties apply(Properties properties, String... environment) throws IOException {
		final Map<String, String> variables = new HashMap<String, String>();
		for (int i = 0; i < environment.length; i += 2) {
			variables.put(environment[i], environment[i + 1]);
		}
		try {
			EnvironmentSettings.apply(variables, properties);
			return properties;
		} catch (final IOException ex) {
			EnvironmentSettings.apply(Collections.emptyMap(), new Properties());
			throw ex;
		}
	}

	/**
	 * Variables win over the file, whatever the case of the setting's name.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void variablesReplaceSettings() throws Exception {
		final Properties file = new Properties();
		file.setProperty(ServerConfiguration.PORT, "8080");
		file.setProperty(ServerConfiguration.ADMIN_ADDRESS, "::1");
		file.setProperty("emfstore.ourApplication.mode", "a");
		final Path password = Files.writeString(temp.resolve("password"), SECRET + '\n');
		final Path directory = Files.writeString(temp.resolve("directory"), "pw");
		apply(file, "EMFSTORE_CONNECTION_PORT", "9090", "EMFSTORE_TRASH_KEEPDAYS", "7", "EMFSTORE_OURAPPLICATION_MODE",
			"b", "EMFSTORE_ADMIN_BACKUP_PASSWORD_FILE", password.toString(),
			"EMFSTORE_ACCESSCONTROL_AUTHENTICATION_LDAP_1_URL", "ldaps://directory",
			"EMFSTORE_ACCESSCONTROL_AUTHENTICATION_LDAP_1_AUTHPASS_FILE", directory.toString(),
			"EMFSTORE_ADMIN_OPERATORS", "", "EMFSTORE_KEYSTORE_ALIAS", "x", "EMFSTORE_ADMIN_PASSWORD", "x",
			"EMFSTORE_PORT", "tcp://10.0.0.1:8080", "EMFSTORE_SERVICE_HOST", "10.0.0.1", "EMFSTORE_TYPO", "x", "PATH",
			"x");
		final Properties expected = new Properties();
		expected.putAll(Map.of(ServerConfiguration.PORT, "9090", ServerConfiguration.ADMIN_ADDRESS, "::1",
			"emfstore.ourApplication.mode", "b", ServerConfiguration.TRASH_KEEP_DAYS, "7",
			ServerConfiguration.ADMIN_BACKUP_PASSWORD, SECRET, "emfstore.accesscontrol.authentication.ldap.1.url",
			"ldaps://directory", "emfstore.accesscontrol.authentication.ldap.1.authpass", "pw"));
		assertEquals(expected, file);
		assertEquals("EMFSTORE_ADMIN_BACKUP_PASSWORD_FILE",
			EnvironmentSettings.getVariable(ServerConfiguration.ADMIN_BACKUP_PASSWORD));
		assertNull(EnvironmentSettings.getVariable(ServerConfiguration.ADMIN_ADDRESS));
	}

	/**
	 * A secret that can't be read stops the server, instead of leaving it without one.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aMissingSecretIsAnError() throws Exception {
		try {
			apply(new Properties(), "EMFSTORE_ADMIN_BACKUP_PASSWORD_FILE", temp.resolve("missing").toString());
			fail("accepted");
		} catch (final IOException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains("EMFSTORE_ADMIN_BACKUP_PASSWORD_FILE"));
		}
		final Path password = Files.writeString(temp.resolve("password"), "a");
		try {
			apply(new Properties(), "EMFSTORE_ADMIN_BACKUP_PASSWORD_FILE", password.toString(),
				"EMFSTORE_ADMIN_BACKUP_PASSWORD", "b");
			fail("accepted");
		} catch (final IOException ex) {
			assertTrue(ex.getMessage(), ex.getMessage().contains("only one"));
		}
	}

	// ---- planned backups

	private static boolean isDue(String now, String latest, String lastAttempt) throws IOException {
		return BackupSchedule.isDue(BackupSchedule.parse("02:15, 14:15"), Instant.parse(now), BERLIN,
			latest == null ? null : Instant.parse(latest), lastAttempt == null ? null : Instant.parse(lastAttempt));
	}

	/**
	 * A backup is due once after each planned time, and again an hour after a failure.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void backupsAreDueAtTheirTimes() throws Exception {
		assertEquals(List.of(LocalTime.of(2, 15), LocalTime.of(14, 15)), BackupSchedule.parse("02:15, 14:15"));
		// 02:15 in Berlin is 01:15 UTC in winter and 00:15 in summer
		assertFalse(isDue("2026-01-10T01:14:59Z", "2026-01-09T13:15:10Z", null));
		assertTrue(isDue("2026-01-10T01:15:00Z", "2026-01-09T13:15:10Z", null));
		assertTrue(isDue("2026-07-10T00:15:00Z", "2026-07-09T12:15:10Z", null));
		assertFalse(isDue("2026-01-10T01:16:00Z", "2026-01-10T01:15:10Z", "2026-01-10T01:15:10Z"));
		// the server didn't run at the time
		assertTrue(isDue("2026-01-10T11:00:00Z", "2026-01-09T13:15:10Z", null));
		assertTrue(isDue("2026-01-10T00:30:00Z", null, null));
		// it failed
		assertFalse(isDue("2026-01-10T01:50:00Z", "2026-01-09T13:15:10Z", "2026-01-10T01:15:10Z"));
		assertTrue(isDue("2026-01-10T02:15:10Z", "2026-01-09T13:15:10Z", "2026-01-10T01:15:10Z"));
		for (final String wrong : new String[] { "2:15", "25:00", "02:15,", "daily" }) {
			try {
				BackupSchedule.parse(wrong);
				fail(wrong);
			} catch (final IOException ex) {
				assertTrue(ex.getMessage(), ex.getMessage().contains(wrong));
			}
		}
	}

	private void restartWith(Map<String, String> settings) throws Exception {
		ServerUtil.stopServer();
		PropertiesFile.update(new File(ServerConfiguration.getConfFile()), settings);
		start();
	}

	private List<Map<String, Object>> awaitAudit(String user) throws InterruptedException {
		final long end = System.currentTimeMillis() + WAIT;
		while (System.currentTimeMillis() < end) {
			final List<Map<String, Object>> entries = list("audit");
			entries.removeIf(entry -> !user.equals(entry.get("user")));
			if (!entries.isEmpty()) {
				return entries;
			}
			Thread.sleep(200);
		}
		throw new AssertionError("nothing happened");
	}

	/**
	 * The server backs itself up and keeps as many backups as told.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void theServerBacksItselfUp() throws Exception {
		share("planned");
		final Path backups = Files.createDirectory(home().toPath().resolve("backups"));
		final Path old = Files.createFile(backups.resolve("emfstore-20200101-000000-000.zip"));
		restartWith(Map.of(ServerConfiguration.ADMIN_BACKUP_TIME, "00:00", ServerConfiguration.ADMIN_BACKUP_KEEP, "1"));
		assertEquals("ok", awaitAudit("schedule").get(0).get("result"));
		assertFalse(Files.exists(old));
		assertEquals(1, list("backups").size());
		assertEquals(Boolean.FALSE, list("backups").get(0).get("encrypted"));
		final Map<String, Object> status = object("status");
		assertTrue(Instant.parse((String) status.get("nextBackup")).isAfter(Instant.now()));
		assertNull(status.get("backupProblem"));
	}

	/**
	 * Administrators learn that a planned backup failed, until one succeeds.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aFailedBackupIsReported() throws Exception {
		final Path blocked = Files.createFile(temp.resolve("file"));
		restartWith(Map.of(ServerConfiguration.ADMIN_BACKUP_TIME, "00:00", ServerConfiguration.ADMIN_BACKUP_FOLDER,
			blocked.toString()));
		assertFalse("ok".equals(awaitAudit("schedule").get(0).get("result")));
		assertNotNull(object("status").get("backupProblem"));
		Files.delete(blocked);
		cli("backup");
		assertNull(object("status").get("backupProblem"));
	}

	// ---- encrypted backups

	private Path createArchive(char[] password, byte[] large) throws IOException {
		final Path source = Files.createDirectories(temp.resolve("source"));
		Files.write(source.resolve("large"), large);
		Files.write(source.resolve("empty"), new byte[0]);
		Files.writeString(source.resolve("secret name"), "secret content");
		final Path archive = temp.resolve("archive.zip");
		BackupArchive.write(source, archive, Json.object("created", "today"), password);
		return archive;
	}

	private static byte[] random(int size) {
		final byte[] result = new byte[size];
		new Random(size).nextBytes(result);
		return result;
	}

	/**
	 * What was encrypted can be restored, whatever its size.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void encryptedBackupsCanBeRestored() throws Exception {
		// random data makes the compressed size about the same, around the borders of a chunk
		for (final int size : new int[] { 1, 65500, 65510, 65515, 65520, 65525, 65536, 200000 }) {
			final byte[] large = random(size);
			final Path archive = createArchive(SECRET.toCharArray(), large);
			assertTrue(BackupArchive.isEncrypted(archive));
			final String bytes = new String(Files.readAllBytes(archive), StandardCharsets.ISO_8859_1);
			assertFalse(bytes.contains("secret") || bytes.contains("today"));
			final Path restored = temp.resolve("restored" + size);
			assertEquals("today", BackupArchive.restore(archive, restored, SECRET.toCharArray()).get("created"));
			assertTrue(Arrays.equals(large, Files.readAllBytes(restored.resolve("large"))));
			assertEquals("secret content", Files.readString(restored.resolve("secret name")));
			assertEquals(0, Files.size(restored.resolve("empty")));
		}
	}

	private static void assertDamaged(Path archive, String password, String expected) {
		try {
			BackupArchive.verify(archive, password == null ? null : password.toCharArray());
			fail("accepted");
		} catch (final IOException ex) {
			assertTrue(ex.toString(), ex.getMessage().contains(expected));
		}
	}

	private interface Change {
		byte[] change(String name, byte[] content, Map<String, byte[]> all);
	}

	private Path change(Path archive, Change change) throws IOException {
		final Map<String, byte[]> all = new java.util.LinkedHashMap<String, byte[]>();
		try (ZipFile zip = new ZipFile(archive.toFile())) {
			for (final ZipEntry entry : Collections.list(zip.entries())) {
				all.put(entry.getName(), zip.getInputStream(entry).readAllBytes());
			}
		}
		final Path result = temp.resolve("changed.zip");
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(result))) {
			for (final Map.Entry<String, byte[]> entry : all.entrySet()) {
				zip.putNextEntry(new ZipEntry(entry.getKey()));
				zip.write(change.change(entry.getKey(), entry.getValue().clone(), all));
				zip.closeEntry();
			}
		}
		return result;
	}

	/**
	 * Nobody without the password can read or change a backup unnoticed.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void encryptedBackupsAreProtected() throws Exception {
		final Path archive = createArchive(SECRET.toCharArray(), random(200000));
		BackupArchive.verify(archive, SECRET.toCharArray());
		assertDamaged(archive, null, "needs the password");
		assertDamaged(archive, "wrong", "password is wrong");
		// files sorted by name: 1 is empty, 2 is large, 3 is the secret
		final String damaged = "or the backup is damaged";
		assertDamaged(change(archive, (name, content, all) -> {
			if ("data/3".equals(name)) {
				content[5] ^= 1;
			}
			return content;
		}), SECRET, damaged);
		assertDamaged(change(archive, (name, content, all) -> "data/1".equals(name) ? all.get("data/3") : content), SECRET,
			damaged);
		// cut off after the first complete chunk
		assertDamaged(change(archive,
			(name, content, all) -> "data/2".equals(name) ? Arrays.copyOf(content, 65536 + 16) : content), SECRET, damaged);
	}

	/**
	 * A server with a password encrypts its backups, and still reads the older ones.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void theServerUsesEncryptedBackups() throws Exception {
		final String project = projectId(shareWithVersions(2)).getId();
		final String plain = (String) object("backup").get("backup");
		restartWith(ServerConfiguration.ADMIN_BACKUP_PASSWORD, SECRET);
		final String encrypted = (String) object("backup").get("backup");
		assertEquals(Boolean.TRUE, list("backups").get(0).get("encrypted"));
		assertEquals(Boolean.FALSE, list("backups").get(1).get("encrypted"));
		for (final String backup : new String[] { plain, encrypted }) {
			assertEquals(Boolean.TRUE, object("check", "--backup", backup).get("ok"));
			cli("project-restore", backup, project, "--copy", "--name", "copy");
		}
		assertEquals(3, list("projects").size());

		environment.put("EMFSTORE_ADMIN_BACKUP_PASSWORD", "wrong");
		refused("password is wrong", "verify", encrypted);
		environment.put("EMFSTORE_ADMIN_BACKUP_PASSWORD", SECRET);
		assertEquals(0, run("verify", encrypted));
		assertEquals(0, run("verify", plain));
		final Path restored = temp.resolve("restored");
		assertEquals(errors, 0, run("restore", encrypted, "--home", restored.toString()));
		assertTrue(Files.exists(restored.resolve("conf").resolve("es.properties")));
		restartWith(ServerConfiguration.ADMIN_BACKUP_PASSWORD, "another");
		refused("password is wrong", "check", "--backup", encrypted);
	}

	// ---- the diagnosis

	private static Map<String, String> unzip(byte[] file) throws IOException {
		final Map<String, String> result = new HashMap<String, String>();
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(file))) {
			ZipEntry entry = zip.getNextEntry();
			while (entry != null) {
				result.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
				entry = zip.getNextEntry();
			}
		}
		return result;
	}

	/**
	 * A diagnosis has what helps, and no secrets.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aDiagnosisHasNoSecrets() throws Exception {
		restartWith(Map.of(ServerConfiguration.ADMIN_BACKUP_PASSWORD, SECRET, "our.application.key", "k3y",
			"emfstore.accesscontrol.authentication.ldap.1.url", "ldap://me:pw@directory"));
		share("diagnosed");
		ModelUtil.logWarning("a problem worth finding");
		final Path file = temp.resolve("diagnosis.zip");
		cli("diagnose", file.toString());
		final Map<String, String> content = unzip(Files.readAllBytes(file));
		for (final Map.Entry<String, String> entry : content.entrySet()) {
			assertFalse(entry.getKey() + ": " + entry.getValue(), entry.getValue().startsWith("Could not be read"));
		}
		assertTrue(content.get("log/1.log").contains("a problem worth finding"));
		assertTrue(content.get("projects.json").contains("diagnosed"));
		assertTrue(content.get("threads.txt").contains("emfstore-admin"));
		assertTrue(content.get("bundles.txt").contains("org.eclipse.emf.emfstore.server "));
		final String settings = content.get("settings.txt");
		assertTrue(settings, settings.contains(ServerConfiguration.ADMIN_BACKUP_PASSWORD + " = (not shown)"));
		assertTrue(settings, settings.contains("our.application.key = (not shown)"));
		assertTrue(settings, settings.contains("url = ldap://(not shown)@directory"));
		final String all = content.toString();
		for (final String secret : new String[] { SECRET, "k3y", "me:pw", (String) access().get("token"),
			ServerConfiguration.getProperties().getProperty(ServerConfiguration.KEYSTORE_PASSWORD), id(admin).getId(),
			Files.readString(passwordFile().toPath()).trim() }) {
			assertFalse(secret, all.contains(secret));
		}
		// it doesn't replace another file
		assertEquals(1, run("diagnose", file.toString(), "--home", home().getPath()));
	}

	/**
	 * If the server doesn't run, its folder still tells something.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void aStoppedServerCanBeDiagnosed() throws Exception {
		ServerUtil.stopServer();
		Files.writeString(new File(ServerConfiguration.getConfFile()).toPath(), "\nemfstore.admin.backup.password=" + SECRET,
			StandardOpenOption.APPEND);
		final Path file = temp.resolve("diagnosis.zip");
		assertTrue(((String) object("diagnose", file.toString()).get("warning")).contains("No running server"));
		final Map<String, String> content = unzip(Files.readAllBytes(file));
		assertTrue(content.get("files.txt").contains("es.properties"));
		assertTrue(content.get("settings.txt").contains(ServerConfiguration.AUTHENTICATION_POLICY + " = model"));
		assertFalse(content.toString().contains(SECRET));
		assertEquals("", Secrets.describe(new Properties()));
	}
}
