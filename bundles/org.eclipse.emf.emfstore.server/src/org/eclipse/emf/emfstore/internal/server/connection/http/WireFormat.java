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
package org.eclipse.emf.emfstore.internal.server.connection.http;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EFactory;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.impl.BinaryResourceImpl;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.XMLHelper;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.ecore.xmi.impl.XMIHelperImpl;
import org.eclipse.emf.emfstore.internal.common.FeatureMapResource;
import org.eclipse.emf.emfstore.internal.common.SerializationFilter;
import org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.StoredModels;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileChunk;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileTransferInformation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningPackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.FileBasedChangePackageImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.OperationFileWriter;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * The value encoding of the HTTP transport.
 * <p>
 * Every value is written as a one-byte tag followed by its data. Only the types that the EMFStore server
 * interfaces use can be written: {@code null}, strings, integers, longs, booleans, byte arrays, lists, EMF
 * objects and the two file transfer classes. EMF objects are written in EMF's binary resource format. The ids
 * of an {@link IdEObjectCollection}, such as a project, are not part of that format and are written after it.
 * Nothing is ever read with Java serialization, so a request cannot make the server create an arbitrary class.
 */
public final class WireFormat {

	/** Media type of request and response bodies. */
	public static final String CONTENT_TYPE = "application/x-emfstore-binary"; //$NON-NLS-1$

	/** Path prefix of every method. The interface name and the method name follow it. */
	public static final String PATH_PREFIX = "/emfstore/v1/"; //$NON-NLS-1$

	/**
	 * Request header naming the {@link ObjectEncoding} of model objects. The server answers in the encoding of the
	 * request.
	 */
	public static final String OBJECT_ENCODING_HEADER = "X-EMFStore-Object-Encoding"; //$NON-NLS-1$

	/**
	 * Request header with the gzip level, 1 to 9, the client wants the server to compress its answer with. A
	 * client on a slow link asks for 9, which is about 10% smaller than the default 6 for a little more of the
	 * server's time. Without the header the server uses its own setting. A client that wants no compression does
	 * not send {@code Accept-Encoding: gzip}.
	 */
	public static final String COMPRESSION_HEADER = "X-EMFStore-Compression"; //$NON-NLS-1$

	/** The gzip level used when nothing else is set, the same as {@link java.util.zip.Deflater#DEFAULT_COMPRESSION}. */
	public static final int DEFAULT_COMPRESSION = 6;

	/**
	 * Header of the answer to a login with the certificate that the server uses next, as Base64 of its DER form.
	 */
	public static final String NEXT_CERTIFICATE_HEADER = "X-EMFStore-Next-Certificate"; //$NON-NLS-1$

	/**
	 * Header of every answer with the id of the time zone in which the server writes dates to compute checksums. A client
	 * has to do the same to get the same checksums.
	 */
	public static final String CHECKSUM_TIME_ZONE_HEADER = "X-EMFStore-Checksum-Time-Zone"; //$NON-NLS-1$

	/**
	 * Parses a gzip level.
	 *
	 * @param value the text, may be {@code null}
	 * @param lowest the lowest level accepted
	 * @return the level, or {@code null} if the text is not a whole number from {@code lowest} to 9
	 */
	public static Integer parseCompression(String value, int lowest) {
		if (value == null) {
			return null;
		}
		try {
			final int level = Integer.parseInt(value.trim());
			return level >= lowest && level <= Deflater.BEST_COMPRESSION ? Integer.valueOf(level) : null;
		} catch (final NumberFormatException ex) {
			return null;
		}
	}

	/**
	 * Wraps a stream in gzip at the given level.
	 *
	 * @param out the stream
	 * @param level the gzip level, 1 to 9
	 * @param syncFlush whether {@code flush()} flushes the compressor, as a streamed answer needs
	 * @return the gzip stream
	 * @throws IOException if writing the gzip header fails
	 */
	public static GZIPOutputStream gzip(OutputStream out, final int level, boolean syncFlush) throws IOException {
		return new GZIPOutputStream(out, BUFFER_SIZE, syncFlush) {
			{
				def.setLevel(level);
			}
		};
	}


	/** How model objects are encoded on the wire. Readers accept either, whatever the request asked for. */
	public enum ObjectEncoding {
		/** EMF's binary format, streamed without a copy. The default. */
		BINARY,
		/** XMI text, readable when troubleshooting. Each object is copied before it is written. */
		XMI;

		/**
		 * Parses an encoding name, ignoring case.
		 *
		 * @param name the name, or {@code null} for the default
		 * @return the encoding, or {@code null} if the name is unknown
		 */
		public static ObjectEncoding parse(String name) {
			if (name == null || name.trim().length() == 0) {
				return BINARY;
			}
			for (final ObjectEncoding encoding : values()) {
				if (encoding.name().equalsIgnoreCase(name.trim())) {
					return encoding;
				}
			}
			return null;
		}
	}

	/** First byte of a response that carries a result. */
	public static final byte RESULT = 0;

	/**
	 * Where a receiver wants change packages received into files rather than into memory. A change package with at
	 * least {@link #getThreshold()} operations is written to its file one operation at a time as it arrives, so the
	 * receiver never holds more than one operation of it.
	 */
	public interface ChangePackageFiles {

		/**
		 * @return the number of operations from which a change package is received into a file; 0 for every change
		 *         package, however small
		 */
		int getThreshold();

		/**
		 * @return a new, empty file based change package to receive into
		 * @throws IOException if it cannot be created
		 */
		FileBasedChangePackage create() throws IOException;

		/**
		 * Called after each operation of a change package received into a file has been written to it, for example
		 * to report progress. The operation is about to be forgotten; do not keep it.
		 *
		 * @param operation the operation
		 * @param index its position in the change package
		 */
		default void written(AbstractOperation operation, int index) {
			// nothing by default
		}
	}

	/** First byte of a response that carries an error. */
	public static final byte ERROR = 1;

	private static final byte NULL = 0;
	private static final byte STRING = 1;
	private static final byte INTEGER = 2;
	private static final byte LONG = 3;
	private static final byte BOOLEAN = 4;
	private static final byte BYTES = 5;
	private static final byte LIST = 6;
	private static final byte EOBJECT = 7;
	private static final byte FILE_CHUNK = 8;
	private static final byte FILE_TRANSFER_INFORMATION = 9;
	private static final byte EOBJECT_XMI = 10;
	private static final byte CHANGE_PACKAGE_FILE = 11;

	private static final int MAX_LIST_SIZE = 10000000;
	private static final int DIRECT_READ_LIMIT = 1 << 20;
	/*
	 * Buffers are created per call and per object, so they stay small: most objects are a few kilobytes,
	 * and 8 KB already reads the bytes in blocks rather than one at a time. Only a chunk being written
	 * grows, up to the largest frame, and only when an object is that large.
	 */
	private static final int BUFFER_SIZE = 1 << 13;

