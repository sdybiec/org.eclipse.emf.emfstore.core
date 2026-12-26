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
package org.eclipse.emf.emfstore.internal.admin;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts the parts of one backup with AES-256 in GCM mode. The key is made from a password and a salt that is new for each
 * backup.
 * <p>
 * A part is compressed and then split into chunks, each with a tag of its own, so nothing is used that wasn't checked and
 * large files need little memory. The nonce of a chunk contains the number of the part, the number of the chunk and whether it
 * is the last one. So nobody can exchange, reorder or cut off parts or chunks unnoticed, and no nonce is used twice.
 */
final class BackupCipher {

	private static final String KEY_DERIVATION = "PBKDF2WithHmacSHA256"; //$NON-NLS-1$
	private static final int ITERATIONS = 600_000;
	private static final int MAX_ITERATIONS = 10_000_000;
	private static final int SALT = 16;
	private static final int KEY_BITS = 256;
	private static final int NONCE = 12;
	private static final int TAG = 16;
	private static final int CHUNK = 64 * 1024;
	private static final int BITS = 8;

	private final Map<String, Object> parameters;
	private final SecretKeySpec key;

	private BackupCipher(Map<String, Object> parameters, byte[] salt, int iterations, char[] password)
		throws IOException {
		this.parameters = parameters;
		final PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_BITS);
		try {
			key = new SecretKeySpec(SecretKeyFactory.getInstance(KEY_DERIVATION).generateSecret(spec).getEncoded(), "AES"); //$NON-NLS-1$
		} catch (final GeneralSecurityException ex) {
			throw new IOException(ex);
		} finally {
			spec.clearPassword();
		}
	}

	/**
	 * Prepares the encryption of a new backup.
	 *
	 * @param password the password
	 * @return the cipher
	 * @throws IOException if this Java lacks the algorithm
	 */
	static BackupCipher create(char[] password) throws IOException {
		final byte[] salt = new byte[SALT];
		new SecureRandom().nextBytes(salt);
		return new BackupCipher(Json.object("cipher", "AES-256-GCM", "keyDerivation", KEY_DERIVATION, "iterations", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			(long) ITERATIONS, "salt", HexFormat.of().formatHex(salt)), salt, ITERATIONS, password); //$NON-NLS-1$
	}

	/**
	 * Prepares the decryption of a backup.
	 *
	 * @param parameters what {@link #getParameters()} returned when it was written
	 * @param password the password
	 * @return the cipher
	 * @throws IOException if the parameters are damaged or unknown
	 */
	static BackupCipher open(Map<String, Object> parameters, char[] password) throws IOException {
		final Object iterations = parameters.get("iterations"); //$NON-NLS-1$
		if (!KEY_DERIVATION.equals(parameters.get("keyDerivation")) || !"AES-256-GCM".equals(parameters.get("cipher")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			|| !(iterations instanceof Long) || (Long) iterations < 1 || (Long) iterations > MAX_ITERATIONS) {
			throw new IOException("This version doesn't know how the backup is encrypted."); //$NON-NLS-1$
		}
		final byte[] salt;
		try {
			salt = HexFormat.of().parseHex(String.valueOf(parameters.get("salt"))); //$NON-NLS-1$
		} catch (final IllegalArgumentException ex) {
			throw new IOException("The description of the backup's encryption is damaged.", ex); //$NON-NLS-1$
		}
		return new BackupCipher(parameters, salt, ((Long) iterations).intValue(), password);
	}

	/**
	 * Returns what is needed besides the password to decrypt the backup. It isn't secret.
	 *
	 * @return the parameters
	 */
	Map<String, Object> getParameters() {
		return parameters;
	}

	/**
	 * Encrypts a part.
	 *
	 * @param part the number of the part, used only once in a backup
	 * @param out where to write it; stays open
	 * @return the stream for the content, which has to be closed
	 */
	OutputStream encrypt(int part, OutputStream out) {
		return new DeflaterOutputStream(new EncryptingStream(part, out));
	}

	/**
	 * Decrypts a part.
	 *
	 * @param part the number of the part
	 * @param in the encrypted part
	 * @return the content
	 */
	InputStream decrypt(int part, InputStream in) {
		return new InflaterInputStream(new DecryptingStream(part, in));
	}

	private byte[] crypt(int mode, int part, long chunk, boolean last, byte[] data, int length) throws IOException {
		try {
			final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); //$NON-NLS-1$
			final byte[] nonce = ByteBuffer.allocate(NONCE).putInt(part).putLong(chunk << 1 | (last ? 1 : 0)).array();
			cipher.init(mode, key, new GCMParameterSpec(TAG * BITS, nonce));
			return cipher.doFinal(data, 0, length);
		} catch (final javax.crypto.AEADBadTagException ex) {
			throw new IOException("The password is wrong, or the backup is damaged.", ex); //$NON-NLS-1$
		} catch (final GeneralSecurityException ex) {
			throw new IOException(ex);
		}
	}

	private final class EncryptingStream extends OutputStream {

		private final int part;
		private final OutputStream out;
		private final byte[] buffer = new byte[CHUNK];
		private int count;
		private long chunk;
		private boolean closed;

		EncryptingStream(int part, OutputStream out) {
			this.part = part;
			this.out = out;
		}

		@Override
		public void write(int value) throws IOException {
			write(new byte[] { (byte) value }, 0, 1);
		}

		@Override
		public void write(byte[] data, int offset, int length) throws IOException {
			int done = 0;
			while (done < length) {
				if (count == CHUNK) {
					// more follows, so this isn't the last one
					writeChunk(false);
				}
				final int next = Math.min(length - done, CHUNK - count);
				System.arraycopy(data, offset + done, buffer, count, next);
				count += next;
				done += next;
			}
		}

		private void writeChunk(boolean last) throws IOException {
			out.write(crypt(Cipher.ENCRYPT_MODE, part, chunk++, last, buffer, count));
			count = 0;
		}

		@Override
		public void close() throws IOException {
			if (!closed) {
				closed = true;
				writeChunk(true);
				out.flush();
			}
		}
	}

	private final class DecryptingStream extends InputStream {

		private final int part;
		private final PushbackInputStream in;
		private ByteArrayInputStream current = new ByteArrayInputStream(new byte[0]);
		private long chunk;
		private boolean finished;

		DecryptingStream(int part, InputStream in) {
			this.part = part;
			this.in = new PushbackInputStream(new BufferedInputStream(in), 1);
		}

		private boolean next() throws IOException {
			while (current.available() == 0) {
				if (finished) {
					return false;
				}
				final byte[] data = in.readNBytes(CHUNK + TAG);
				final int following = in.read();
				if (following >= 0) {
					in.unread(following);
				}
				finished = following < 0;
				current = new ByteArrayInputStream(
					crypt(Cipher.DECRYPT_MODE, part, chunk++, finished, data, data.length));
			}
			return true;
		}

		@Override
		public int read() throws IOException {
			return next() ? current.read() : -1;
		}

		@Override
		public int read(byte[] data, int offset, int length) throws IOException {
			return length == 0 ? 0 : next() ? current.read(data, offset, length) : -1;
		}

		@Override
		public void close() throws IOException {
			in.close();
		}
	}
}
