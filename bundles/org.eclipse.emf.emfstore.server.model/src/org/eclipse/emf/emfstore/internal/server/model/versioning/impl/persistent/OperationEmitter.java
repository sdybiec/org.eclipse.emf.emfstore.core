/*******************************************************************************
 * Copyright (c) 2015 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Edgar Mueller - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EFactory;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EStructuralFeature.Setting;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMLParserPool;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.ecore.xmi.impl.XMILoadImpl;
import org.eclipse.emf.ecore.xmi.impl.XMLHelperImpl;
import org.eclipse.emf.ecore.xmi.impl.XMLLoadImpl;
import org.eclipse.emf.ecore.xmi.impl.XMLParserPoolImpl;
import org.eclipse.emf.ecore.xmi.impl.XMLResourceImpl;
import org.eclipse.emf.emfstore.internal.common.FeatureMapResource;
import org.eclipse.emf.emfstore.internal.common.SerializationFilter;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;

import com.google.common.base.Optional;
import com.google.common.collect.Maps;

/**
 * Reads the {@link AbstractOperation}s of an operation file one at a time, from the start or from the end.
 *
 * <p>
 * An operation is the text between a line containing {@link XmlTags#OPERATIONS_START_TAG} and the next line
 * containing {@link XmlTags#OPERATIONS_END_TAG}, as {@link OperationFileWriter} writes it. Reading from the end
 * reads only the operations it returns, not the whole file, so removing the last operation costs the same whatever
 * the file's size. Earlier versions indexed the whole file first, seeking once per line, and parsed every operation
 * on a new thread through a pipe.
 * </p>
 *
 * @author emueller
 */
public class OperationEmitter implements Closeable {

	private static final URI VIRTUAL_URI = URI.createURI("virtualResource.xmi"); //$NON-NLS-1$
	private static final String LINK_WITHIN = "href=\"" + VIRTUAL_URI + "#"; //$NON-NLS-1$ //$NON-NLS-2$

	/**
	 * Reuses SAX parsers across operations instead of creating one for each. Handlers are not cached: EMF keys that
	 * cache by the load options, which the load itself changes.
	 */
	private static final XMLParserPool PARSER_POOL = new XMLParserPoolImpl(false);

	private final Direction direction;
	private BufferedReader forward;
	private ReverseLineReader backward;
	private long offset = -1;
	private boolean closed;
	/** One set of load options for this emitter, so that its name-to-feature cache serves all its operations. */
	private final Map<Object, Object> loadOptions;

