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
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.NoSuchPaddingException;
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

	private static ServerKeyStoreManager instance;
	private KeyStore keyStore;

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
		try {
			if (password == null) {
				throw new ServerKeyStoreException("Password is null.");
			}
			final byte[] passwordBytes = Base64.decodeBase64(password.getBytes());
			final Cipher cipher = Cipher.getInstance(ServerConfiguration.getProperties().getProperty(
				ServerConfiguration.KEYSTORE_CIPHER_ALGORITHM, ServerConfiguration.KEYSTORE_CIPHER_ALGORITHM_DEFAULT));
			cipher.init(Cipher.DECRYPT_MODE, getDecryptionKey());
			return new String(cipher.doFinal(passwordBytes));
		} catch (final NoSuchAlgorithmException e) {
			throw new ServerKeyStoreException(e);
		} catch (final NoSuchPaddingException e) {
			throw new ServerKeyStoreException(e);
		} catch (final InvalidKeyException e) {
			throw new ServerKeyStoreException(e);
		} catch (final IllegalBlockSizeException e) {
			throw new ServerKeyStoreException(e);
		} catch (final BadPaddingException e) {
			throw new ServerKeyStoreException(e);
		}
	}

	private PrivateKey getDecryptionKey() throws ServerKeyStoreException {
		try {
			return (PrivateKey) getKeyStore().getKey(getKeyStoreAlias(), getKeyStorePassword());
		} catch (final ServerKeyStoreException e) {
			throw new ServerKeyStoreException(e);
		} catch (final KeyStoreException e) {
			throw new ServerKeyStoreException(e);
		} catch (final NoSuchAlgorithmException e) {
			throw new ServerKeyStoreException(e);
		} catch (final UnrecoverableKeyException e) {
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
		if (keyStore == null) {
			FileInputStream fileInputStream = null;
			try {
				final KeyStore newKeyStore = KeyStore.getInstance("JKS"); //$NON-NLS-1$
				fileInputStream = new FileInputStream(ServerConfiguration.getServerKeyStorePath());
				newKeyStore.load(fileInputStream, getKeyStorePassword());
				keyStore = newKeyStore;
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
		return keyStore;
	}

	/**
	 * Unloads the keystore by setting it to null.
	 */
	public void unloadKeyStore() {
		keyStore = null;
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
			keyManagerFactory.init(getKeyStore(), getKeyStorePassword());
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
		try {
			Files.createDirectories(file.toPath().toAbsolutePath().getParent());
			// first the password, so that a failure in between cannot leave a key nobody can open
			ServerConfiguration.store(configuration);
			runKeyTool(file, password);
			FileUtil.restrictToOwner(file);
			unloadKeyStore();
			final Certificate certificate = getKeyStore().getCertificate(CREATED_ALIAS);
			writeCertificate(certificate);
			ModelUtil.logInfo("Created a key for this server. Clients have to import its certificate, " //$NON-NLS-1$
				+ getCertificateFile() + ", SHA-256 fingerprint " + getFingerprint(certificate)); //$NON-NLS-1$
		} catch (final IOException ex) {
			throw new ServerKeyStoreException(ex);
		} catch (final GeneralSecurityException ex) {
			throw new ServerKeyStoreException(ex);
		}
	}

	/* The JDK has no public API to make a certificate, but every Java runtime has the keytool. */
	private static void runKeyTool(File keyStore, String password) throws IOException {
		final String host = getHostName();
		final boolean windows = System.getProperty("os.name", "").startsWith("Windows"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		final File keyTool = new File(System.getProperty("java.home"), "bin/keytool" + (windows ? ".exe" : "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		final ProcessBuilder builder = new ProcessBuilder(keyTool.getPath(), "-genkeypair", //$NON-NLS-1$
			"-alias", CREATED_ALIAS, "-keyalg", "RSA", "-keysize", "3072", "-sigalg", "SHA256withRSA", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
			"-validity", "3650", "-dname", "CN=" + host, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			"-ext", "SAN=" + ("localhost".equals(host) ? "" : "dns:" + host + ',') + "dns:localhost,ip:127.0.0.1", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
			"-storetype", "PKCS12", "-keystore", keyStore.getPath(), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			// other users of the machine can read a program's arguments
			"-storepass:env", PASSWORD_VARIABLE); //$NON-NLS-1$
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
		return "localhost"; //$NON-NLS-1$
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

	private static void writeCertificate(Certificate certificate) throws IOException, GeneralSecurityException {
		final String pem = "-----BEGIN CERTIFICATE-----\n" //$NON-NLS-1$
			+ java.util.Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(certificate.getEncoded())
			+ "\n-----END CERTIFICATE-----\n"; //$NON-NLS-1$
		Files.write(getCertificateFile().toPath(), pem.getBytes(StandardCharsets.US_ASCII));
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

	private static String getFingerprint(Certificate certificate) throws GeneralSecurityException {
		final byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()); //$NON-NLS-1$
		return HexFormat.ofDelimiter(":").withUpperCase().formatHex(digest); //$NON-NLS-1$
	}
}
