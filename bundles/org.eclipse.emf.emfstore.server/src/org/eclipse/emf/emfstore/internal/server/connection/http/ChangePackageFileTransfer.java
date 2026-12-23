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

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat.ChangePackageFiles;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat.ChunkedInputStream;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat.ChunkedOutputStream;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat.ObjectEncoding;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.LogMessage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.XmlTags;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Sends a file based change package as the text of its file, and receives it straight into a file.
 * <p>
 * The text is copied as it is, without reading the operations into memory or writing them again, which makes this
 * the fastest way between two ends that keep change packages in files. The text is XMI, so it also compresses well
 * on slow links. The log message, which the file does not hold, travels before it as an ordinary value.
 * <p>
 * The receiver does not trust the text. EMFStore reads change package files line by line, so besides being
 * well-formed XML without a document type or entities, the text must have the exact layout EMFStore writes: the
 * header lines, then one {@code <operations>} element per operation on lines of their own, each holding exactly one
 * operation. Anything else is refused and leaves no file behind.
 */
final class ChangePackageFileTransfer {

	private static final int BUFFER_SIZE = 1 << 16;
	private static final int MAX_FIRST_LINE = 256;
	private static final String CHANGE_PACKAGE_ELEMENT = "org.eclipse.emf.emfstore.internal.server.model.versioning:ChangePackage"; //$NON-NLS-1$
	private static final String XMI_ELEMENT = "xmi:XMI"; //$NON-NLS-1$
	private static final String OPERATIONS_ELEMENT = "operations"; //$NON-NLS-1$
	private static final String WRAPPER = "w"; //$NON-NLS-1$
	private static final String[] HEADER_LINES = XmlTags.XML_HEADER.split(XmlTags.NEWLINE);

	private ChangePackageFileTransfer() {
	}

	/**
	 * Writes a file based change package: its log message, then the text of its file in frames.
	 *
	 * @param out the stream
	 * @param changePackage the change package
	 * @param encoding the encoding of the log message
	 * @throws IOException if reading the file or writing fails
	 */
	static void write(DataOutputStream out, FileBasedChangePackage changePackage, ObjectEncoding encoding)
		throws IOException {
		final LogMessage logMessage = changePackage.getLogMessage();
		WireFormat.writeValue(out, logMessage == null ? null : ModelUtil.clone(logMessage), encoding);
		final ChunkedOutputStream frames = new ChunkedOutputStream(out);
		final InputStream file = new FileInputStream(changePackage.getTempFilePath());
		try {
			final byte[] buffer = new byte[BUFFER_SIZE];
			int n;
			while ((n = file.read(buffer)) >= 0) {
				frames.write(buffer, 0, n);
			}
		} finally {
			file.close();
		}
		frames.finish();
	}

	/**
	 * Reads a change package written by {@link #write(DataOutputStream, FileBasedChangePackage, ObjectEncoding)}.
	 *
	 * @param in the stream
	 * @param files where the receiver keeps change packages in files, or {@code null} to receive it in memory
	 * @return a {@link FileBasedChangePackage} if the receiver keeps it in a file, otherwise a {@link ChangePackage}
	 * @throws IOException if reading fails or the text is refused
	 */
	static Object read(DataInputStream in, ChangePackageFiles files) throws IOException {
		final Object logMessage = WireFormat.readValue(in, null);
		if (logMessage != null && !(logMessage instanceof LogMessage)) {
			throw new IOException("A change package file must be preceded by its log message"); //$NON-NLS-1$
		}
		final ChunkedInputStream frames = new ChunkedInputStream(in);
		final FileBasedChangePackage target = files != null ? files.create()
			: WireFormat.newTemporaryChangePackage(false);
		boolean kept = false;
		try {
			final int count;
			final OutputStream file = new BufferedOutputStream(new FileOutputStream(target.getTempFilePath()),
				BUFFER_SIZE);
			try {
				count = copyChecked(frames, file);
			} finally {
				file.close();
			}
			target.setLogMessage((LogMessage) logMessage);
			target.save();
			if (files == null || files.getThreshold() > 0 && count < files.getThreshold()) {
				return target.toInMemoryChangePackage();
			}
			kept = true;
			return target;
		} finally {
			if (!kept) {
				WireFormat.deleteFiles(target);
			}
		}
	}