	/**
	 * Constructor.
	 *
	 * @param direction which end of the file to start reading from
	 * @param file the operation file
	 */
	public OperationEmitter(Direction direction, File file) {
		this.direction = direction;
		loadOptions = ModelUtil.getResourceLoadOptions();
		loadOptions.put(XMLResource.OPTION_USE_PARSER_POOL, PARSER_POOL);
		try {
			if (direction == Direction.Forward) {
				forward = new BufferedReader(
					new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8), 1 << 16);
			} else {
				backward = new ReverseLineReader(file);
			}
		} catch (final IOException ex) {
			// as before: a file that cannot be opened has no operations
			ModelUtil.logException(ex);
			closed = true;
		}
	}

	/**
	 * Reads the next operation.
	 *
	 * @return the operation, or absent at the end of the file or once closed
	 * @throws IOException if reading or parsing fails
	 */
	public Optional<AbstractOperation> tryEmit() throws IOException {
		if (closed) {
			return Optional.absent();
		}
		final List<String> lines = direction == Direction.Forward ? readForward() : readBackward();
		if (lines == null) {
			return Optional.absent();
		}
		final EObject object = parse(lines, loadOptions);
		if (object instanceof AbstractOperation) {
			return Optional.of((AbstractOperation) object);
		}
		// stopping here as if the file had ended would silently drop this operation and all after it
		throw new IOException("The operation file contains something that is not an operation: " + object); //$NON-NLS-1$
	}

	private List<String> readForward() throws IOException {
		String line;
		do {
			line = forward.readLine();
			if (line == null) {
				return null;
			}
		} while (!line.contains(XmlTags.OPERATIONS_START_TAG));
		final List<String> lines = new ArrayList<String>();
		while ((line = forward.readLine()) != null && !line.contains(XmlTags.OPERATIONS_END_TAG)) {
			lines.add(line);
		}
		return line == null ? null : lines;
	}

	private List<String> readBackward() throws IOException {
		String line;
		do {
			line = backward.readLine();
			if (line == null) {
				return null;
			}
			if (line.contains(XmlTags.CHANGE_PACKAGE_START)) {
				// no operation left: the remaining content ends after this line
				offset = backward.lineEnd() + 1;
				return null;
			}
		} while (!line.contains(XmlTags.OPERATIONS_END_TAG));
		final List<String> lines = new ArrayList<String>();
		while ((line = backward.readLine()) != null && !line.contains(XmlTags.OPERATIONS_START_TAG)) {
			lines.add(line);
		}
		if (line == null) {
			return null;
		}
		offset = backward.lineStart();
		Collections.reverse(lines);
		return lines;
	}

	private static EObject parse(List<String> lines, Map<Object, Object> options) throws IOException {
		final StringBuilder text = new StringBuilder();
		for (final String line : lines) {
			// keep the line breaks: joining lines without them could glue two attributes together
			text.append(line).append('\n');
		}
		final ResourceSet resourceSet = new ResourceSetImpl();
		final Resource resource = resourceSet.createResource(VIRTUAL_URI);
		((XMLResourceImpl) resource).setIntrinsicIDToEObjectMap(Maps.<String, EObject> newLinkedHashMap());
		// the XMI reader also reads links, which entries of feature maps are written as
		final XMLLoadImpl load = new XMILoadImpl(new XMLHelperImpl() {
			@Override
			public void setValue(EObject object, EStructuralFeature feature, Object value, int position) {
				if (!FeatureMapResource.addEntry(object, feature, value)) {
					super.setValue(object, feature, value, position);
				}
			}

			@Override
			protected Object createFromString(EFactory eFactory, EDataType eDataType, String value) {
				// operations can come from other clients: decode Java-serialized values through the filter
				if (SerializationFilter.isSerialized(eDataType, value)) {
					return SerializationFilter.createFromString(eFactory, eDataType, value);
				}
				return super.createFromString(eFactory, eDataType, value);
			}
		});
		load.load((XMLResource) resource,
			new ByteArrayInputStream(text.toString().getBytes(StandardCharsets.UTF_8)), options);
		if (resource.getContents().isEmpty()) {
			return null;
		}
		if (text.indexOf(LINK_WITHIN) != -1) {
			resolveLinksWithin(resource);
		}
		// an operation that stays in this resource would be stored as a link to it, wherever it is added
		return resource.getContents().remove(0);
	}

	/* EMF resolves links in feature maps when they are first used, which needs the resource */
	private static void resolveLinksWithin(Resource resource) {
		for (final Entry<EObject, Collection<Setting>> proxy : EcoreUtil.ProxyCrossReferencer.find(resource)
			.entrySet()) {
			if (VIRTUAL_URI.equals(((InternalEObject) proxy.getKey()).eProxyURI().trimFragment())) {
				for (final Setting setting : proxy.getValue()) {
					// iterating resolves
					new ArrayList<EObject>(setting.getEObject().eCrossReferences());
				}
			}
		}
	}

	/**
	 * When reading from the end: the byte offset where the operations read so far begin, which is where the file's
	 * remaining content ends. Once no operation is left, the offset just after the change package's start line.
	 *
	 * @return the offset
	 * @throws IllegalStateException if nothing was read from the end yet
	 */
	public long getOffset() {
		if (offset < 0) {
			throw new IllegalStateException("No operation was read from the end"); //$NON-NLS-1$
		}
		return offset;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see java.io.Closeable#close()
	 */
	public void close() {
		closed = true;
		try {
			if (forward != null) {
				forward.close();
			}
			if (backward != null) {
				backward.close();
			}
		} catch (final IOException ex) {
			ModelUtil.logException(ex);
		}
	}

	/**
	 * Reads a file's lines from the last to the first, in blocks, knowing where each line starts. Lines end with
	 * {@code \n}; a {@code \r} before it is dropped.
	 */
	static final class ReverseLineReader implements Closeable {

		private static final int BLOCK = 1 << 16;

		private final RandomAccessFile file;
		private final byte[] block = new byte[BLOCK];
		private long blockStart;
		private int blockLength;
		/** End of the part of the file not yet returned, exclusive. */
		private long position;
		private long lineStart;
		private long lineEnd;

		ReverseLineReader(File path) throws IOException {
			file = new RandomAccessFile(path, "r"); //$NON-NLS-1$
			position = file.length();
			blockStart = position;
		}

		private byte byteAt(long at) throws IOException {
			if (at < blockStart || at >= blockStart + blockLength) {
				blockStart = Math.max(0, at + 1 - BLOCK);
				blockLength = (int) (at + 1 - blockStart);
				file.seek(blockStart);
				file.readFully(block, 0, blockLength);
			}
			return block[(int) (at - blockStart)];
		}

		/**
		 * Reads the line before the ones read so far.
		 *
		 * @return the line, or {@code null} at the start of the file
		 * @throws IOException if reading fails
		 */
		String readLine() throws IOException {
			if (position <= 0) {
				return null;
			}
			long end = position;
			if (byteAt(end - 1) == '\n') {
				end--;
			}
			long start = end;
			while (start > 0 && byteAt(start - 1) != '\n') {
				start--;
			}
			lineStart = start;
			lineEnd = end;
			position = start;
			long contentEnd = end;
			if (contentEnd > start && byteAt(contentEnd - 1) == '\r') {
				contentEnd--;
			}
			final byte[] bytes = new byte[(int) (contentEnd - start)];
			if (start >= blockStart && contentEnd <= blockStart + blockLength) {
				System.arraycopy(block, (int) (start - blockStart), bytes, 0, bytes.length);
			} else {
				file.seek(start);
				file.readFully(bytes);
			}
			return new String(bytes, StandardCharsets.UTF_8);
		}

		/**
		 * @return the byte offset where the last line read starts
		 */
		long lineStart() {
			return lineStart;
		}

		/**
		 * @return the byte offset of the line break after the last line read, or the file's length if it has none
		 */
		long lineEnd() {
			return lineEnd;
		}

		/**
		 * {@inheritDoc}
		 *
		 * @see java.io.Closeable#close()
		 */
		public void close() throws IOException {
			file.close();
		}
	}
}