	/** System property with the stack size, in bytes, of the threads that write and read objects. */
	public static final String DEEP_STACK_PROPERTY = "emfstore.connection.http.stackSize"; //$NON-NLS-1$

	/** Default stack size: 1 GB of reserved address space, far more than a chain of 50,000 references needs. */
	private static final long DEEP_STACK_DEFAULT = 1L << 30;

	private static final String DEEP_STACK_THREAD_NAME = "EMFStore object transfer "; //$NON-NLS-1$

	private static final int CHUNK_SIZE = 1 << 16;
	private static final int FIRST_CHUNK_BUFFER = 1 << 12;
	private static final Map<String, Object> XMI_SAVE_OPTIONS = xmiSaveOptions();
	private static final Map<String, Object> XMI_LOAD_OPTIONS = xmiLoadOptions();

	private WireFormat() {
	}

	/** The most data {@link #drainBody} reads after a message before giving up on the connection. */
	private static final int MAX_DRAIN = 64 * 1024;

	/**
	 * Reads what is left of an HTTP body after its message, which is normally only the end of the chunked
	 * encoding. Both the JDK client and Jetty reuse a connection for the next call only once the body was read to
	 * its end, and a gzip stream stops at its own trailer without reading on.
	 *
	 * @param raw the body below any gzip stream
	 * @return the number of bytes that were left; more than {@value #MAX_DRAIN} means the body did not end
	 * @throws IOException if reading fails
	 */
	public static long drainBody(InputStream raw) throws IOException {
		// normally the body has ended already, so nothing is allocated
		if (raw.read() == -1) {
			return 0;
		}
		final byte[] buffer = new byte[4096];
		long total = 1;
		int read;
		while (total <= MAX_DRAIN && (read = raw.read(buffer)) != -1) {
			total += read;
		}
		return total;
	}

	/**
	 * Writes a value.
	 *
	 * @param out the stream
	 * @param value the value
	 * @throws IOException if writing fails or the value has a type the transport does not carry
	 */
	public static void writeValue(DataOutputStream out, Object value) throws IOException {
		writeValue(out, value, ObjectEncoding.BINARY);
	}

	/**
	 * Writes a value, encoding model objects as given.
	 *
	 * @param out the stream
	 * @param value the value
	 * @param encoding how to encode model objects
	 * @throws IOException if writing fails or the value has a type the transport does not carry
	 */
	public static void writeValue(DataOutputStream out, Object value, ObjectEncoding encoding) throws IOException {
		if (value == null) {
			out.writeByte(NULL);
		} else if (value instanceof String) {
			out.writeByte(STRING);
			writeString(out, (String) value);
		} else if (value instanceof Integer) {
			out.writeByte(INTEGER);
			out.writeInt((Integer) value);
		} else if (value instanceof Long) {
			out.writeByte(LONG);
			out.writeLong((Long) value);
		} else if (value instanceof Boolean) {
			out.writeByte(BOOLEAN);
			out.writeBoolean((Boolean) value);
		} else if (value instanceof byte[]) {
			out.writeByte(BYTES);
			writeBytes(out, (byte[]) value);
		} else if (value instanceof List<?>) {
			final List<?> list = (List<?>) value;
			out.writeByte(LIST);
			out.writeInt(list.size());
			for (final Object item : list) {
				writeValue(out, item, encoding);
			}
		} else if (value instanceof Object[]) {
			final Object[] array = (Object[]) value;
			out.writeByte(LIST);
			out.writeInt(array.length);
			for (final Object item : array) {
				writeValue(out, item, encoding);
			}
		} else if (value instanceof FileBasedChangePackage) {
			out.writeByte(CHANGE_PACKAGE_FILE);
			ChangePackageFileTransfer.write(out, (FileBasedChangePackage) value, encoding);
		} else if (value instanceof EObject && encoding == ObjectEncoding.XMI) {
			out.writeByte(EOBJECT_XMI);
			writeEObjectXmi(out, (EObject) value);
		} else if (value instanceof EObject) {
			out.writeByte(EOBJECT);
			writeEObject(out, (EObject) value);
		} else if (value instanceof FileChunk) {
			final FileChunk chunk = (FileChunk) value;
			out.writeByte(FILE_CHUNK);
			writeFileTransferInformation(out, chunk.getFileInformation());
			out.writeBoolean(chunk.isLast());
			writeBytes(out, chunk.getData());
		} else if (value instanceof FileTransferInformation) {
			out.writeByte(FILE_TRANSFER_INFORMATION);
			writeFileTransferInformation(out, (FileTransferInformation) value);
		} else {
			throw new IOException("The HTTP transport cannot carry a value of type " //$NON-NLS-1$
				+ value.getClass().getName());
		}
	}

	/**
	 * Reads a value written by {@link #writeValue(DataOutputStream, Object)}.
	 *
	 * @param in the stream
	 * @return the value
	 * @throws IOException if reading fails or the data is malformed
	 */
	public static Object readValue(DataInputStream in) throws IOException {
		return readValue(in, null);
	}

	/**
	 * Reads a value written by {@link #writeValue(DataOutputStream, Object)}, receiving large change packages into
	 * files.
	 *
	 * @param in the stream
	 * @param files where to receive change packages into files, or {@code null} to receive them in memory
	 * @return the value
	 * @throws IOException if reading fails or the data is malformed
	 */
	public static Object readValue(DataInputStream in, ChangePackageFiles files) throws IOException {
		return readValue(in, files, true);
	}

	/**
	 * Reads a value that comes from somebody the receiver doesn't trust. It never opens an address in the value: a
	 * package has to be registered, and a reference to something outside the value stays unresolved.
	 *
	 * @param in the stream
	 * @param files where to receive change packages, or {@code null} to receive them in memory
	 * @return the value
	 * @throws IOException if reading fails
	 */
	public static Object readUntrustedValue(DataInputStream in, ChangePackageFiles files) throws IOException {
		return readValue(in, files, false);
	}

	private static Object readValue(DataInputStream in, ChangePackageFiles files, boolean trusted)
		throws IOException {
		final byte tag = in.readByte();
		switch (tag) {
		case NULL:
			return null;
		case STRING:
			return readString(in);
		case INTEGER:
			return in.readInt();
		case LONG:
			return in.readLong();
		case BOOLEAN:
			return in.readBoolean();
		case BYTES:
			return readBytes(in);
		case LIST:
			final int size = in.readInt();
			if (size < 0 || size > MAX_LIST_SIZE) {
				throw new IOException("Invalid list size " + size); //$NON-NLS-1$
			}
			final List<Object> list = new ArrayList<Object>(Math.min(size, 1024));
			for (int i = 0; i < size; i++) {
				list.add(readValue(in, files, trusted));
			}
			return list;
		case EOBJECT:
			return readEObject(in, files, trusted);
		case EOBJECT_XMI:
			return toFileIfLarge(readEObjectXmi(in, trusted), files);
		case CHANGE_PACKAGE_FILE:
			return ChangePackageFileTransfer.read(in, files);
		case FILE_CHUNK:
			final FileTransferInformation information = readFileTransferInformation(in);
			final boolean last = in.readBoolean();
			final byte[] data = readBytes(in);
			return new FileChunk(information, last, data);
		case FILE_TRANSFER_INFORMATION:
			return readFileTransferInformation(in);
		default:
			throw new IOException("Unknown value tag " + tag); //$NON-NLS-1$
		}
	}