	/*
	 * Copies the text to the file while checking it: its first line by hand, since an XML declaration cannot be
	 * parsed inside the wrapper element the rest is parsed in, then the rest through a parser and a line checker.
	 */
	private static int copyChecked(ChunkedInputStream frames, OutputStream file) throws IOException {
		final byte[] firstLine = readFirstLine(frames);
		if (!Arrays.equals(firstLine, (HEADER_LINES[0] + XmlTags.NEWLINE).getBytes(StandardCharsets.UTF_8))) {
			throw new IOException("A change package file must start with an XML declaration"); //$NON-NLS-1$
		}
		file.write(firstLine);

		final LineChecker lines = new LineChecker();
		final InputStream tee = new InputStream() {
			@Override
			public int read() throws IOException {
				final byte[] one = new byte[1];
				return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
			}

			@Override
			public int read(byte[] bytes, int offset, int length) throws IOException {
				final int n = frames.read(bytes, offset, length);
				if (n > 0) {
					file.write(bytes, offset, n);
					lines.accept(bytes, offset, n);
				}
				return n;
			}
		};
		final StructureChecker structure = new StructureChecker();
		final InputStream wrapped = new SequenceInputStream(
			new SequenceInputStream(bytes("<" + WRAPPER + ">"), tee), //$NON-NLS-1$ //$NON-NLS-2$
			bytes("</" + WRAPPER + ">")); //$NON-NLS-1$ //$NON-NLS-2$
		try {
			newParser().parse(wrapped, structure);
		} catch (final SAXException ex) {
			throw new IOException("The change package file is not well-formed: " + ex.getMessage(), ex); //$NON-NLS-1$
		}
		if (tee.read() >= 0) {
			throw new IOException("The change package file has text after its end"); //$NON-NLS-1$
		}
		lines.finish();
		structure.finish();
		if (lines.starts != structure.operations || lines.ends != structure.operations) {
			throw new IOException("The operations of the change package file are not on lines of their own"); //$NON-NLS-1$
		}
		return structure.operations;
	}

	private static byte[] readFirstLine(InputStream in) throws IOException {
		final ByteArrayOutputStream line = new ByteArrayOutputStream();
		int b;
		while ((b = in.read()) >= 0) {
			line.write(b);
			if (b == '\n' || line.size() > MAX_FIRST_LINE) {
				break;
			}
		}
		return line.toByteArray();
	}

	private static InputStream bytes(String text) {
		return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
	}

