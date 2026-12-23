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
package org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.xmi.XMLHelper;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.ecore.xmi.impl.XMLHelperImpl;
import org.eclipse.emf.ecore.xmi.impl.XMLSaveImpl;
import org.eclipse.emf.ecore.xml.type.XMLTypePackage;
import org.eclipse.emf.emfstore.internal.common.FeatureMapResource;
import org.eclipse.emf.emfstore.internal.common.ResourceFactoryRegistry;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;

/**
 * Writes the operation file of a {@link FileBasedChangePackage} in one pass, keeping the file open, instead of
 * reopening it for every operation as {@link FileBasedChangePackage#add(AbstractOperation)} does. The file has exactly
 * the format {@code add} produces. The change package's previous operations are replaced.
 * <p>
 * Operations are written into the change package's working (temporary) file; call
 * {@link FileBasedChangePackage#save()} after {@link #close()} to make them its saved state.
 */
public final class OperationFileWriter implements Closeable {

	private static final URI VIRTUAL_URI = URI.createURI("virtualResource.xmi"); //$NON-NLS-1$
	private static final Map<Object, Object> SAVE_OPTIONS = saveOptions();

	private final OutputStream out;
	private int count;
	private boolean closed;

	/**
	 * Starts a new operation file for a change package.
	 *
	 * @param changePackage the change package whose operations are to be written
	 * @throws IOException if the file cannot be created
	 */
	public OperationFileWriter(FileBasedChangePackage changePackage) throws IOException {
		out = new BufferedOutputStream(new FileOutputStream(changePackage.getTempFilePath()), 1 << 16);
		try {
			out.write(bytes(XmlTags.XML_HEADER + XmlTags.CHANGE_PACKAGE_START_WITH_NEWLINE));
		} catch (final IOException ex) {
			out.close();
			throw ex;
		}
	}

	/**
	 * Appends an operation. The operation is moved into a resource of its own while it is written.
	 *
	 * @param operation the operation
	 * @throws IOException if writing fails
	 */
	public void write(AbstractOperation operation) throws IOException {
		writeOperation(out, operation);
		count++;
	}

	/**
	 * @return the number of operations written so far
	 */
	public int getCount() {
		return count;
	}

	/**
	 * Ends the file.
	 *
	 * @throws IOException if writing fails
	 */
	public void close() throws IOException {
		if (closed) {
			return;
		}
		closed = true;
		try {
			out.write(bytes(XmlTags.CHANGE_PACKAGE_END));
		} finally {
			out.close();
		}
	}

	/**
	 * Writes one operation in the operation file format, wrapped in its {@code operations} element.
	 *
	 * @param out the stream, which stays open
	 * @param operation the operation; it is moved into a resource of its own
	 * @throws IOException if writing fails
	 */
	public static void writeOperation(OutputStream out, AbstractOperation operation) throws IOException {
		final ResourceSet resourceSet = new ResourceSetImpl();
		resourceSet.setResourceFactoryRegistry(new ResourceFactoryRegistry());
		final Resource resource = resourceSet.createResource(VIRTUAL_URI);
		resource.getContents().add(operation);

		out.write(bytes(XmlTags.OPERATIONS_START_TAG + XmlTags.NEWLINE));
		final XMLSaveImpl save = new Save(new XMLHelperImpl((XMLResource) resource));
		save.save((XMLResource) resource, new FilterOutputStream(out) {
			@Override
			public void write(byte[] bytes, int offset, int length) throws IOException {
				out.write(bytes, offset, length);
			}

			@Override
			public void close() throws IOException {
				// the operation file stays open
				flush();
			}
		}, SAVE_OPTIONS);
		out.write(bytes(XmlTags.OPERATIONS_END_TAG + XmlTags.NEWLINE));
	}

	private static Map<Object, Object> saveOptions() {
		final Map<Object, Object> options = new LinkedHashMap<Object, Object>();
		options.put(XMLResource.OPTION_DECLARE_XML, Boolean.FALSE);
		options.put(XMLResource.OPTION_RECORD_ANY_TYPE_NAMESPACE_DECLARATIONS, Boolean.TRUE);
		return Collections.unmodifiableMap(options);
	}

	private static byte[] bytes(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	/** Writes feature maps as {@link FeatureMapResource} does, in the format of this file, which is not XMI. */
	private static final class Save extends XMLSaveImpl {

		Save(XMLHelper helper) {
			super(helper);
		}

		@Override
		protected boolean saveElementFeatureMap(EObject owner, EStructuralFeature map) {
			final FeatureMap entries = (FeatureMap) helper.getValue(owner, map);
			for (final FeatureMap.Entry entry : entries) {
				final EStructuralFeature feature = entry.getEStructuralFeature();
				if (FeatureMapResource.isText(owner, entry)) {
					doc.saveDataValueElement(helper.getQName(map),
						getDatatypeValue(FeatureMapResource.toText(owner, entry),
							XMLTypePackage.Literals.XML_TYPE_DOCUMENT_ROOT__CDATA, false));
				} else if (entry.getValue() == null) {
					saveNil(owner, feature);
				} else if (!(feature instanceof EReference)) {
					saveElement(owner, entry.getValue(), feature);
				} else if (((EReference) feature).isContainment()) {
					saveElement((InternalEObject) entry.getValue(), feature);
				} else {
					saveHref((EObject) entry.getValue(), feature);
				}
			}
			return !entries.isEmpty();
		}
	}
}
