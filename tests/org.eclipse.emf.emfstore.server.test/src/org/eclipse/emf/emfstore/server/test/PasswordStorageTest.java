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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.eclipse.emf.emfstore.internal.server.PropertiesFile;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.DefaultESPasswordHashGenerator;
import org.eclipse.emf.emfstore.internal.server.accesscontrol.authentication.verifiers.SimplePropertyFileUserVerifier;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.server.auth.ESPasswordHashGenerator.ESHashAndSalt;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Tests how the server stores passwords.
 */
@SuppressWarnings("nls")
public class PasswordStorageTest {

	/** Holds the password file. */
	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	private File file;

	private static final class Verifier extends SimplePropertyFileUserVerifier {
		Verifier(File file) {
			super(null, file.getPath());
		}

		boolean accepts(String name, String password) throws AccessControlException {
			return verifyPassword(name, password);
		}
	}

	/** Creates the file name. */
	@Before
	public void before() {
		file = new File(folder.getRoot(), "user.properties");
	}

	private void write(String... lines) throws Exception {
		Files.write(file.toPath(), List.of(lines), StandardCharsets.ISO_8859_1);
	}

	private String read() throws Exception {
		return new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
	}

	private Properties load() throws Exception {
		final Properties properties = new Properties();
		try (java.io.InputStream in = Files.newInputStream(file.toPath())) {
			properties.load(in);
		}
		return properties;
	}

	/**
	 * Plain text becomes a hash, and everything else in the file stays.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void plainTextPasswordsAreReplaced() throws Exception {
		write("# our team", "alice = s3cret", "", "bob:s3cret", "! end");
		final Verifier verifier = new Verifier(file);
		final String text = read();
		assertFalse(text, text.contains("s3cret"));
		assertTrue(text, text.startsWith("# our team"));
		assertTrue(text, text.contains("! end"));
		final Properties stored = load();
		assertEquals(2, stored.size());
		assertFalse("same salt", stored.getProperty("alice").equals(stored.getProperty("bob")));
		assertTrue(verifier.accepts("alice", "s3cret"));
		assertTrue(verifier.accepts("bob", "s3cret"));
		assertFalse(verifier.accepts("alice", "S3cret"));
		assertFalse(verifier.accepts("alice", stored.getProperty("alice")));
		assertFalse(verifier.accepts("carol", "s3cret"));
		assertEquals("nothing left to replace", text, read());
	}

	/**
	 * A new password in place of the hash counts at the next login, and a removed user can't log in any more.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void editsCountAtOnce() throws Exception {
		write("alice = first", "bob = first");
		final Verifier verifier = new Verifier(file);
		assertTrue(verifier.accepts("bob", "first"));
		write("alice = second");
		assertFalse(verifier.accepts("alice", "first"));
		assertTrue(verifier.accepts("alice", "second"));
		assertFalse("removed from the file", verifier.accepts("bob", "first"));
		assertFalse(read().contains("second"));
	}

	/**
	 * Hashes of EMFStore 1.x still work and are replaced by a stronger one at the first login.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void oldHashesAreReplacedAtLogin() throws Exception {
		final String hash = "eaf6acf17676f0b6bd554af88350c905fd0a444ec962f1840e7fabf182c79e881c3589ff66667b1f56e73a84b6585b57ef3d82e914b3584be18d3ad6e9641a9f";
		final String salt = "nPkctDB1Q45EOv6lyn5DiG14vEzAUeYhNbtKOWutolQayr2idOctVc2xpo6q4p6oUmYU1cG1q2DzQgJ0zHKctIP1SrKzEJzdAqYesRhoXLTLvGbuElGNaYBbd3eb8cRZ";
		write("alice = hashed:" + hash + " " + salt);
		final Verifier verifier = new Verifier(file);
		assertFalse(verifier.accepts("alice", "wrong"));
		assertTrue(read().contains(hash));
		assertTrue(verifier.accepts("alice", "IAmPassword"));
		assertFalse(read().contains(hash));
		assertTrue(verifier.accepts("alice", "IAmPassword"));
	}

	/** The generator tells hashes from passwords and old hashes from new ones. */
	@Test
	public void generatorKnowsItsHashes() {
		final DefaultESPasswordHashGenerator generator = new DefaultESPasswordHashGenerator();
		final ESHashAndSalt hashAndSalt = generator.hashPassword("secret");
		assertTrue(generator.isHash(hashAndSalt.getHash()));
		assertFalse(generator.needsRehash(hashAndSalt.getHash()));
		assertTrue(generator.verifyPassword("secret", hashAndSalt.getHash(), hashAndSalt.getSalt()));
		assertFalse(generator.verifyPassword("Secret", hashAndSalt.getHash(), hashAndSalt.getSalt()));
		assertFalse(hashAndSalt.getSalt().contains(ESHashAndSalt.SEPARATOR));
		assertFalse(generator.isHash("secret"));
		assertFalse("malformed", generator.verifyPassword("secret", "pbkdf2-sha512$x$y", "z"));
	}

	/**
	 * Entries can continue on the next line, repeat, and contain characters that need an escape.
	 *
	 * @throws Exception if the test fails
	 */
	@Test
	public void propertiesFileKeepsOtherEntries() throws Exception {
		write("# c \\", "long = one \\", "  two", "a\\ b = 1", "gone = x", "twice = 1", "keep=v", "twice = 2");
		final Map<String, String> changes = new HashMap<String, String>();
		changes.put("long", "short");
		changes.put("a b", "x = # y ");
		changes.put("gone", null);
		changes.put("twice", "3");
		changes.put("n\u00e4w", "\u20ac \u00fc \\");
		PropertiesFile.update(file, changes);
		final Properties stored = load();
		assertEquals("short", stored.getProperty("long"));
		assertEquals("x = # y ", stored.getProperty("a b"));
		assertEquals("3", stored.getProperty("twice"));
		assertEquals("v", stored.getProperty("keep"));
		assertEquals("\u20ac \u00fc \\", stored.getProperty("n\u00e4w"));
		assertEquals(5, stored.size());
		assertTrue(read().startsWith("# c \\"));
		assertEquals("no temporary files", 1, folder.getRoot().list().length);
	}
}
