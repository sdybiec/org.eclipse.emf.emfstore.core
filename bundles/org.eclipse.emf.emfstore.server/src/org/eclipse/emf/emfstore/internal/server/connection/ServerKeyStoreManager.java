/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * wesendon
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server.connection;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.crypto.Cipher;
import javax.net.ssl.KeyManagerFactory;

import org.apache.commons.codec.binary.Base64;
import org.eclipse.emf.emfstore.internal.common.model.util.FileUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.exceptions.ServerKeyStoreException;

/**
 * The ServerKeyStoreManager loads the keystore, which is needed for decryption of user passwords and for RMI
 * encryption.
 *
 * @author wesendon
 */
public final class ServerKeyStoreManager {

	private static final String CREATED_ALIAS = "emfstoreServer"; //$NON-NLS-1$
	private static final String PASSWORD_VARIABLE = "EMFSTORE_KEYSTORE_PASSWORD"; //$NON-NLS-1$
	private static final Pattern HOST_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9-]*(\\.[A-Za-z0-9-]+)*"); //$NON-NLS-1$
	/* the certificate in the key store that the server bundle of EMFStore 1.x contained */
	private static final String SHIPPED_FINGERPRINT = "53:82:C4:13:75:FC:A6:0B:D2:51:7C:AE:F5:7C:56:63:65:9A:D5:24:A2:C8:48:88:A8:B6:D8:37:67:D2:09:BD"; //$NON-NLS-1$

	private static final String LOCALHOST = "localhost"; //$NON-NLS-1$
	private static final Pattern ADDRESS = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}|[0-9a-fA-F:]*:[0-9a-fA-F:]+"); //$NON-NLS-1$

	/** Creates the key store of a new server. */
	@FunctionalInterface
	public interface KeyCreator {

		/**
		 * Creates a key store with a key and its certificate.
		 *
		 * @param keyStore the file, which doesn't exist yet
		 * @param password the password of the key store and the key
		 * @param alias the name of the key
		 * @throws IOException if that fails
		 */
		void create(File keyStore, String password, String alias) throws IOException;
	}

	private static ServerKeyStoreManager instance;
	private volatile KeyStore keyStore;
	private KeyCreator keyCreator = (file, password, alias) -> runKeyTool(file, password, alias,
		Collections.emptyList(), true);

	private ServerKeyStoreManager() {
	}

	/**
	 * Returns the instance of the ServerKeyStoreManager.
	 *
	 * @return an instance
	 */
	public static synchronized ServerKeyStoreManager getInstance() {
		if (instance == null) {
			instance = new ServerKeyStoreManager();
		}
		return instance;
	}

	/**
	 * Decrypts a password with the server's password.
	 *
	 * @param password encrypted password
	 * @return decrypted password
	 * @throws ServerKeyStoreException in case of failure
	 */
	public String decrypt(String password) throws ServerKeyStoreException {
		if (password == null) {
			throw new ServerKeyStoreException("Password is null."); //$NON-NLS-1$
		}
		final byte[] passwordBytes = Base64.decodeBase64(password.getBytes());
		GeneralSecurityException failure = null;
		for (final PrivateKey key : getDecryptionKeys()) {
			try {
				final Cipher cipher = Cipher.getInstance(ServerConfiguration.getProperties().getProperty(
					ServerConfiguration.KEYSTORE_CIPHER_ALGORITHM,
					ServerConfiguration.KEYSTORE_CIPHER_ALGORITHM_DEFAULT));
				cipher.init(Cipher.DECRYPT_MODE, key);
				return new String(cipher.doFinal(passwordBytes));
			} catch (final GeneralSecurityException e) {
				if (failure == null) {
					failure = e;
				}
			}
		}
		throw new ServerKeyStoreException(failure);
	}

	/**
	 * Encrypts a password as clients do, for a login that reached the server in another way.
	 *
	 * @param password the password
	 * @return the encrypted password
	 * @throws ServerKeyStoreException if that fails, for example because the password is too long
	 */
	public String encryptForLogin(String password) throws ServerKeyStoreException {
		try {
			final Cipher cipher = Cipher.getInstance(ServerConfiguration.getProperties().getProperty(
				ServerConfiguration.KEYSTORE_CIPHER_ALGORITHM,
				ServerConfiguration.KEYSTORE_CIPHER_ALGORITHM_DEFAULT));
			cipher.init(Cipher.ENCRYPT_MODE, getServerCertificate().getPublicKey());
			return Base64.encodeBase64String(cipher.doFinal(password.getBytes()));
		} catch (final GeneralSecurityException ex) {
			throw new ServerKeyStoreException(ex);
		}
	}

	/*
	 * Clients keep passwords encrypted, so after the key was replaced they send one for an older key, and one that knows
	 * the next key already uses that.
	 */
	private List<PrivateKey> getDecryptionKeys() throws ServerKeyStoreException {
		final List<PrivateKey> keys = new ArrayList<PrivateKey>();
		try {
			final KeyStore store = getKeyStore();
			keys.add((PrivateKey) store.getKey(getKeyStoreAlias(), getKeyStorePassword()));
			for (final String alias : getOtherKeys()) {
				try {
					if (store.getKey(alias, getKeyStorePassword()) instanceof PrivateKey) {
						keys.add((PrivateKey) store.getKey(alias, getKeyStorePassword()));
					}
				} catch (final UnrecoverableKeyException ex) {
					// somebody added a key with a password of its own; EMFStore never used it
					continue;
				}
			}
			return keys;
		} catch (final GeneralSecurityException e) {
			throw new ServerKeyStoreException(e);
		}
	}


	/**
	 * Returns the keystore of the server.
	 *
	 * @return the server key store
	 * @throws ServerKeyStoreException
	 *             in case key store initialization fails
	 */
	public KeyStore getKeyStore() throws ServerKeyStoreException {
		// another thread may be replacing the key
		KeyStore result = keyStore;
		if (result == null) {
			FileInputStream fileInputStream = null;
			try {
				final KeyStore newKeyStore = KeyStore.getInstance("JKS"); //$NON-NLS-1$
				fileInputStream = new FileInputStream(ServerConfiguration.getServerKeyStorePath());
				newKeyStore.load(fileInputStream, getKeyStorePassword());
				keyStore = newKeyStore;
				result = newKeyStore;
			} catch (final NoSuchAlgorithmException e) {
				throw new ServerKeyStoreException(e);
			} catch (final CertificateException e) {
				throw new ServerKeyStoreException(e);
			} catch (final FileNotFoundException e) {
				throw new ServerKeyStoreException(e);
			} catch (final IOException e) {
				throw new ServerKeyStoreException(e);
			} catch (final KeyStoreException e) {
				throw new ServerKeyStoreException(e);
			} finally {
				try {
					if (fileInputStream != null) {
						fileInputStream.close();
					}
				} catch (final IOException e) {
					throw new ServerKeyStoreException(e);
				}
			}
		}
		return result;
	}

	/**
	 * Unloads the keystore by setting it to null.
	 */
	public void unloadKeyStore() {
		keyStore = null;
	}

	/* With several keys in the store, Java would choose one of them. */
	private KeyStore getCurrentKey() throws ServerKeyStoreException {
		final KeyStore store = getKeyStore();
		final String alias = getKeyStoreAlias();
		try {
			final Key key = store.getKey(alias, getKeyStorePassword());
			if (key == null) {
				return store;
			}
			final KeyStore result = KeyStore.getInstance("PKCS12"); //$NON-NLS-1$
			result.load(null, null);
			result.setKeyEntry(alias, key, getKeyStorePassword(), store.getCertificateChain(alias));
			return result;
		} catch (final GeneralSecurityException | IOException e) {
			throw new ServerKeyStoreException(e);
		}
	}

	/**
	 * Creates a {@link KeyManagerFactory} for the RMI encryption.
	 *
	 * @return KeyManagerFactory
	 * @throws ServerKeyStoreException in case of failure
	 */
	public KeyManagerFactory getKeyManagerFactory() throws ServerKeyStoreException {
		try {
			final KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(
				ServerConfiguration.getProperties()
					.getProperty(
						ServerConfiguration.KEYSTORE_CERTIFICATE_TYPE,
						ServerConfiguration.KEYSTORE_CERTIFICATE_TYPE_DEFAULT));
			keyManagerFactory.init(getCurrentKey(), getKeyStorePassword());
			return keyManagerFactory;
		} catch (final NoSuchAlgorithmException e) {
			throw new ServerKeyStoreException(e);
		} catch (final KeyStoreException e) {
			throw new ServerKeyStoreException(e);
		} catch (final UnrecoverableKeyException e) {
			throw new ServerKeyStoreException(e);
		}
	}

	/**
	 * Sets java runtime properties for SSL.
	 */
	public void setJavaSSLProperties() {
		System.setProperty("javax.net.ssl.keyStore", ServerConfiguration.getServerKeyStorePath()); //$NON-NLS-1$
		System.setProperty("javax.net.ssl.trustStore", ServerConfiguration.getServerKeyStorePath()); //$NON-NLS-1$
		System.setProperty("javax.net.ssl.keyStorePassword", new String(getKeyStorePassword())); //$NON-NLS-1$
		System.setProperty("javax.net.ssl.trustStorePassword", new String(getKeyStorePassword())); //$NON-NLS-1$
	}

	/**
	 * Returns the keystore password as a char array.
	 *
	 * @return the password
	 */
	public char[] getKeyStorePassword() {
		return ServerConfiguration.getProperties()
			.getProperty(
				ServerConfiguration.KEYSTORE_PASSWORD,
				ServerConfiguration.KEYSTORE_PASSWORD_DEFAULT)
			.toCharArray();
	}

	private String getKeyStoreAlias() {
		return ServerConfiguration.getProperties().getProperty(
			ServerConfiguration.KEYSTORE_ALIAS,
			ServerConfiguration.KEYSTORE_ALIAS_DEFAULT);
	}

	/**
	 * Creates the server's key and a self-signed certificate if the server has no key store yet. EMFStore 1.x shipped
	 * one key for all servers, so anybody with a copy of EMFStore could read and answer for a server that used it.
	 * <p>
	 * The certificate is written to {@link #getCertificateFile()} as well. Clients import that file.
	 *
	 * @throws ServerKeyStoreException if the key could not be created
	 */
	public void createKeyStoreIfMissing() throws ServerKeyStoreException {
		final File file = new File(ServerConfiguration.getServerKeyStorePath());
		if (file.exists()) {
			warnAboutShippedKey();
			return;
		}
		final byte[] random = new byte[24];
		new SecureRandom().nextBytes(random);
		final String password = Base64.encodeBase64URLSafeString(random);
		final Map<String, String> configuration = new LinkedHashMap<String, String>();
		configuration.put(ServerConfiguration.KEYSTORE_ALIAS, CREATED_ALIAS);
		configuration.put(ServerConfiguration.KEYSTORE_PASSWORD, password);
		configuration.put(ServerConfiguration.KEYSTORE_NEXT_ALIAS, null);
		try {
			Files.createDirectories(file.toPath().toAbsolutePath().getParent());
			// first the password, so that a failure in between cannot leave a key nobody can open
			ServerConfiguration.store(configuration);
			keyCreator.create(file, password, CREATED_ALIAS);
			FileUtil.restrictToOwner(file);
			unloadKeyStore();
			final Certificate certificate = getKeyStore().getCertificate(CREATED_ALIAS);
			writeCertificate(certificate, getCertificateFile());
			ModelUtil.logInfo("Created a key for this server. Clients have to import its certificate, " //$NON-NLS-1$
				+ getCertificateFile() + ", SHA-256 fingerprint " + getFingerprint(certificate)); //$NON-NLS-1$
		} catch (final IOException ex) {
			throw new ServerKeyStoreException(ex);
		} catch (final GeneralSecurityException ex) {
			throw new ServerKeyStoreException(ex);
		}
	}

	/**
	 * Replaces how the key of a new server is created. For tests, which start many new servers: creating a key takes
	 * most of the time of such a start.
	 *
	 * @param newCreator the new way
	 * @return the previous way
	 */
	public KeyCreator setKeyCreator(KeyCreator newCreator) {
		final KeyCreator previous = keyCreator;
		keyCreator = newCreator;
		return previous;
	}

	/* The JDK has no public API to make a certificate, but every Java runtime has the keytool. */
	private static void runKeyTool(File keyStore, String password, String alias, List<String> hosts, boolean create)
		throws IOException {
		final Set<String> names = new LinkedHashSet<String>(hosts.isEmpty() ? List.of(getHostName()) : hosts);
		final String host = names.iterator().next();
		names.add(LOCALHOST);
		names.add("127.0.0.1"); //$NON-NLS-1$
		final String subjects = names.stream()
			.map(name -> (HOST_NAME.matcher(name).matches() ? "dns:" : "ip:") + name) //$NON-NLS-1$ //$NON-NLS-2$
			.collect(Collectors.joining(",")); //$NON-NLS-1$
		final boolean windows = System.getProperty("os.name", "").startsWith("Windows"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		final File keyTool = new File(System.getProperty("java.home"), "bin/keytool" + (windows ? ".exe" : "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		final List<String> command = new ArrayList<String>(List.of(keyTool.getPath(), "-genkeypair", //$NON-NLS-1$
			"-alias", alias, "-keyalg", "RSA", "-keysize", "3072", "-sigalg", "SHA256withRSA", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
			"-validity", "3650", "-dname", "CN=" + host, "-ext", "SAN=" + subjects, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
			"-keystore", keyStore.getPath(), //$NON-NLS-1$
			// other users of the machine can read a program's arguments
			"-storepass:env", PASSWORD_VARIABLE, "-keypass:env", PASSWORD_VARIABLE)); //$NON-NLS-1$ //$NON-NLS-2$
		if (create) {
			// an existing store keeps its type
			command.addAll(List.of("-storetype", "PKCS12")); //$NON-NLS-1$ //$NON-NLS-2$
		}
		final ProcessBuilder builder = new ProcessBuilder(command);
		builder.environment().put(PASSWORD_VARIABLE, password);
		builder.redirectErrorStream(true);
		final Process process = builder.start();
		process.getOutputStream().close();
		final String output;
		try (InputStream in = process.getInputStream()) {
			output = new String(in.readAllBytes(), Charset.defaultCharset());
		}
		try {
			if (process.waitFor() != 0) {
				throw new IOException("keytool could not create a key: " + output); //$NON-NLS-1$
			}
		} catch (final InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new InterruptedIOException();
		}
	}

	private static String getHostName() {
		try {
			final String name = InetAddress.getLocalHost().getCanonicalHostName();
			// an address, or a name that needs quoting in a certificate, is no use as a DNS name
			if (HOST_NAME.matcher(name).matches()) {
				return name;
			}
		} catch (final UnknownHostException ex) {
			// use the fallback
		}
		return LOCALHOST;
	}

	/**
	 * The file next to the key store that holds the certificate of a key the server created itself.
	 *
	 * @return the file, which need not exist
	 */
	public static File getCertificateFile() {
		return new File(new File(ServerConfiguration.getServerKeyStorePath()).getAbsoluteFile().getParentFile(),
			"emfstoreServer.crt"); //$NON-NLS-1$
	}

	private static void writeCertificate(Certificate certificate, File file) throws IOException, GeneralSecurityException {
		final String pem = "-----BEGIN CERTIFICATE-----\n" //$NON-NLS-1$
			+ java.util.Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(certificate.getEncoded())
			+ "\n-----END CERTIFICATE-----\n"; //$NON-NLS-1$
		Files.write(file.toPath(), pem.getBytes(StandardCharsets.US_ASCII));
	}

	/**
	 * The certificate clients have to trust.
	 *
	 * @return the certificate of the configured alias, or <code>null</code> if the key store has none
	 * @throws ServerKeyStoreException if the key store could not be read
	 */
	public Certificate getServerCertificate() throws ServerKeyStoreException {
		try {
			return getKeyStore().getCertificate(getKeyStoreAlias());
		} catch (final KeyStoreException ex) {
			throw new ServerKeyStoreException(ex);
		}
	}

	private void warnAboutShippedKey() {
		try {
			final Certificate certificate = getServerCertificate();
			if (certificate != null && SHIPPED_FINGERPRINT.equals(getFingerprint(certificate))) {
				ModelUtil.logWarning("This server uses the key that EMFStore 1.x shipped to everybody, so its" //$NON-NLS-1$
					+ " connections are not protected. Stop the server, move " //$NON-NLS-1$
					+ ServerConfiguration.getServerKeyStorePath()
					+ " away and start it again; it then creates its own key."); //$NON-NLS-1$
			}
		} catch (final ServerKeyStoreException ex) {
			// a wrong password or alias; starting the connection reports it
			return;
		} catch (final GeneralSecurityException ex) {
			ModelUtil.logWarning("Could not check the server's certificate", ex); //$NON-NLS-1$
		}
	}

	// ---- replacing the key

	/**
	 * Returns the certificate that the server uses next.
	 *
	 * @return the certificate, or <code>null</code> if none is prepared
	 * @throws ServerKeyStoreException if the key store can't be read
	 */
	public Certificate getNextCertificate() throws ServerKeyStoreException {
		final String alias = getNextAlias();
		try {
			return alias == null ? null : getKeyStore().getCertificate(alias);
		} catch (final KeyStoreException ex) {
			throw new ServerKeyStoreException(ex);
		}
	}

	private static String getNextAlias() {
		final String alias = ServerConfiguration.getProperties().getProperty(ServerConfiguration.KEYSTORE_NEXT_ALIAS);
		return alias == null || alias.isBlank() ? null : alias.trim();
	}

	/**
	 * Returns the file with the certificate that the server uses next.
	 *
	 * @return the file, which exists only while a certificate is prepared
	 */
	public static File getNextCertificateFile() {
		return new File(getCertificateFile().getParentFile(), "emfstoreServer-next.crt"); //$NON-NLS-1$
	}

	/**
	 * Creates the key and certificate that the server uses next. The server goes on with its current ones. One that was
	 * prepared before is replaced, but its key is kept, because clients may have encrypted passwords with it.
	 *
	 * @param hosts the names and addresses of the server, or an empty list for the name of the machine
	 * @throws ServerKeyStoreException if the certificate can't be created
	 */
	public synchronized void prepareNextCertificate(List<String> hosts) throws ServerKeyStoreException {
		for (final String host : hosts) {
			if (!HOST_NAME.matcher(host).matches() && !ADDRESS.matcher(host).matches()) {
				throw new ServerKeyStoreException("This is no host name or address: " + host); //$NON-NLS-1$
			}
		}
		final String alias = CREATED_ALIAS + '-'
			+ DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS").withZone(ZoneOffset.UTC).format(Instant.now()); //$NON-NLS-1$
		final Path store = Path.of(ServerConfiguration.getServerKeyStorePath());
		try {
			changeStore(temporary -> {
				Files.write(temporary, Files.readAllBytes(store));
				runKeyTool(temporary.toFile(), new String(getKeyStorePassword()), alias, hosts, false);
			});
			writeCertificate(getKeyStore().getCertificate(alias), getNextCertificateFile());
			ServerConfiguration.store(Collections.singletonMap(ServerConfiguration.KEYSTORE_NEXT_ALIAS, alias));
		} catch (final IOException | GeneralSecurityException ex) {
			throw new ServerKeyStoreException(ex);
		}
	}

	/**
	 * Makes the prepared key and certificate the current ones. Connections have to be set up anew by the caller.
	 *
	 * @throws ServerKeyStoreException if none is prepared, or the change can't be stored
	 */
	public synchronized void useNextCertificate() throws ServerKeyStoreException {
		final Certificate next = getNextCertificate();
		if (next == null) {
			throw new ServerKeyStoreException("No certificate is prepared."); //$NON-NLS-1$
		}
		final Map<String, String> configuration = new LinkedHashMap<String, String>();
		configuration.put(ServerConfiguration.KEYSTORE_ALIAS, getNextAlias());
		configuration.put(ServerConfiguration.KEYSTORE_NEXT_ALIAS, null);
		try {
			ServerConfiguration.store(configuration);
			writeCertificate(next, getCertificateFile());
			Files.deleteIfExists(getNextCertificateFile().toPath());
		} catch (final IOException | GeneralSecurityException ex) {
			throw new ServerKeyStoreException(ex);
		}
	}

	/**
	 * Deletes every key but the current and the next one. Clients then have to ask for passwords that they keep encrypted
	 * with one of them.
	 *
	 * @return how many keys were deleted
	 * @throws ServerKeyStoreException if the key store can't be changed
	 */
	public synchronized int deleteOldKeys() throws ServerKeyStoreException {
		final List<String> old = getOldKeys();
		if (old.isEmpty()) {
			return 0;
		}
		try {
			// tells the type of the store by its content
			final KeyStore store = KeyStore.getInstance(new File(ServerConfiguration.getServerKeyStorePath()),
				getKeyStorePassword());
			for (final String alias : old) {
				store.deleteEntry(alias);
			}
			changeStore(temporary -> {
				try (OutputStream out = Files.newOutputStream(temporary)) {
					store.store(out, getKeyStorePassword());
				}
			});
			return old.size();
		} catch (final IOException | GeneralSecurityException ex) {
			throw new ServerKeyStoreException(ex);
		}
	}

	/**
	 * Lists the keys that are only used to decrypt passwords.
	 *
	 * @return their aliases
	 * @throws ServerKeyStoreException if the key store can't be read
	 */
	public List<String> getOldKeys() throws ServerKeyStoreException {
		final List<String> result = getOtherKeys();
		result.removeIf(alias -> alias.equalsIgnoreCase(getNextAlias()));
		return result;
	}

	private List<String> getOtherKeys() throws ServerKeyStoreException {
		final List<String> result = new ArrayList<String>();
		try {
			final KeyStore store = getKeyStore();
			for (final String alias : Collections.list(store.aliases())) {
				if (store.isKeyEntry(alias) && !alias.equalsIgnoreCase(getKeyStoreAlias())) {
					result.add(alias);
				}
			}
		} catch (final KeyStoreException ex) {
			throw new ServerKeyStoreException(ex);
		}
		return result;
	}

	/** Writes the changed key store into a file. */
	private interface StoreWriter {
		void write(Path temporary) throws IOException, GeneralSecurityException;
	}

	/* a crash leaves the old or the new store */
	private void changeStore(StoreWriter writer) throws IOException, GeneralSecurityException {
		final Path store = Path.of(ServerConfiguration.getServerKeyStorePath()).toAbsolutePath();
		final Path temporary = Files.createTempFile(store.getParent(), store.getFileName().toString(), ".tmp"); //$NON-NLS-1$
		try {
			FileUtil.restrictToOwner(temporary.toFile());
			writer.write(temporary);
			FileUtil.restrictToOwner(temporary.toFile());
			try {
				Files.move(temporary, store, StandardCopyOption.ATOMIC_MOVE);
			} catch (final AtomicMoveNotSupportedException ex) {
				Files.move(temporary, store, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
		unloadKeyStore();
	}

	/**
	 * Returns a certificate's fingerprint.
	 *
	 * @param certificate the certificate
	 * @return the SHA-256 hash, as other programs show it
	 * @throws GeneralSecurityException if the certificate can't be encoded
	 */
	public static String getFingerprint(Certificate certificate) throws GeneralSecurityException {
		final byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()); //$NON-NLS-1$
		return HexFormat.ofDelimiter(":").withUpperCase().formatHex(digest); //$NON-NLS-1$
	}
}
