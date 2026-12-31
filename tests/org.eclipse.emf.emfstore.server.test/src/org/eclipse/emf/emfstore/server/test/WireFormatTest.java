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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.common.util.WrappedException;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.PackageNotFoundException;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat.ObjectEncoding;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat.StreamingWriter;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat;
import org.eclipse.emf.emfstore.internal.server.exceptions.AccessControlException;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileChunk;
import org.eclipse.emf.emfstore.internal.server.filetransfer.FileTransferInformation;
import org.eclipse.emf.emfstore.internal.server.model.FileIdentifier;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.LogMessage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AttributeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiAttributeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized.Parameters;
import org.junit.runners.Parameterized;

/**
 * Tests the value encoding of the HTTP transport, with model objects in each encoding.
 */
@RunWith(Parameterized.class)
public class WireFormatTest {

	private final ObjectEncoding encoding;

	/**
	 * @param encoding how model objects are encoded
	 */
	public WireFormatTest(ObjectEncoding encoding) {
		this.encoding = encoding;
	}

	/**
	 * @return the encodings
	 */
	@Parameters(name = "{0}")
	public static Collection<Object[]> encodings() {
		final List<Object[]> encodings = new ArrayList<Object[]>();
		for (final ObjectEncoding encoding : ObjectEncoding.values()) {
			encodings.add(new Object[] { encoding });
		}
		return encodings;
	}

	private Object roundTrip(Object value) throws IOException {
		return roundTrip(value, null);
	}

	private Object roundTrip(Object value, WireFormat.ChangePackageFiles files) throws IOException {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		final DataOutputStream out = new DataOutputStream(bytes);
		WireFormat.writeValue(out, value, encoding);
		out.close();
		final DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
		final Object result = WireFormat.readValue(in, files);
		assertEquals("all bytes read", -1, in.read()); //$NON-NLS-1$
		return result;
	}

	@Test
	public void scalarsAndLists() throws IOException {
		assertNull(roundTrip(null));
		assertEquals("", roundTrip("")); //$NON-NLS-1$ //$NON-NLS-2$
		final StringBuilder longText = new StringBuilder();
		for (int i = 0; i < 70000; i++) {
			longText.append('\u00fc');
		}
		assertEquals(longText.toString(), roundTrip(longText.toString()));
		assertEquals(42, roundTrip(42));
		assertEquals(-7L, roundTrip(-7L));
		assertEquals(Boolean.TRUE, roundTrip(true));
		assertArrayEquals(new byte[] { 1, 2, 3 }, (byte[]) roundTrip(new byte[] { 1, 2, 3 }));
		final List<Object> list = new ArrayList<Object>(Arrays.asList("a", null, 3, Arrays.asList(4L, false))); //$NON-NLS-1$
		assertEquals(list, roundTrip(list));
		assertEquals(Arrays.asList("x", "y"), roundTrip(new Object[] { "x", "y" })); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
	}

	@Test
	public void unknownTypeIsRefused() {
		try {
			roundTrip(new java.util.Date());
			fail();
		} catch (final IOException expected) {
			// expected
		}
	}

	/**
	 * Attribute values are written by type on the binary wire, and anything else through Java serialization as
	 * before; either way each value must come back equal and of the same class.
	 */
	@Test
	public void attributeValuesOfOtherClassesAreRefused() throws IOException {
		final ChangePackage changePackage = VersioningFactory.eINSTANCE.createChangePackage();
		final AttributeOperation operation = OperationsFactory.eINSTANCE.createAttributeOperation();
		operation.setFeatureName("name"); //$NON-NLS-1$
		operation.setNewValue(new java.util.HashMap<Object, Object>());
		changePackage.getOperations().add(operation);
		try {
			roundTrip(changePackage);
			fail("Received a HashMap"); //$NON-NLS-1$
		} catch (final IOException expected) {
			SerializationFilterTest.assertRefusedByFilter(expected);
		}
	}