	private static SAXParser newParser() throws IOException {
		try {
			final SAXParserFactory factory = SAXParserFactory.newInstance();
			factory.setNamespaceAware(false);
			factory.setValidating(false);
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); //$NON-NLS-1$
			factory.setFeature("http://xml.org/sax/features/external-general-entities", false); //$NON-NLS-1$
			factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false); //$NON-NLS-1$
			factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false); //$NON-NLS-1$
			return factory.newSAXParser();
		} catch (final ParserConfigurationException ex) {
			throw new IOException(ex);
		} catch (final SAXException ex) {
			throw new IOException(ex);
		}
	}

	/*
	 * Checks the elements: the XMI element and the change package at the top, only operations elements in the change
	 * package, and exactly one operation in each.
	 */
	private static final class StructureChecker extends DefaultHandler {

		private int depth;
		private int topElements;
		private boolean inChangePackage;
		private int operationChildren;
		private int operations;

		@Override
		public void startElement(String uri, String localName, String qName, Attributes attributes)
			throws SAXException {
			depth++;
			if (depth == 2) {
				topElements++;
				if (topElements == 1 && !XMI_ELEMENT.equals(qName)
					|| topElements == 2 && !CHANGE_PACKAGE_ELEMENT.equals(qName) || topElements > 2) {
					throw new SAXException("Unexpected element " + qName); //$NON-NLS-1$
				}
				inChangePackage = topElements == 2;
			} else if (depth == 3) {
				if (!inChangePackage || !OPERATIONS_ELEMENT.equals(qName)) {
					throw new SAXException("Unexpected element " + qName); //$NON-NLS-1$
				}
				operations++;
				operationChildren = 0;
			} else if (depth == 4) {
				operationChildren++;
				if (operationChildren > 1) {
					throw new SAXException("More than one operation in an operations element"); //$NON-NLS-1$
				}
			}
		}

		@Override
		public void endElement(String uri, String localName, String qName) throws SAXException {
			if (depth == 3 && operationChildren != 1) {
				throw new SAXException("An operations element without an operation"); //$NON-NLS-1$
			}
			depth--;
		}

		void finish() throws IOException {
			if (topElements != 2) {
				throw new IOException("The change package file has no change package"); //$NON-NLS-1$
			}
		}
	}

	/*
	 * Checks the lines, as EMFStore's line based reader will see them: the header lines exactly, and every line that
	 * mentions an operations tag holding just that one tag.
	 */
	private static final class LineChecker {

		private final ByteArrayOutputStream line = new ByteArrayOutputStream();
		private int index = 1;
		private int starts;
		private int ends;

		void accept(byte[] bytes, int offset, int length) throws IOException {
			int start = offset;
			final int end = offset + length;
			for (int i = offset; i < end; i++) {
				if (bytes[i] == '\n') {
					line.write(bytes, start, i - start);
					checkLine();
					start = i + 1;
				}
			}
			line.write(bytes, start, end - start);
		}

		void finish() throws IOException {
			if (line.size() > 0) {
				checkLine();
			}
			if (index <= HEADER_LINES.length) {
				throw new IOException("The change package file is too short"); //$NON-NLS-1$
			}
		}

		private void checkLine() throws IOException {
			String text = new String(line.toByteArray(), StandardCharsets.UTF_8);
			line.reset();
			if (text.endsWith("\r")) { //$NON-NLS-1$
				text = text.substring(0, text.length() - 1);
			}
			if (text.indexOf('\r') >= 0) {
				throw new IOException("Unexpected carriage return in the change package file"); //$NON-NLS-1$
			}
			final int current = index++;
			if (current < HEADER_LINES.length) {
				expect(text, HEADER_LINES[current]);
				return;
			}
			if (current == HEADER_LINES.length) {
				expect(text, XmlTags.CHANGE_PACKAGE_START);
				return;
			}
			if (text.contains(XmlTags.CHANGE_PACKAGE_START)) {
				throw new IOException("The change package file starts twice"); //$NON-NLS-1$
			}
			final int startTags = occurrences(text, XmlTags.OPERATIONS_START_TAG);
			final int endTags = occurrences(text, XmlTags.OPERATIONS_END_TAG);
			if (startTags + endTags > 1 || startTags == 1 && !text.trim().equals(XmlTags.OPERATIONS_START_TAG)) {
				throw new IOException("An operations tag is not on a line of its own"); //$NON-NLS-1$
			}
			starts += startTags;
			ends += endTags;
		}

		private static void expect(String text, String expected) throws IOException {
			if (!text.equals(expected)) {
				throw new IOException("Unexpected line in the change package file header"); //$NON-NLS-1$
			}
		}

		private static int occurrences(String text, String tag) {
			int count = 0;
			int from = 0;
			while ((from = text.indexOf(tag, from)) >= 0) {
				count++;
				from += tag.length();
			}
			return count;
		}
	}
}
