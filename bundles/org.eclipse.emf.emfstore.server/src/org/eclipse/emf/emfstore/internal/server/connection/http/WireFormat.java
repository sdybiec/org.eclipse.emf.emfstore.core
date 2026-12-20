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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.impl.BinaryResourceImpl;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileChunk;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileTransferInformation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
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

	/** First byte of a response that carries a result. */
	public static final byte RESULT = 0;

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

	private static final int MAX_LIST_SIZE = 10000000;
	private static final int DIRECT_READ_LIMIT = 1 << 20;
	private static final int BUFFER_SIZE = 1 << 16;

	private WireFormat() {
	}

	/**
	 * Writes a value.
	 *
	 * @param out the stream
	 * @param value the value
	 * @throws IOException if writing fails or the value has a type the transport does not carry
	 */
	public static void writeValue(DataOutputStream out, Object value) throws IOException {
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
				writeValue(out, item);
			}
		} else if (value instanceof Object[]) {
			final Object[] array = (Object[]) value;
			out.writeByte(LIST);
			out.writeInt(array.length);
			for (final Object item : array) {
				writeValue(out, item);
			}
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
				list.add(readValue(in));
			}
			return list;
		case EOBJECT:
			return readEObject(in);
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
	 * constructor that takes the message. Any other class name gives a plain {@link ESException}.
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
					try {
						final java.lang.reflect.Constructor<?> constructor = type.getConstructor(String.class);
						// a subclass without a message constructor becomes its nearest superclass that has one
						final String text = type.getName().equals(className) ? message : className + ": " + message; //$NON-NLS-1$
						return (ESException) constructor.newInstance(text);
					} catch (final NoSuchMethodException ex) {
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

	private static void writeEObject(DataOutputStream out, EObject value) throws IOException {
		EObject eObject = value;
		if (eObject instanceof FileBasedChangePackage) {
			final ChangePackage changePackage = ((FileBasedChangePackage) eObject).toInMemoryChangePackage();
			eObject = changePackage;
		}
		final Resource resource = new IdentityBinaryResource();
		new ResourceSetImpl().getResources().add(resource);
		final EObject copy = ModelUtil.clone(eObject);
		resource.getContents().add(copy);

		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		resource.save(bytes, null);
		writeBytes(out, bytes.toByteArray());

		if (eObject instanceof IdEObjectCollection) {
			// a copy gets new ids, so take them from the original, walking both trees in step
			final IdEObjectCollection collection = (IdEObjectCollection) eObject;
			final List<String> ids = new ArrayList<String>();
			final TreeIterator<EObject> originals = EcoreUtil.getAllContents(eObject, false);
			final TreeIterator<EObject> copies = EcoreUtil.getAllContents(copy, false);
			while (originals.hasNext()) {
				if (!copies.hasNext()) {
					throw new IOException("The copy of the collection has fewer objects than the original"); //$NON-NLS-1$
				}
				copies.next();
				final ModelElementId id = collection.getModelElementId(originals.next());
				ids.add(id == null ? null : id.getId());
			}
			out.writeInt(ids.size());
			for (final String id : ids) {
				writeString(out, id);
			}
		} else {
			out.writeInt(-1);
		}
		resource.getContents().clear();
	}

	private static EObject readEObject(DataInputStream in) throws IOException {
		final byte[] bytes = readBytes(in);
		if (bytes == null) {
			throw new IOException("Missing object data"); //$NON-NLS-1$
		}
		final Resource resource = new BinaryResourceImpl(ModelUtil.VIRTUAL_URI);
		new ResourceSetImpl().getResources().add(resource);
		resource.load(new ByteArrayInputStream(bytes), null);
		if (resource.getContents().size() != 1) {
			throw new IOException("Expected exactly one object"); //$NON-NLS-1$
		}
		final EObject result = resource.getContents().get(0);

		final int idCount = in.readInt();
		if (idCount >= 0) {
			if (!(result instanceof IdEObjectCollection)) {
				throw new IOException("Ids sent for an object that is not a collection"); //$NON-NLS-1$
			}
			final Map<EObject, String> sentIds = new IdentityHashMap<EObject, String>();
			final Iterator<EObject> contents = EcoreUtil.getAllContents(result, false);
			for (int i = 0; i < idCount; i++) {
				final String id = readString(in);
				if (!contents.hasNext()) {
					throw new IOException("More ids than objects"); //$NON-NLS-1$
				}
				final EObject element = contents.next();
				if (id != null) {
					sentIds.put(element, id);
				}
			}
			initIds((IdEObjectCollection) result, sentIds);
		}
		if (result instanceof FileBasedChangePackage) {
			throw new IOException("File based change packages must be sent in fragments"); //$NON-NLS-1$
		}
		EcoreUtil.resolveAll(result);
		resource.getContents().remove(result);
		return result;
	}

	private static void initIds(IdEObjectCollection collection, Map<EObject, String> sentIds) {
		final Map<EObject, String> eObjectToIdMap = new LinkedHashMap<EObject, String>();
		final Map<String, EObject> idToEObjectMap = new HashMap<String, EObject>();
		for (final EObject modelElement : collection.getAllModelElements()) {
			String id = sentIds.get(modelElement);
			if (id == null) {
				// same as the XML-RPC transport: elements without an id get a new one
				id = ModelFactory.eINSTANCE.createModelElementId().getId();
			}
			eObjectToIdMap.put(modelElement, id);
			idToEObjectMap.put(id, modelElement);
		}
		collection.initMapping(eObjectToIdMap, idToEObjectMap);
	}

	/**
	 * A binary resource whose writer tells objects apart by identity. EMF's writer keeps the objects it has
	 * written in a hash map, and some EMFStore classes, such as model element ids, are equal when their content
	 * is. Two equal ids in one change package would otherwise be written as one object, and one of them lost.
	 */
	private static final class IdentityBinaryResource extends BinaryResourceImpl {

		IdentityBinaryResource() {
			super(ModelUtil.VIRTUAL_URI);
		}

		@Override
		protected void doSave(java.io.OutputStream outputStream, Map<?, ?> options) throws IOException {
			final EObjectOutputStream eObjectOutputStream = new EObjectOutputStream(outputStream, options) {
				{
					eObjectIDMap = new IdentityHashMap<EObject, Integer>();
				}
			};
			eObjectOutputStream.saveResource(this);
			eObjectOutputStream.flush();
		}
	}
}