	@Test
	public void attributeValuesKeepTheirTypes() throws IOException {
		final Object[] values = { null, "text", "", "\u00e9\u4e2d\ud83d\ude00", 42, Integer.MIN_VALUE, 42L, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			Long.MAX_VALUE, true, false, 1.5d, Double.NaN, -0.0d, 1.5f, (short) -7, (byte) 3, 'x', '\u4e2d',
			new Date(123456789L), new BigDecimal("1.25"), new Timestamp(987654321L), TimeUnit.SECONDS }; //$NON-NLS-1$
		final ChangePackage changePackage = VersioningFactory.eINSTANCE.createChangePackage();
		for (final Object value : values) {
			final AttributeOperation operation = OperationsFactory.eINSTANCE.createAttributeOperation();
			operation.setFeatureName("name"); //$NON-NLS-1$
			operation.setOldValue(value);
			operation.setNewValue(value);
			changePackage.getOperations().add(operation);
		}
		final MultiAttributeOperation multi = OperationsFactory.eINSTANCE.createMultiAttributeOperation();
		multi.setFeatureName("strings"); //$NON-NLS-1$
		for (final Object value : values) {
			if (value != null) {
				multi.getReferencedValues().add(value);
			}
		}
		changePackage.getOperations().add(multi);

		final ChangePackage copy = (ChangePackage) roundTrip(changePackage);
		for (int i = 0; i < values.length; i++) {
			final AttributeOperation operation = (AttributeOperation) copy.getOperations().get(i);
			assertSameValue(values[i], operation.getOldValue());
			assertSameValue(values[i], operation.getNewValue());
		}
		final MultiAttributeOperation multiCopy = (MultiAttributeOperation) copy.getOperations().get(values.length);
		assertEquals(multi.getReferencedValues().size(), multiCopy.getReferencedValues().size());
		for (int i = 0; i < multi.getReferencedValues().size(); i++) {
			assertSameValue(multi.getReferencedValues().get(i), multiCopy.getReferencedValues().get(i));
		}
	}

	private static void assertSameValue(Object expected, Object actual) {
		assertEquals(expected, actual);
		if (expected != null) {
			assertSame(expected.getClass(), actual.getClass());
		}
	}

	@Test
	public void eObject() throws IOException {
		final LogMessage message = VersioningFactory.eINSTANCE.createLogMessage();
		message.setMessage("hello"); //$NON-NLS-1$
		message.setAuthor("alice"); //$NON-NLS-1$
		final LogMessage copy = (LogMessage) roundTrip(message);
		assertTrue(EcoreUtil.equals(message, copy));
		assertNull("not left in a resource", copy.eResource()); //$NON-NLS-1$
	}

	@Test
	public void longChainsOfReferencesDoNotOverflowTheStack() throws Exception {
		// each element references the next, so the binary format meets every element through a reference before
		// containment reaches it, and nests one level deeper for each
		final int count = 50000;
		final Project project = org.eclipse.emf.emfstore.internal.common.model.ModelFactory.eINSTANCE.createProject();
		final List<TestElement> elements = new ArrayList<TestElement>(count);
		for (int i = 0; i < count; i++) {
			elements.add(Create.testElement("e" + i)); //$NON-NLS-1$
		}
		for (int i = 0; i < count - 1; i++) {
			elements.get(i).setReference(elements.get(i + 1));
		}
		project.getModelElements().addAll(elements);
		project.initMapping();

		final Project copy = (Project) roundTrip(project);

		assertEquals(count, copy.getModelElements().size());
		TestElement element = (TestElement) copy.getModelElements().get(0);
		for (int i = 0; i < count; i++) {
			assertEquals("e" + i, element.getName()); //$NON-NLS-1$
			element = element.getReference();
		}
		assertNull(element);
	}