	/**
	 * Writes a string that may be longer than {@link DataOutputStream#writeUTF(String)} allows.
	 *
	 * @param out the stream
	 * @param value the string, or {@code null}
	 * @throws IOException if writing fails
	 */
	public static void writeString(DataOutputStream out, String value) throws IOException {
		if (value == null) {
			out.writeInt(-1);
			return;
		}
		writeBytes(out, value.getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Reads a string written by {@link #writeString(DataOutputStream, String)}.
	 *
	 * @param in the stream
	 * @return the string, or {@code null}
	 * @throws IOException if reading fails
	 */
	public static String readString(DataInputStream in) throws IOException {
		final byte[] bytes = readBytes(in);
		return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
	}

	private static void writeBytes(DataOutputStream out, byte[] bytes) throws IOException {
		if (bytes == null) {
			out.writeInt(-1);
			return;
		}
		out.writeInt(bytes.length);
		out.write(bytes);
	}

	private static byte[] readBytes(DataInputStream in) throws IOException {
		final int length = in.readInt();
		if (length == -1) {
			return null;
		}
		if (length < 0) {
			throw new IOException("Invalid length " + length); //$NON-NLS-1$
		}
		if (length <= DIRECT_READ_LIMIT) {
			final byte[] bytes = new byte[length];
			in.readFully(bytes);
			return bytes;
		}
		// grow with the data actually received, so a forged length cannot allocate memory up front
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream(DIRECT_READ_LIMIT);
		final byte[] buffer = new byte[BUFFER_SIZE];
		int remaining = length;
		while (remaining > 0) {
			final int read = in.read(buffer, 0, Math.min(buffer.length, remaining));
			if (read < 0) {
				throw new java.io.EOFException();
			}
			bytes.write(buffer, 0, read);
			remaining -= read;
		}
		return bytes.toByteArray();
	}

	/**
	 * Writes an error response body after the {@link #ERROR} byte.
	 *
	 * @param out the stream
	 * @param error the exception the server method threw
	 * @throws IOException if writing fails
	 */
	public static void writeError(DataOutputStream out, Throwable error) throws IOException {
		final String className = error instanceof ESException ? error.getClass().getName() : ESException.class
			.getName();
		writeString(out, className);
		writeString(out, error.getMessage());
	}

	/**
	 * Reads an error written by {@link #writeError(DataOutputStream, Throwable)} and turns it into an exception.
	 * Only subclasses of {@link ESException} from EMFStore's own packages are created, and only through a
	 * constructor that takes the message, or the sent class's own default constructor. Any other class name gives a plain {@link ESException}.
	 *
	 * @param in the stream
	 * @return the exception
	 * @throws IOException if reading fails
	 */
	public static ESException readError(DataInputStream in) throws IOException {
		final String className = readString(in);
		final String message = readString(in);
		return createException(className, message);
	}

	private static ESException createException(String className, String message) {
		if (className != null && className.startsWith("org.eclipse.emf.emfstore.")) { //$NON-NLS-1$
			try {
				Class<?> type = Class.forName(className, false, WireFormat.class.getClassLoader());
				while (type != null && ESException.class.isAssignableFrom(type)) {
					final boolean exact = type.getName().equals(className);
					try {
						final java.lang.reflect.Constructor<?> constructor = type.getConstructor(String.class);
						// a subclass without a message constructor becomes its nearest superclass that has one
						final String text = exact ? message : className + ": " + message; //$NON-NLS-1$
						return (ESException) constructor.newInstance(text);
					} catch (final NoSuchMethodException ex) {
						// the sent class itself may only have a default constructor with a fixed message, such as
						// ESUpdateRequiredException, which callers catch by type
						if (exact) {
							try {
								return (ESException) type.getConstructor().newInstance();
							} catch (final NoSuchMethodException none) {
								// fall back to a superclass
							}
						}
						type = type.getSuperclass();
					}
				}
			} catch (final ReflectiveOperationException ex) {
				// fall through to a plain exception
			} catch (final LinkageError ex) {
				// fall through to a plain exception
			}
		}
		return new ESException(className == null ? message : className + ": " + message); //$NON-NLS-1$
	}

	private static void writeFileTransferInformation(DataOutputStream out, FileTransferInformation information)
		throws IOException {
		if (information == null) {
			out.writeBoolean(false);
			return;
		}
		out.writeBoolean(true);
		writeString(out, information.getFileIdentifier().getIdentifier());
		out.writeInt(information.getFileSize());
		out.writeInt(information.getChunkNumber());
	}

	private static FileTransferInformation readFileTransferInformation(DataInputStream in) throws IOException {
		if (!in.readBoolean()) {
			return null;
		}
		final org.eclipse.emf.emfstore.internal.server.model.FileIdentifier identifier = org.eclipse.emf.emfstore.internal.server.model.ModelFactory.eINSTANCE
			.createFileIdentifier();
		identifier.setIdentifier(readString(in));
		final FileTransferInformation information = new FileTransferInformation(identifier, in.readInt());
		information.setChunkNumber(in.readInt());
		return information;
	}

	/*
	 * An object travels as a framed stream: chunks of at most CHUNK_SIZE bytes, each preceded by its length, and a
	 * zero length at the end. The object is written straight into the frames in EMF's binary format, without a copy
	 * and without holding the whole encoding in memory, and the reader parses it from the frames as they arrive.
	 * The element ids of a collection follow, as a separate list, in the order the writer met the objects.
	 */
	private static void writeEObject(final DataOutputStream out, final EObject value) throws IOException {
		onDeepStack(new DeepStackTask<Void>() {
			public Void call() throws IOException {
				writeEObjectOnThisThread(out, value);
				return null;
			}
		});
	}

	private static void writeEObjectOnThisThread(DataOutputStream out, EObject value) throws IOException {
		final ChunkedOutputStream frames = new ChunkedOutputStream(out);
		final StreamingWriter writer = new StreamingWriter(frames, value instanceof IdEObjectCollection);
		writer.writeRoot((InternalEObject) value);
		writer.flush();
		frames.finish();

		if (value instanceof IdEObjectCollection) {
			final IdEObjectCollection collection = (IdEObjectCollection) value;
			final List<EObject> order = writer.getOrder();
			out.writeInt(order.size());
			for (final EObject eObject : order) {
				final ModelElementId id = collection.getModelElementId(eObject);
				writeString(out, id == null ? null : id.getId());
			}
		} else {
			out.writeInt(-1);
		}
	}

	private static EObject readEObject(final DataInputStream in, final ChangePackageFiles files,
		final boolean trusted) throws IOException {
		return onDeepStack(new DeepStackTask<EObject>() {
			public EObject call() throws IOException {
				return readEObjectOnThisThread(in, files, trusted);
			}
		});
	}

	/**
	 * Work that EMF's binary format does recursively.
	 *
	 * @param <T> the result type
	 */
	private interface DeepStackTask<T> {
		T call() throws IOException;
	}

	/*
	 * EMF's binary format writes an object that is referenced before it is reached through containment in full, at
	 * the point of the reference, and reads it back the same way, so each step of a chain of references nests the
	 * calls one level deeper. In a project with many cross-references the chain can run through most of the
	 * project: 10,000 elements with random references overflow an ordinary thread's stack. Objects are therefore
	 * written and read on a thread with a large stack. The stack is only reserved address space; memory is used
	 * only as deep as a transfer actually goes.
	 */
	private static final long DEEP_STACK_SIZE = Long.getLong(DEEP_STACK_PROPERTY, DEEP_STACK_DEFAULT);

	private static final ExecutorService DEEP_STACK_THREADS = new ThreadPoolExecutor(0, Integer.MAX_VALUE, 30,
		TimeUnit.SECONDS, new SynchronousQueue<Runnable>(), new ThreadFactory() {
			private final AtomicInteger count = new AtomicInteger();

			public Thread newThread(Runnable task) {
				final Thread thread = new Thread(null, task,
					DEEP_STACK_THREAD_NAME + count.incrementAndGet(), DEEP_STACK_SIZE);
				thread.setDaemon(true);
				return thread;
			}
		});

	private static <T> T onDeepStack(final DeepStackTask<T> task) throws IOException {
		if (Thread.currentThread().getName().startsWith(DEEP_STACK_THREAD_NAME)) {
			return task.call();
		}
		final Future<T> result = DEEP_STACK_THREADS.submit(new Callable<T>() {
			public T call() throws IOException {
				return task.call();
			}
		});
		try {
			return result.get();
		} catch (final InterruptedException e) {
			result.cancel(true);
			Thread.currentThread().interrupt();
			final InterruptedIOException interrupted = new InterruptedIOException("Interrupted during a transfer"); //$NON-NLS-1$
			interrupted.initCause(e);
			throw interrupted;
		} catch (final ExecutionException e) {
			final Throwable cause = e.getCause();
			if (cause instanceof IOException) {
				throw (IOException) cause;
			}
			if (cause instanceof RuntimeException) {
				throw (RuntimeException) cause;
			}
			if (cause instanceof Error) {
				throw (Error) cause;
			}
			throw new IOException(cause);
		}
	}

	private static EObject readEObjectOnThisThread(DataInputStream in, ChangePackageFiles files, boolean trusted)
		throws IOException {
		final ChunkedInputStream frames = new ChunkedInputStream(in);
		final StreamingResource resource = new StreamingResource(files);
		new ReceivingResourceSet(trusted).getResources().add(resource);
		boolean loaded = false;
		try {
			// EMF's binary reader takes one byte at a time when loaded without a buffer; the frames end at their
			// end marker, so the buffer cannot read past the object
			resource.load(new BufferedInputStream(frames, BUFFER_SIZE), null);
			loaded = true;
		} catch (final NotLoadedException ex) {
			throw new IOException(ex.getMessage(), ex);
		} catch (final RuntimeException ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: how EMF's binary reader fails for a class it doesn't find
			if (trusted) {
				// a client's application may want to know which package or class is missing
				throw ex;
			}
			throw new IOException("The data can't be read. It is damaged, or it contains a class that is not known here, " //$NON-NLS-1$
				+ "for example from a newer version.", ex); //$NON-NLS-1$
		} finally {
			if (!loaded) {
				resource.deleteReceived();
			}
			frames.drain();
		}
		if (resource.getContents().size() != 1) {
			throw new IOException("Expected exactly one object"); //$NON-NLS-1$
		}
		final EObject result = resource.getContents().get(0);
		if (result instanceof FileBasedChangePackage) {
			throw new IOException("A file based change package must be sent as its file"); //$NON-NLS-1$
		}

		final int idCount = in.readInt();
		if (idCount >= 0) {
			if (!(result instanceof IdEObjectCollection)) {
				throw new IOException("Ids sent for an object that is not a collection"); //$NON-NLS-1$
			}
			final List<InternalEObject> objects = resource.getLoadedObjects();
			if (idCount != objects.size()) {
				throw new IOException("Expected " + objects.size() + " ids but got " + idCount); //$NON-NLS-1$ //$NON-NLS-2$
			}
			final Map<EObject, String> sentIds = new IdentityHashMap<EObject, String>();
			for (int i = 0; i < idCount; i++) {
				final String id = readString(in);
				if (id != null) {
					sentIds.put(objects.get(i), id);
				}
			}
			initIds((IdEObjectCollection) result, sentIds);
		}
		resource.releaseLoadedObjects();
		final FileBasedChangePackage received = resource.getReceived();
		if (received != null) {
			// the operations went straight into the file; the rest of the change package is its log message
			try {
				received.setLogMessage(((ChangePackage) result).getLogMessage());
				received.save();
			} catch (final IOException ex) {
				deleteFiles(received);
				throw ex;
			}
			return received;
		}
		EcoreUtil.resolveAll(result);
		resource.getContents().remove(result);
		return toFileIfLarge(result, files);
	}

	/*
	 * A change package that was received in memory, because it was sent as XMI or was small, goes into a file if the
	 * receiver wants it there.
	 */
	private static EObject toFileIfLarge(EObject value, ChangePackageFiles files) throws IOException {
		if (files == null || value == null || value.eClass() != VersioningPackage.Literals.CHANGE_PACKAGE) {
			return value;
		}
		final ChangePackage changePackage = (ChangePackage) value;
		if (files.getThreshold() > 0 && changePackage.getOperations().size() < files.getThreshold()) {
			return value;
		}
		final FileBasedChangePackage received = files.create();
		try {
			final OperationFileWriter writer = new OperationFileWriter(received);
			try {
				for (final AbstractOperation operation : new ArrayList<AbstractOperation>(
					changePackage.getOperations())) {
					writer.write(operation);
				}
			} finally {
				writer.close();
			}
			received.setLogMessage(changePackage.getLogMessage());
			received.save();
		} catch (final IOException ex) {
			deleteFiles(received);
			throw ex;
		}
		return received;
	}

	/*
	 * XMI travels in the same frames. A collection's element ids are written inline, as xmi:id attributes, so they
	 * can be read in the text. XMI needs the object in a resource of its own, so it is copied first.
	 */
	private static void writeEObjectXmi(DataOutputStream out, EObject value) throws IOException {
		final ChunkedOutputStream frames = new ChunkedOutputStream(out);
		saveXmi(frames, value, null, null);
		frames.finish();
	}

	/**
	 * Writes an object that contains a project, or another collection of elements, as an XMI document. The collection
	 * isn't changed, and stays where it is.
	 *
	 * @param out where to write; it is not closed
	 * @param envelope the object, without the collection
	 * @param containment the reference to write the collection in
	 * @param collection the collection
	 * @throws IOException if that fails
	 */
	public static void writeXmi(final OutputStream out, final EObject envelope, final EReference containment,
		final IdEObjectCollection collection) throws IOException {
		onDeepStack(new DeepStackTask<Void>() {
			public Void call() throws IOException {
				saveXmi(out, collection, envelope, containment);
				return null;
			}
		});
	}

	/**
	 * Reads what {@link #writeXmi} wrote.
	 *
	 * @param in where to read
	 * @return the object; the collections of elements that it contains know the ids of their elements
	 * @throws IOException if that fails
	 */
	public static EObject readXmi(final InputStream in) throws IOException {
		return onDeepStack(new DeepStackTask<EObject>() {
			public EObject call() throws IOException {
				return loadXmi(in, true, true);
			}
		});
	}

	private static void saveXmi(OutputStream out, EObject source, EObject envelope, EReference containment)
		throws IOException {
		final XMIResource resource = new FeatureMapResource(ModelUtil.VIRTUAL_URI);
		new ResourceSetImpl().getResources().add(resource);
		final EObject copy = ModelUtil.clone(source);
		if (envelope == null) {
			resource.getContents().add(copy);
		} else {
			resource.getContents().add(envelope);
			envelope.eSet(containment, copy);
		}
		try {
			if (source instanceof IdEObjectCollection) {
				final IdEObjectCollection collection = (IdEObjectCollection) source;
				final TreeIterator<EObject> originals = EcoreUtil.getAllContents(source, false);
				final TreeIterator<EObject> copies = EcoreUtil.getAllContents(copy, false);
				while (originals.hasNext()) {
					if (!copies.hasNext()) {
						throw new IOException("The copy of the collection has fewer objects than the original"); //$NON-NLS-1$
					}
					final EObject copied = copies.next();
					final ModelElementId id = collection.getModelElementId(originals.next());
					if (id != null) {
						resource.setID(copied, id.getId());
					}
				}
			}
			resource.save(out, XMI_SAVE_OPTIONS);
		} finally {
			resource.getContents().clear();
		}
	}

	private static EObject readEObjectXmi(DataInputStream in, boolean trusted) throws IOException {
		final ChunkedInputStream frames = new ChunkedInputStream(in);
		final EObject result;
		try {
			result = loadXmi(frames, false, trusted);
		} finally {
			frames.drain();
		}
		if (result instanceof FileBasedChangePackage) {
			throw new IOException("A file based change package must be sent as its file"); //$NON-NLS-1$
		}
		return result;
	}

	private static EObject loadXmi(InputStream in, boolean inEnvelope, boolean trusted) throws IOException {
		final XMIResource resource = new FeatureMapResource(ModelUtil.VIRTUAL_URI) {
			@Override
			protected XMLHelper createXMLHelper() {
				return new XMIHelperImpl(this) {
					@Override
					public void setValue(EObject object, EStructuralFeature feature, Object value, int position) {
						if (!addEntry(object, feature, value)) {
							super.setValue(object, feature, value, position);
						}
					}

					@Override
					protected Object createFromString(EFactory eFactory, EDataType eDataType, String value) {
						if (SerializationFilter.isSerialized(eDataType, value)) {
							return SerializationFilter.createFromString(eFactory, eDataType, value);
						}
						return super.createFromString(eFactory, eDataType, value);
					}
				};
			}
		};
		new ReceivingResourceSet(trusted).getResources().add(resource);
		try {
			resource.load(in, XMI_LOAD_OPTIONS);
		} catch (final NotLoadedException ex) {
			throw new IOException(ex.getMessage(), ex);
		} catch (final IOException ex) {
			final String newer = StoredModels.explainNewer(ex);
			throw newer == null ? ex : new IOException(newer, ex);
		}
		if (resource.getContents().size() != 1) {
			throw new IOException("Expected exactly one object"); //$NON-NLS-1$
		}
		final EObject result = resource.getContents().get(0);
		final List<IdEObjectCollection> collections = new ArrayList<IdEObjectCollection>();
		if (result instanceof IdEObjectCollection) {
			collections.add((IdEObjectCollection) result);
		} else if (inEnvelope) {
			for (final EObject child : result.eContents()) {
				if (child instanceof IdEObjectCollection) {
					collections.add((IdEObjectCollection) child);
				}
			}
		}
		for (final IdEObjectCollection collection : collections) {
			final Map<EObject, String> sentIds = new IdentityHashMap<EObject, String>();
			final TreeIterator<EObject> contents = EcoreUtil.getAllContents(collection, false);
			while (contents.hasNext()) {
				final EObject element = contents.next();
				final String id = resource.getID(element);
				if (id != null) {
					sentIds.put(element, id);
				}
			}
			initIds(collection, sentIds);
		}
		EcoreUtil.resolveAll(result);
		resource.getContents().remove(result);
		return result;
	}

	private static Map<String, Object> xmiSaveOptions() {
		final Map<String, Object> options = new HashMap<String, Object>();
		options.put(XMLResource.OPTION_ENCODING, "UTF-8"); //$NON-NLS-1$
		return Collections.unmodifiableMap(options);
	}

	private static Map<String, Object> xmiLoadOptions() {
		// the text comes from the network: no document type, no external entities
		final Map<String, Boolean> features = new HashMap<String, Boolean>();
		features.put("http://apache.org/xml/features/disallow-doctype-decl", Boolean.TRUE); //$NON-NLS-1$
		features.put("http://xml.org/sax/features/external-general-entities", Boolean.FALSE); //$NON-NLS-1$
		features.put("http://xml.org/sax/features/external-parameter-entities", Boolean.FALSE); //$NON-NLS-1$
		features.put("http://apache.org/xml/features/nonvalidating/load-external-dtd", Boolean.FALSE); //$NON-NLS-1$
		final Map<String, Object> options = new HashMap<String, Object>();
		options.put(XMLResource.OPTION_PARSER_FEATURES, features);
		// resolve references to objects further on in the text once at the end, rather than each by a search of
		// everything read so far, which makes a project with many forward references take quadratic time
		options.put(XMLResource.OPTION_DEFER_IDREF_RESOLUTION, Boolean.TRUE);
		return Collections.unmodifiableMap(options);
	}

	/**
	 * Creates an empty file based change package in a new temporary file.
	 *
	 * @param deleteOnExit whether the JVM should delete the file when it exits, for a receiver that may keep it
	 * @return the change package
	 * @throws IOException if the file cannot be created
	 */
	public static FileBasedChangePackage newTemporaryChangePackage(boolean deleteOnExit) throws IOException {
		final File file = File.createTempFile("temp-", ".eoc"); //$NON-NLS-1$ //$NON-NLS-2$
		if (deleteOnExit) {
			file.deleteOnExit();
			new File(file.getPath() + FileBasedChangePackageImpl.TEMP_SUFFIX).deleteOnExit();
		}
		final FileBasedChangePackage changePackage = VersioningFactory.eINSTANCE.createFileBasedChangePackage();
		try {
			changePackage.initialize(file.getAbsolutePath());
		} catch (final IllegalStateException ex) {
			deleteFiles(changePackage);
			throw new IOException(ex);
		}
		return changePackage;
	}

	/**
	 * Deletes the files of a change package received into files, for a receiver that no longer needs them.
	 *
	 * @param changePackage the change package
	 */
	public static void deleteFiles(FileBasedChangePackage changePackage) {
		if (changePackage.getFilePath() == null) {
			return;
		}
		new File(changePackage.getFilePath()).delete();
		new File(changePackage.getTempFilePath()).delete();
	}

	private static void initIds(IdEObjectCollection collection, Map<EObject, String> sentIds) {
		final Map<EObject, String> eObjectToIdMap = new LinkedHashMap<EObject, String>();
		final Map<String, EObject> idToEObjectMap = new HashMap<String, EObject>();
		// Walk the contents directly: getAllModelElements() would first build the collection's own caches,
		// with a new id for every element, only for them to be replaced below.
		for (final EObject root : collection.getModelElements()) {
			putId(root, sentIds, eObjectToIdMap, idToEObjectMap);
			final TreeIterator<EObject> contents = root.eAllContents();
			while (contents.hasNext()) {
				putId(contents.next(), sentIds, eObjectToIdMap, idToEObjectMap);
			}
		}
		collection.initMapping(eObjectToIdMap, idToEObjectMap);
	}

	private static void putId(EObject modelElement, Map<EObject, String> sentIds,
		Map<EObject, String> eObjectToIdMap, Map<String, EObject> idToEObjectMap) {
		String id = sentIds.get(modelElement);
		if (id == null) {
			// elements without an id get a new one, as EMFStore always did
			id = ModelFactory.eINSTANCE.createModelElementId().getId();
		}
		eObjectToIdMap.put(modelElement, id);
		idToEObjectMap.put(id, modelElement);
	}

	/**
	 * Writes an object tree in EMF's binary format straight to a stream, without copying it first.
	 * <p>
	 * EMF's writer keeps the objects it has written in a hash map, and some EMFStore classes, such as model element
	 * ids, are equal when their content is; two equal ids in one change package would be written as one object and
	 * one of them lost. This writer tells objects apart by identity. It writes objects inside the tree being sent in
	 * full, as a copy in its own resource would be, and objects outside it as references by URI. A change package's
	 * operations are each forgotten once written, so memory stays bounded by the largest single operation.
	 */
	public static final class StreamingWriter extends BinaryResourceImpl.EObjectOutputStream {

		private final IndexMap index;
		private InternalEObject root;
		private InternalEObject current;

		/**
		 * Creates a writer. Model objects are normally written through
		 * {@link WireFormat#writeValue(DataOutputStream, Object)}; this is public for tests of its memory use.
		 *
		 * @param out the stream to write to
		 * @param recordOrder whether to remember the order of all objects written, to send a collection's ids
		 * @throws IOException if writing the header fails
		 */
		public StreamingWriter(OutputStream out, boolean recordOrder) throws IOException {
			super(out, null);
			index = new IndexMap(recordOrder);
			eObjectIDMap = index;
		}

		@Override
		protected EStructuralFeatureData createEStructuralFeatureData(EStructuralFeature.Internal feature) {
			final EStructuralFeatureData data = super.createEStructuralFeatureData(feature);
			if (JavaObjectConverter.applies(data.eDataType, data.kind == FeatureKind.DATA,
				data.kind == FeatureKind.DATA_LIST)) {
				data.dataConverter = JavaObjectConverter.INSTANCE;
			}
			return data;
		}

		/**
		 * Writes an object tree.
		 *
		 * @param value the root of the tree
		 * @throws IOException if writing fails
		 */
		public void writeRoot(InternalEObject value) throws IOException {
			root = value;
			writeCompressedInt(1);
			saveEObject(value, Check.NOTHING);
		}

		/**
		 * @return the objects written, in the order they were numbered, or {@code null} if the order was not recorded
		 */
		public List<EObject> getOrder() {
			return index.getOrder();
		}

		/**
		 * @return the largest number of objects this writer remembered at once
		 */
		public int getPeakRemembered() {
			return index.getPeak();
		}

		@Override
		public void saveEObject(InternalEObject internalEObject, Check check) throws IOException {
			if (check != Check.NOTHING && internalEObject != null && isInTree(internalEObject)) {
				super.saveEObject(internalEObject, Check.NOTHING);
			} else {
				super.saveEObject(internalEObject, check);
			}
		}

		private void writeOperation(AbstractOperation operation) throws IOException {
			current = (InternalEObject) operation;
			index.mark();
			super.saveEObject(current, Check.NOTHING);
			index.forgetSinceMark();
			current = null;
		}

		private boolean isInTree(EObject eObject) {
			return EcoreUtil.isAncestor(root, eObject) || current != null && EcoreUtil.isAncestor(current, eObject);
		}

		@Override
		protected void saveFeatureValue(InternalEObject internalEObject, Object value, int featureID,
			EStructuralFeatureData eStructuralFeatureData) throws IOException {
			if (internalEObject != root || root.eClass() != VersioningPackage.Literals.CHANGE_PACKAGE
				|| featureID != VersioningPackage.CHANGE_PACKAGE__OPERATIONS) {
				super.saveFeatureValue(internalEObject, value, featureID, eStructuralFeatureData);
				return;
			}
			// operations stand alone, as in a change package file; each is forgotten once written, so a receiver can
			// write them to a file as they arrive and forget them too
			final List<AbstractOperation> operations = ((ChangePackage) root).getOperations();
			writeCompressedInt(operations.size());
			for (final AbstractOperation operation : operations) {
				writeOperation(operation);
			}
		}
	}

	/**
	 * The writer's map from objects to their numbers. Objects are told apart by identity, numbers are never reused,
	 * and the objects written since a mark can be forgotten.
	 */
	private static final class IndexMap extends AbstractMap<EObject, Integer> {

		private final Map<EObject, Integer> map = new IdentityHashMap<EObject, Integer>();
		private final List<EObject> order;
		private List<EObject> sinceMark;
		private int next;
		private int peak;

		IndexMap(boolean recordOrder) {
			order = recordOrder ? new ArrayList<EObject>() : null;
		}

		@Override
		public Integer get(Object key) {
			return map.get(key);
		}

		@Override
		public Integer put(EObject key, Integer value) {
			// EMF numbers objects by the size of the map, which counts every object ever written here
			next = value + 1;
			if (order != null) {
				order.add(key);
			}
			if (sinceMark != null) {
				sinceMark.add(key);
			}
			final Integer previous = map.put(key, value);
			peak = Math.max(peak, map.size());
			return previous;
		}

		@Override
		public int size() {
			return next;
		}

		@Override
		public Set<Entry<EObject, Integer>> entrySet() {
			return map.entrySet();
		}

		void mark() {
			sinceMark = new ArrayList<EObject>();
		}

		void forgetSinceMark() {
			for (final EObject eObject : sinceMark) {
				map.remove(eObject);
			}
			sinceMark = null;
		}

		List<EObject> getOrder() {
			return order;
		}

		int getPeak() {
			return peak;
		}
	}

	/**
	 * Reads the values of other data types as EMF writes them, a string from the factory, but decodes a value in
	 * Java-serialization form through {@link SerializationFilter}. EMF uses that form for a data type whose
	 * instance class it cannot convert otherwise. Used on the reading side only; the writing side is EMF's own.
	 */
	static final class FilteringConverter extends BinaryResourceImpl.DataConverter<Object> {

		private final EFactory factory;
		private final EDataType type;

		FilteringConverter(EFactory factory, EDataType type) {
			this.factory = factory;
			this.type = type;
		}

		@Override
		public boolean isTabulated() {
			return false;
		}

		@Override
		public Object read(BinaryResourceImpl.EObjectInputStream in) throws IOException {
			try {
				return SerializationFilter.createFromString(factory, type, in.readSegmentedString());
			} catch (final IllegalArgumentException e) {
				throw new IOException(e.getMessage(), e);
			}
		}

		@Override
		protected void doWrite(BinaryResourceImpl.EObjectOutputStream out, Object value) throws IOException {
			out.writeSegmentedString(factory.convertToString(type, value));
		}
	}

	/**
	 * Encodes the values of {@code EJavaObject} attributes, such as an attribute operation's old and new values.
	 * EMF writes them through Java serialization, which costs a new {@code ObjectInputStream}, about 3 KB, for every
	 * value read. Null, strings, the boxed primitives and dates are written directly after a one-byte tag instead.
	 * Any other value, matched by exact class, is written as before, so every value round-trips.
	 */
	static final class JavaObjectConverter extends BinaryResourceImpl.DataConverter<Object> {

		static final JavaObjectConverter INSTANCE = new JavaObjectConverter();

		private static final int NULL = 0;
		private static final int STRING = 1;
		private static final int INTEGER = 2;
		private static final int LONG = 3;
		private static final int BOOLEAN = 4;
		private static final int DOUBLE = 5;
		private static final int FLOAT = 6;
		private static final int SHORT = 7;
		private static final int BYTE = 8;
		private static final int CHARACTER = 9;
		private static final int DATE = 10;
		private static final int SERIALIZED = 11;

		static boolean applies(EDataType type, boolean single, boolean list) {
			return type == EcorePackage.Literals.EJAVA_OBJECT && (single || list);
		}

		@Override
		public boolean isTabulated() {
			return false;
		}

		@Override
		public Object read(BinaryResourceImpl.EObjectInputStream in) throws IOException {
			final int tag = in.readByte();
			switch (tag) {
			case NULL:
				return null;
			case STRING:
				return in.readSegmentedString();
			case INTEGER:
				return in.readInt();
			case LONG:
				return in.readLong();
			case BOOLEAN:
				return in.readBoolean();
			case DOUBLE:
				return in.readDouble();
			case FLOAT:
				return in.readFloat();
			case SHORT:
				return in.readShort();
			case BYTE:
				return in.readByte();
			case CHARACTER:
				return in.readChar();
			case DATE:
				return new Date(in.readLong());
			case SERIALIZED:
				try {
					return SerializationFilter.createFromString(EcoreFactory.eINSTANCE,
						EcorePackage.Literals.EJAVA_OBJECT, in.readSegmentedString());
				} catch (final IllegalArgumentException e) {
					throw new IOException(e.getMessage(), e);
				}
			default:
				throw new IOException("Invalid value tag " + tag); //$NON-NLS-1$
			}
		}

		@Override
		protected void doWrite(BinaryResourceImpl.EObjectOutputStream out, Object value) throws IOException {
			if (value == null) {
				out.writeByte(NULL);
				return;
			}
			final Class<?> type = value.getClass();
			if (type == String.class) {
				out.writeByte(STRING);
				out.writeSegmentedString((String) value);
			} else if (type == Integer.class) {
				out.writeByte(INTEGER);
				out.writeInt((Integer) value);
			} else if (type == Long.class) {
				out.writeByte(LONG);
				out.writeLong((Long) value);
			} else if (type == Boolean.class) {
				out.writeByte(BOOLEAN);
				out.writeBoolean((Boolean) value);
			} else if (type == Double.class) {
				out.writeByte(DOUBLE);
				out.writeDouble((Double) value);
			} else if (type == Float.class) {
				out.writeByte(FLOAT);
				out.writeFloat((Float) value);
			} else if (type == Short.class) {
				out.writeByte(SHORT);
				out.writeShort((Short) value);
			} else if (type == Byte.class) {
				out.writeByte(BYTE);
				out.writeByte((Byte) value);
			} else if (type == Character.class) {
				out.writeByte(CHARACTER);
				out.writeChar((Character) value);
			} else if (type == Date.class) {
				out.writeByte(DATE);
				out.writeLong(((Date) value).getTime());
			} else {
				out.writeByte(SERIALIZED);
				out.writeSegmentedString(
					EcoreFactory.eINSTANCE.convertToString(EcorePackage.Literals.EJAVA_OBJECT, value));
			}
		}
	}

	/** Thrown where EMF would open an address to go on. */
	private static final class NotLoadedException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		NotLoadedException(String message) {
			super(message);
		}
	}

	/**
	 * EMF opens the address of a package that isn't registered, and of an element that is somewhere else. Both are up to
	 * the sender.
	 */
	private static final class ReceivingResourceSet extends ResourceSetImpl {
		private final boolean trusted;

		ReceivingResourceSet(boolean trusted) {
			this.trusted = trusted;
		}

		@Override
		protected Resource demandCreateResource(URI uri) {
			final String newer = StoredModels.explainNewer(uri.trimFragment().toString());
			if (newer != null) {
				throw new NotLoadedException(newer);
			}
			if (!trusted) {
				throw new NotLoadedException("Not known, and not opened: " + uri); //$NON-NLS-1$
			}
			return super.demandCreateResource(uri);
		}
	}

	/**
	 * A binary resource that keeps the objects it loaded in the order they were read, to match the ids sent after
	 * them.
	 */
	private static final class StreamingResource extends BinaryResourceImpl {

		private final ChangePackageFiles files;
		private List<InternalEObject> loaded;
		private FileBasedChangePackage received;

		StreamingResource(ChangePackageFiles files) {
			super(ModelUtil.VIRTUAL_URI);
			this.files = files;
		}

		@Override
		protected void doLoad(InputStream inputStream, Map<?, ?> options) throws IOException {
			final EObjectInputStream eObjectInputStream = new EObjectInputStream(inputStream, options) {

				private int depth;

				@Override
				protected EStructuralFeatureData getEStructuralFeatureData(EClassData eClassData, int featureID)
					throws IOException {
					final EStructuralFeatureData data = super.getEStructuralFeatureData(eClassData, featureID);
					if (data.dataConverter == null && JavaObjectConverter.applies(data.eDataType,
						data.kind == FeatureKind.DATA, data.kind == FeatureKind.DATA_LIST)) {
						data.dataConverter = JavaObjectConverter.INSTANCE;
					} else if (data.dataConverter == null
						&& (data.kind == FeatureKind.DATA || data.kind == FeatureKind.DATA_LIST)) {
						data.dataConverter = new FilteringConverter(data.eFactory, data.eDataType);
					}
					return data;
				}

				@Override
				public void loadResource(Resource resource) throws IOException {
					super.loadResource(resource);
					loaded = eObjectList;
				}

				@Override
				public InternalEObject loadEObject() throws IOException {
					depth++;
					try {
						return super.loadEObject();
					} finally {
						depth--;
					}
				}

				@Override
				protected void loadFeatureValue(InternalEObject internalEObject,
					EStructuralFeatureData eStructuralFeatureData) throws IOException {
					// only the operations of a change package sent on its own, not one inside another object
					if (files == null || depth != 1
						|| internalEObject.eClass() != VersioningPackage.Literals.CHANGE_PACKAGE
						|| eStructuralFeatureData.featureID != VersioningPackage.CHANGE_PACKAGE__OPERATIONS) {
						super.loadFeatureValue(internalEObject, eStructuralFeatureData);
						return;
					}
					final int size = readCompressedInt();
					if (size < 0 || size > MAX_LIST_SIZE) {
						throw new IOException("Invalid operation count " + size); //$NON-NLS-1$
					}
					if (files.getThreshold() > 0 && size < files.getThreshold()) {
						@SuppressWarnings("unchecked")
						final InternalEList<InternalEObject> operations = (InternalEList<InternalEObject>) (InternalEList<?>) ((ChangePackage) internalEObject)
							.getOperations();
						for (int i = 0; i < size; i++) {
							operations.addUnique(loadEObject());
						}
						return;
					}
					receive(size);
				}

				/*
				 * The sender forgets the objects of each operation once it is written, so nothing later refers back to
				 * them, and the reader can forget them too once the operation is in the file.
				 */
				private void receive(int size) throws IOException {
					received = files.create();
					final OperationFileWriter writer = new OperationFileWriter(received);
					try {
						final BasicEList<?> objects = (BasicEList<?>) eObjectList;
						for (int i = 0; i < size; i++) {
							final int mark = objects.size();
							final InternalEObject operation = loadEObject();
							if (!(operation instanceof AbstractOperation)) {
								throw new IOException("Expected an operation"); //$NON-NLS-1$
							}
							writer.write((AbstractOperation) operation);
							files.written((AbstractOperation) operation, i);
							final Object[] data = objects.data();
							for (int j = mark; j < objects.size(); j++) {
								data[j] = null;
							}
						}
					} finally {
						writer.close();
					}
				}
			};
			eObjectInputStream.loadResource(this);
		}

		FileBasedChangePackage getReceived() {
			return received;
		}

		void deleteReceived() {
			if (received != null) {
				deleteFiles(received);
				received = null;
			}
		}

		List<InternalEObject> getLoadedObjects() {
			return loaded;
		}

		void releaseLoadedObjects() {
			loaded = null;
		}
	}

	/** Writes framed chunks of at most {@link #CHUNK_SIZE} bytes, each preceded by its length. */
	static final class ChunkedOutputStream extends OutputStream {

		private final DataOutputStream out;
		private byte[] buffer = new byte[FIRST_CHUNK_BUFFER];
		private int count;

		ChunkedOutputStream(DataOutputStream out) {
			this.out = out;
		}

		@Override
		public void write(int b) throws IOException {
			if (count == buffer.length) {
				makeRoom();
			}
			buffer[count++] = (byte) b;
		}

		/** Grows the buffer up to a full chunk, then writes the chunk out. */
		private void makeRoom() throws IOException {
			if (buffer.length < CHUNK_SIZE) {
				buffer = java.util.Arrays.copyOf(buffer, Math.min(CHUNK_SIZE, buffer.length * 4));
			} else {
				writeChunk();
			}
		}

		@Override
		public void write(byte[] bytes, int offset, int length) throws IOException {
			int position = offset;
			int remaining = length;
			while (remaining > 0) {
				if (count == buffer.length) {
					makeRoom();
				}
				final int n = Math.min(remaining, buffer.length - count);
				System.arraycopy(bytes, position, buffer, count, n);
				count += n;
				position += n;
				remaining -= n;
			}
		}

		private void writeChunk() throws IOException {
			if (count > 0) {
				out.writeInt(count);
				out.write(buffer, 0, count);
				count = 0;
			}
		}

		/** Writes what is left and the end marker. The underlying stream stays open. */
		void finish() throws IOException {
			writeChunk();
			out.writeInt(0);
		}

		@Override
		public void close() {
			// the frames end with finish(); closing must not close the request or response
		}
	}

	/** Reads the frames written by {@link ChunkedOutputStream} and ends at the end marker. */
	static final class ChunkedInputStream extends InputStream {

		private final DataInputStream in;
		private int remaining;
		private boolean ended;

		ChunkedInputStream(DataInputStream in) {
			this.in = in;
		}

		private boolean nextChunk() throws IOException {
			while (remaining == 0 && !ended) {
				final int length = in.readInt();
				if (length == 0) {
					ended = true;
				} else if (length < 0 || length > CHUNK_SIZE) {
					throw new IOException("Invalid chunk length " + length); //$NON-NLS-1$
				} else {
					remaining = length;
				}
			}
			return !ended;
		}

		@Override
		public int read() throws IOException {
			if (!nextChunk()) {
				return -1;
			}
			remaining--;
			return in.readUnsignedByte();
		}

		@Override
		public int read(byte[] bytes, int offset, int length) throws IOException {
			if (length == 0) {
				return 0;
			}
			if (!nextChunk()) {
				return -1;
			}
			final int n = in.read(bytes, offset, Math.min(length, remaining));
			if (n < 0) {
				throw new EOFException("The stream ended inside a chunk"); //$NON-NLS-1$
			}
			remaining -= n;
			return n;
		}

		/** Skips whatever the reader left unread, up to and including the end marker. */
		void drain() throws IOException {
			while (nextChunk()) {
				final int skipped = in.skipBytes(remaining);
				if (skipped <= 0) {
					throw new EOFException("The stream ended inside a chunk"); //$NON-NLS-1$
				}
				remaining -= skipped;
			}
		}

		@Override
		public void close() {
			// the frames end at the end marker; closing must not close the request or response
		}
	}
}