	@Test
	public void projectKeepsIdsAndChecksum() throws Exception {
		final ESLocalProject localProject = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("wire"); //$NON-NLS-1$
		try {
			final TestElement a = Create.testElement("a"); //$NON-NLS-1$
			final TestElement b = Create.testElement("b"); //$NON-NLS-1$
			final TestElement child = Create.testElement("child"); //$NON-NLS-1$
			RunESCommand.run(new Callable<Void>() {
				public Void call() throws Exception {
					localProject.getModelElements().add(a);
					localProject.getModelElements().add(b);
					a.getContainedElements().add(child);
					a.getReferences().add(b);
					b.getStrings().add("s"); //$NON-NLS-1$
					return null;
				}
			});
			final Project project = ((ESLocalProjectImpl) localProject).toInternalAPI().getProject();
			final Resource resource = project.eResource();
			final String checksum = Long.toString(ModelUtil.computeChecksum(project));

			final Project copy = (Project) roundTrip(project);

			// sending must leave the original alone
			assertSame(resource, project.eResource());
			assertSame(a, project.getModelElement(project.getModelElementId(a)));
			assertEquals(checksum, Long.toString(ModelUtil.computeChecksum(project)));

			for (final EObject element : Arrays.<EObject> asList(a, b, child)) {
				final ModelElementId id = project.getModelElementId(element);
				assertNotNull(id);
				final EObject copied = copy.getModelElement(id);
				assertNotNull("element with id " + id.getId(), copied); //$NON-NLS-1$
				assertEquals(((TestElement) element).getName(), ((TestElement) copied).getName());
			}
			assertEquals(ModelUtil.computeChecksum(project), ModelUtil.computeChecksum(copy));
			assertSame(copy.getModelElement(project.getModelElementId(b)),
				((TestElement) copy.getModelElement(project.getModelElementId(a))).getReferences().get(0));
		} finally {
			localProject.delete(new NullProgressMonitor());
		}
	}

	@Test
	public void equalIdsInOneChangePackageStayDistinct() throws IOException {
		// model element ids are equal when their id strings are, and a create operation holds two of them
		final TestElement element = Create.testElement("foo"); //$NON-NLS-1$
		final ModelElementId id = org.eclipse.emf.emfstore.internal.common.model.ModelFactory.eINSTANCE
			.createModelElementId();
		final CreateDeleteOperation operation = OperationsFactory.eINSTANCE.createCreateDeleteOperation();
		operation.setModelElementId(id);
		operation.setModelElement(element);
		operation.getEObjectToIdMap().put(element, ModelUtil.clone(id));
		final ChangePackage changePackage = VersioningFactory.eINSTANCE.createChangePackage();
		changePackage.getOperations().add(operation);

		final ChangePackage copy = (ChangePackage) roundTrip(changePackage);

		final CreateDeleteOperation copiedOperation = (CreateDeleteOperation) copy.getOperations().get(0);
		assertNotNull(copiedOperation.getModelElementId());
		assertEquals(id.getId(), copiedOperation.getModelElementId().getId());
		assertEquals(id.getId(), copiedOperation.getEObjectToIdMap().get(copiedOperation.getModelElement()).getId());
	}

	@Test
	public void changePackageWriterForgetsOperations() throws Exception {
		// the writer forgets each operation once written, so what it holds does not grow with the size
		final StreamingWriter writer = new StreamingWriter(new ByteArrayOutputStream(), false);
		writer.writeRoot((org.eclipse.emf.ecore.InternalEObject) changePackage(500));
		writer.flush();
		assertTrue("remembered at most " + writer.getPeakRemembered(), writer.getPeakRemembered() < 10); //$NON-NLS-1$
	}

	private static FileBasedChangePackage fileBased(int count) throws IOException {
		final FileBasedChangePackage changePackage = WireFormat.newTemporaryChangePackage(true);
		final ChangePackage source = changePackage(count);
		for (final AbstractOperation operation : source.getOperations()) {
			changePackage.add(ModelUtil.clone(operation));
		}
		changePackage.setLogMessage(ModelUtil.clone(source.getLogMessage()));
		return changePackage;
	}

	private static String text(String path) throws IOException {
		return new String(java.nio.file.Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
	}

	private static void assertOperations(int count, AbstractChangePackage changePackage) {
		assertEquals("many changes", changePackage.getLogMessage().getMessage()); //$NON-NLS-1$
		assertEquals(count, changePackage.size());
		int i = 0;
		final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				assertEquals("value " + i++, ((AttributeOperation) operation).getNewValue()); //$NON-NLS-1$
			}
		} finally {
			operations.close();
		}
		assertEquals(count, i);
	}

	@Test
	public void fileBasedChangePackageIsSentAsItsFile() throws Exception {
		final FileBasedChangePackage original = fileBased(500);
		final Files files = new Files(0);
		try {
			final Object received = roundTrip(original, files);

			assertTrue(received instanceof FileBasedChangePackage);
			final FileBasedChangePackage copy = (FileBasedChangePackage) received;
			assertOperations(500, copy);
			assertEquals(text(original.getTempFilePath()), text(copy.getFilePath()));
			assertEquals(text(original.getTempFilePath()), text(copy.getTempFilePath()));
		} finally {
			files.delete();
			WireFormat.deleteFiles(original);
		}
	}

	@Test
	public void fileBasedChangePackageIsReadIntoMemory() throws Exception {
		final FileBasedChangePackage original = fileBased(500);
		try {
			final Object received = roundTrip(original);

			assertTrue(received instanceof ChangePackage);
			assertOperations(500, (ChangePackage) received);
		} finally {
			WireFormat.deleteFiles(original);
		}
	}

	@Test
	public void smallFileBasedChangePackageStaysInMemory() throws Exception {
		final FileBasedChangePackage original = fileBased(50);
		final Files files = new Files(51);
		try {
			final Object received = roundTrip(original, files);

			assertTrue(received instanceof ChangePackage);
			assertOperations(50, (ChangePackage) received);
			assertNoFilesLeft(files);
		} finally {
			files.delete();
			WireFormat.deleteFiles(original);
		}
	}

	@Test
	public void emptyFileBasedChangePackageIsSent() throws Exception {
		final FileBasedChangePackage original = fileBased(0);
		final Files files = new Files(0);
		try {
			final Object received = roundTrip(original, files);

			assertTrue(received instanceof FileBasedChangePackage);
			assertOperations(0, (FileBasedChangePackage) received);
		} finally {
			files.delete();
			WireFormat.deleteFiles(original);
		}
	}

	private static void assertNoFilesLeft(Files files) {
		for (final FileBasedChangePackage changePackage : files.created) {
			assertTrue(!new File(changePackage.getFilePath()).exists());
			assertTrue(!new File(changePackage.getTempFilePath()).exists());
		}
	}

	/*
	 * Sends a change package whose file was changed to the given text, and expects the receiver to refuse it.
	 */
	private void assertRefused(String reason, String text) throws Exception {
		final FileBasedChangePackage original = fileBased(0);
		final Files files = new Files(0);
		try {
			java.nio.file.Files.write(Paths.get(original.getTempFilePath()), text.getBytes(StandardCharsets.UTF_8));
			final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			final DataOutputStream out = new DataOutputStream(bytes);
			WireFormat.writeValue(out, original, encoding);
			out.close();
			try {
				WireFormat.readValue(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), files);
				fail(reason + " was accepted"); //$NON-NLS-1$
			} catch (final IOException expected) {
				// refused
			}
			assertNoFilesLeft(files);
		} finally {
			files.delete();
			WireFormat.deleteFiles(original);
		}
	}

	@Test
	public void forgedChangePackageFilesAreRefused() throws Exception {
		final FileBasedChangePackage good = fileBased(2);
		final String text;
		try {
			text = text(good.getTempFilePath());
		} finally {
			WireFormat.deleteFiles(good);
		}
		final String declaration = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"; //$NON-NLS-1$
		assertTrue(text.startsWith(declaration));
		final String rest = text.substring(declaration.length());
		final String operationStart = "<operations>\n"; //$NON-NLS-1$
		final int firstOperation = text.indexOf(operationStart);
		final int firstOperationEnd = text.indexOf("</operations>\n") + "</operations>\n".length(); //$NON-NLS-1$ //$NON-NLS-2$
		final String operation = text.substring(firstOperation + operationStart.length(),
			firstOperationEnd - "</operations>\n".length()); //$NON-NLS-1$

		// the unchanged text is accepted
		final FileBasedChangePackage original = fileBased(0);
		final Files files = new Files(0);
		try {
			java.nio.file.Files.write(Paths.get(original.getTempFilePath()), text.getBytes(StandardCharsets.UTF_8));
			final Object received = roundTrip(original, files);
			assertTrue(received instanceof FileBasedChangePackage);
			assertEquals(2, ((FileBasedChangePackage) received).size());
		} finally {
			files.delete();
			WireFormat.deleteFiles(original);
		}

		assertRefused("A document type", //$NON-NLS-1$
			declaration + "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>\n" + rest); //$NON-NLS-1$
		assertRefused("Another first line", //$NON-NLS-1$
			"<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n" + rest); //$NON-NLS-1$
		assertRefused("A truncated file", text.substring(0, text.length() - 20)); //$NON-NLS-1$
		assertRefused("Text after the end", text + "\n<extra/>"); //$NON-NLS-1$ //$NON-NLS-2$
		assertRefused("An operations tag on a shared line", //$NON-NLS-1$
			text.substring(0, firstOperation) + "<operations>" + operation + "</operations>\n" //$NON-NLS-1$ //$NON-NLS-2$
				+ text.substring(firstOperationEnd));
		assertRefused("Two operations in one element", //$NON-NLS-1$
			text.substring(0, firstOperation) + operationStart + operation + operation + "</operations>\n" //$NON-NLS-1$
				+ text.substring(firstOperationEnd));
		assertRefused("An empty operations element", //$NON-NLS-1$
			text.substring(0, firstOperation) + operationStart + "</operations>\n" //$NON-NLS-1$
				+ text.substring(firstOperationEnd));
		assertRefused("Another element in the change package", //$NON-NLS-1$
			text.substring(0, firstOperation) + "<logMessage/>\n" + text.substring(firstOperation)); //$NON-NLS-1$
		assertRefused("A second change package", text.replace( //$NON-NLS-1$
			"</org.eclipse.emf.emfstore.internal.server.model.versioning:ChangePackage>", //$NON-NLS-1$
			"</org.eclipse.emf.emfstore.internal.server.model.versioning:ChangePackage>\n" //$NON-NLS-1$
				+ rest.substring(rest.indexOf('\n') + 1)));
	}

	private static ChangePackage changePackage(int count) {
		final ChangePackage changePackage = VersioningFactory.eINSTANCE.createChangePackage();
		final LogMessage message = VersioningFactory.eINSTANCE.createLogMessage();
		message.setMessage("many changes"); //$NON-NLS-1$
		changePackage.setLogMessage(message);
		for (int i = 0; i < count; i++) {
			final AttributeOperation operation = OperationsFactory.eINSTANCE.createAttributeOperation();
			operation.setModelElementId(
				org.eclipse.emf.emfstore.internal.common.model.ModelFactory.eINSTANCE.createModelElementId());
			operation.setFeatureName("name"); //$NON-NLS-1$
			operation.setNewValue("value " + i); //$NON-NLS-1$
			changePackage.getOperations().add(operation);
		}
		return changePackage;
	}

	/** Receives change packages into temporary files from a threshold, and records what it received. */
	private static final class Files implements WireFormat.ChangePackageFiles {

		private final int threshold;
		private final List<FileBasedChangePackage> created = new ArrayList<FileBasedChangePackage>();
		private final List<WeakReference<AbstractOperation>> written = new ArrayList<WeakReference<AbstractOperation>>();
		private int collectedWhileReceiving = -1;

		Files(int threshold) {
			this.threshold = threshold;
		}

		public int getThreshold() {
			return threshold;
		}

		public FileBasedChangePackage create() throws IOException {
			final FileBasedChangePackage changePackage = WireFormat.newTemporaryChangePackage(true);
			created.add(changePackage);
			return changePackage;
		}

		@Override
		public void written(AbstractOperation operation, int index) {
			written.add(new WeakReference<AbstractOperation>(operation));
			if (index == 1999) {
				// halfway through, the operations already in the file must no longer be held
				collectedWhileReceiving = collected(1000);
			}
		}

		private int collected(int first) {
			for (int attempt = 0; attempt < 20; attempt++) {
				System.gc();
				int count = 0;
				for (int i = 0; i < first; i++) {
					if (written.get(i).get() == null) {
						count++;
					}
				}
				if (count == first) {
					return count;
				}
				try {
					Thread.sleep(50);
				} catch (final InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}
			int count = 0;
			for (int i = 0; i < first; i++) {
				if (written.get(i).get() == null) {
					count++;
				}
			}
			return count;
		}

		void delete() {
			for (final FileBasedChangePackage changePackage : created) {
				WireFormat.deleteFiles(changePackage);
			}
		}
	}

	@Test
	public void changePackageIsReceivedIntoAFile() throws IOException {
		final ChangePackage original = changePackage(4000);
		final Files files = new Files(0);
		try {
			final Object received = roundTrip(original, files);

			assertTrue(received instanceof FileBasedChangePackage);
			final FileBasedChangePackage copy = (FileBasedChangePackage) received;
			assertEquals("many changes", copy.getLogMessage().getMessage()); //$NON-NLS-1$
			assertEquals(4000, copy.size());
			int i = 0;
			final ESCloseableIterable<AbstractOperation> operations = copy.operations();
			try {
				for (final AbstractOperation operation : operations.iterable()) {
					final AttributeOperation expected = (AttributeOperation) original.getOperations().get(i++);
					assertEquals(expected.getNewValue(), ((AttributeOperation) operation).getNewValue());
					assertEquals(expected.getModelElementId().getId(), operation.getModelElementId().getId());
				}
			} finally {
				operations.close();
			}
			assertEquals(4000, i);
			// what was written is what the change package's own add writes
			final FileBasedChangePackage added = WireFormat.newTemporaryChangePackage(true);
			try {
				for (final AbstractOperation operation : original.getOperations()) {
					added.add(ModelUtil.clone(operation));
				}
				assertEquals(new String(java.nio.file.Files.readAllBytes(Paths.get(added.getTempFilePath())),
					StandardCharsets.UTF_8),
					new String(java.nio.file.Files.readAllBytes(Paths.get(copy.getFilePath())),
						StandardCharsets.UTF_8));
			} finally {
				WireFormat.deleteFiles(added);
			}
			if (encoding == ObjectEncoding.BINARY) {
				// binary is received one operation at a time; XMI is read whole first
				assertEquals("operations forgotten once written", 1000, files.collectedWhileReceiving); //$NON-NLS-1$
			}
		} finally {
			files.delete();
		}
	}

	@Test
	public void smallChangePackageStaysInMemory() throws IOException {
		final Files files = new Files(101);
		try {
			final Object received = roundTrip(changePackage(100), files);
			assertTrue(received instanceof ChangePackage);
			assertEquals(100, ((ChangePackage) received).getOperations().size());
			assertTrue(files.created.isEmpty());

			final Object large = roundTrip(changePackage(101), files);
			assertTrue(large instanceof FileBasedChangePackage);
			assertEquals(101, ((FileBasedChangePackage) large).size());
		} finally {
			files.delete();
		}
	}

	@Test
	public void emptyChangePackageIsReceivedIntoAFileWhenAlwaysWanted() throws IOException {
		final Files files = new Files(0);
		try {
			final Object received = roundTrip(changePackage(0), files);
			assertTrue(received instanceof FileBasedChangePackage);
			assertEquals(0, ((FileBasedChangePackage) received).size());
		} finally {
			files.delete();
		}
	}

	@Test
	public void changePackageInsideAnotherObjectStaysInMemory() throws IOException {
		final Files files = new Files(0);
		try {
			final org.eclipse.emf.emfstore.internal.server.model.versioning.HistoryInfo info = VersioningFactory.eINSTANCE
				.createHistoryInfo();
			info.setChangePackage(changePackage(3));
			final Object received = roundTrip(info, files);
			assertTrue(((org.eclipse.emf.emfstore.internal.server.model.versioning.HistoryInfo) received)
				.getChangePackage() instanceof ChangePackage);
			assertTrue(files.created.isEmpty());
		} finally {
			files.delete();
		}
	}

	@Test
	public void failedReceiveLeavesNoFile() throws IOException {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		final DataOutputStream out = new DataOutputStream(bytes);
		WireFormat.writeValue(out, changePackage(500), encoding);
		out.close();
		final byte[] cut = Arrays.copyOf(bytes.toByteArray(), bytes.size() / 2);
		final Files files = new Files(0);
		try {
			WireFormat.readValue(new DataInputStream(new ByteArrayInputStream(cut)), files);
			fail();
		} catch (final IOException expected) {
			// a truncated body
		}
		for (final FileBasedChangePackage changePackage : files.created) {
			assertTrue(!new File(changePackage.getFilePath()).exists());
			assertTrue(!new File(changePackage.getTempFilePath()).exists());
		}
	}

	@Test
	public void fileChunk() throws IOException {
		final FileIdentifier identifier = org.eclipse.emf.emfstore.internal.server.model.ModelFactory.eINSTANCE
			.createFileIdentifier();
		identifier.setIdentifier("file-1"); //$NON-NLS-1$
		final FileTransferInformation information = new FileTransferInformation(identifier, 1234);
		information.setChunkNumber(3);
		final FileChunk chunk = (FileChunk) roundTrip(new FileChunk(information, true, new byte[] { 9, 8 }));
		assertEquals("file-1", chunk.getFileInformation().getFileIdentifier().getIdentifier()); //$NON-NLS-1$
		assertEquals(1234, chunk.getFileInformation().getFileSize());
		assertEquals(3, chunk.getFileInformation().getChunkNumber());
		assertTrue(chunk.isLast());
		assertArrayEquals(new byte[] { 9, 8 }, chunk.getData());
	}

	private static ESException errorRoundTrip(Throwable error) throws IOException {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		final DataOutputStream out = new DataOutputStream(bytes);
		WireFormat.writeError(out, error);
		out.close();
		return WireFormat.readError(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
	}

	@Test
	public void serverExceptionKeepsItsType() throws IOException {
		final ESException error = errorRoundTrip(new AccessControlException("denied")); //$NON-NLS-1$
		assertEquals(AccessControlException.class, error.getClass());
		assertEquals("denied", error.getMessage()); //$NON-NLS-1$
	}

	@Test
	public void exceptionWithOnlyADefaultConstructorKeepsItsType() throws IOException {
		final ESException error = errorRoundTrip(new ESUpdateRequiredException());
		assertEquals(ESUpdateRequiredException.class, error.getClass());
	}

	@Test
	public void compressionLevelsAreParsedStrictly() {
		assertEquals(Integer.valueOf(0), WireFormat.parseCompression("0", 0)); //$NON-NLS-1$
		assertEquals(Integer.valueOf(9), WireFormat.parseCompression(" 9 ", 1)); //$NON-NLS-1$
		for (final String bad : Arrays.asList(null, "", "0", "10", "-1", "6.5", "fast")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
			assertEquals(bad, null, WireFormat.parseCompression(bad, 1));
		}
	}

	@Test
	public void otherFailuresBecomePlainExceptions() throws IOException {
		final ESException error = errorRoundTrip(new IllegalStateException("boom")); //$NON-NLS-1$
		assertEquals(ESException.class, error.getClass());
	}

	@Test
	public void forgedClassNamesAreNotInstantiated() throws IOException {
		for (final String name : Arrays.asList("java.lang.ProcessBuilder", //$NON-NLS-1$
			"org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil", //$NON-NLS-1$
			"org.eclipse.emf.emfstore.does.not.Exist")) { //$NON-NLS-1$
			final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			final DataOutputStream out = new DataOutputStream(bytes);
			WireFormat.writeString(out, name);
			WireFormat.writeString(out, "m"); //$NON-NLS-1$
			out.close();
			final ESException error = WireFormat.readError(
				new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
			assertEquals(ESException.class, error.getClass());
		}
	}

	@Test
	public void forgedLengthDoesNotAllocate() {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		bytes.write(1); // string tag
		bytes.write(0x7f);
		bytes.write(0xff);
		bytes.write(0xff);
		bytes.write(0xff);
		try {
			WireFormat.readValue(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
			fail();
		} catch (final IOException expected) {
			// expected: the stream ends long before the claimed length
		}
	}

	/** A receiver must not open the addresses that a sender puts into an object. */
	@Test
	public void addressesFromTheSenderAreNotOpened() throws Exception {
		final File file = File.createTempFile("addressed", ".ecore"); //$NON-NLS-1$ //$NON-NLS-2$
		final URI uri = URI.createFileURI(file.getAbsolutePath());
		Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().putIfAbsent("ecore", //$NON-NLS-1$
			new EcoreResourceFactoryImpl());
		try {
			final ResourceSet resourceSet = new ResourceSetImpl();
			final EPackage unknown = EcoreFactory.eINSTANCE.createEPackage();
			unknown.setName("unknown"); //$NON-NLS-1$
			unknown.setNsPrefix("unknown"); //$NON-NLS-1$
			unknown.setNsURI("http://emfstore.test/unknown"); //$NON-NLS-1$
			final EClass secret = EcoreFactory.eINSTANCE.createEClass();
			secret.setName("Secret"); //$NON-NLS-1$
			unknown.getEClassifiers().add(secret);
			final Resource resource = resourceSet.createResource(uri);
			resource.getContents().add(unknown);
			resource.save(null);

			try {
				receive(EcoreUtil.create(secret));
				fail("the package was read from its address"); //$NON-NLS-1$
			} catch (final IOException expected) {
				assertTrue(expected.getMessage(), expected.getMessage().contains("unknown") //$NON-NLS-1$
					|| expected.getMessage().contains(file.getName()));
			}

			final EClass proxy = EcoreFactory.eINSTANCE.createEClass();
			((InternalEObject) proxy).eSetProxyURI(uri.appendFragment("//Secret")); //$NON-NLS-1$
			final EReference reference = EcoreFactory.eINSTANCE.createEReference();
			reference.setName("reference"); //$NON-NLS-1$
			reference.setEType(proxy);
			final EReference received = (EReference) receive(reference);
			assertTrue("the element was read from its address", //$NON-NLS-1$
				((EObject) received.eGet(EcorePackage.Literals.ETYPED_ELEMENT__ETYPE, false)).eIsProxy());
		} finally {
			file.delete();
		}
	}

	@Test
	public void dataOfANewerVersionIsExplained() throws Exception {
		final EPackage newer = EcoreFactory.eINSTANCE.createEPackage();
		newer.setName("model"); //$NON-NLS-1$
		newer.setNsPrefix("model"); //$NON-NLS-1$
		newer.setNsURI("http://eclipse.org/emf/emfstore/server/model/2.0.0"); //$NON-NLS-1$
		final EClass session = EcoreFactory.eINSTANCE.createEClass();
		session.setName("SessionId"); //$NON-NLS-1$
		newer.getEClassifiers().add(session);
		// as EMF writes a registered package
		new EcoreResourceFactoryImpl().createResource(URI.createURI(newer.getNsURI())).getContents().add(newer);
		try {
			receive(EcoreUtil.create(session));
			fail();
		} catch (final IOException expected) {
			assertEquals("The data comes from a newer version of EMFStore: this one doesn't know " + newer.getNsURI() //$NON-NLS-1$
				+ '.', expected.getMessage().replace("#/", "")); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	@Test
	public void anUnknownClassIsAnError() throws Exception {
		final EPackage known = EcoreUtil.copy(TestmodelPackage.eINSTANCE);
		final EClass added = EcoreFactory.eINSTANCE.createEClass();
		added.setName("AddedLater"); //$NON-NLS-1$
		known.getEClassifiers().add(added);
		new EcoreResourceFactoryImpl().createResource(URI.createURI(known.getNsURI())).getContents().add(known);
		try {
			receive(EcoreUtil.create(added));
			fail();
		} catch (final IOException expected) {
			assertNotNull(expected.getMessage());
		}
	}

	/** Applications tell their users from this which metamodel they need. */
	@Test
	public void aClientLearnsWhichPackageIsUnknown() throws Exception {
		final EPackage unknown = EcoreFactory.eINSTANCE.createEPackage();
		unknown.setName("unknown"); //$NON-NLS-1$
		unknown.setNsPrefix("unknown"); //$NON-NLS-1$
		unknown.setNsURI("http://localhost:1/unknown"); //$NON-NLS-1$
		final EClass eClass = EcoreFactory.eINSTANCE.createEClass();
		eClass.setName("Unknown"); //$NON-NLS-1$
		unknown.getEClassifiers().add(eClass);
		new EcoreResourceFactoryImpl().createResource(URI.createURI(unknown.getNsURI())).getContents().add(unknown);
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		WireFormat.writeValue(new DataOutputStream(bytes), EcoreUtil.create(eClass), encoding);
		try {
			WireFormat.readValue(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), null);
			fail();
		} catch (final IOException | WrappedException expected) {
			String location = null;
			for (Throwable cause = expected; cause != null; cause = cause.getCause()) {
				if (cause instanceof PackageNotFoundException) {
					location = ((PackageNotFoundException) cause).uri();
				} else if (cause instanceof WrappedException && cause instanceof Resource.Diagnostic) {
					location = ((Resource.Diagnostic) cause).getLocation();
				}
			}
			assertNotNull(expected.toString(), location);
			assertTrue(location, location.contains(unknown.getNsURI()));
		}
	}

	private Object receive(EObject value) throws IOException {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		WireFormat.writeValue(new DataOutputStream(bytes), value, encoding);
		return WireFormat.readUntrustedValue(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), null);
	}
}
