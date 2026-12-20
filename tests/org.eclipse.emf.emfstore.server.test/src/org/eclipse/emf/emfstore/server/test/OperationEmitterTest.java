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
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.Direction;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.OperationEmitter;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AttributeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.junit.After;
import org.junit.Test;

import com.google.common.base.Optional;

/**
 * Operations read back from an operation file, from either end, are the ones written.
 */
public class OperationEmitterTest {

	private final List<File> files = new ArrayList<File>();

	@After
	public void deleteFiles() {
		for (final File file : files) {
			file.delete();
		}
	}

	private FileBasedChangePackage changePackage(List<AbstractOperation> operations) throws IOException {
		final File file = File.createTempFile("emitter-", ".eoc"); //$NON-NLS-1$ //$NON-NLS-2$
		final FileBasedChangePackage changePackage = VersioningFactory.eINSTANCE.createFileBasedChangePackage();
		changePackage.initialize(file.getAbsolutePath());
		files.add(file);
		files.add(new File(changePackage.getTempFilePath()));
		for (final AbstractOperation operation : operations) {
			changePackage.add(operation);
		}
		return changePackage;
	}

	private static AttributeOperation attribute(String value) {
		final AttributeOperation operation = OperationsFactory.eINSTANCE.createAttributeOperation();
		operation.setModelElementId(ModelFactory.eINSTANCE.createModelElementId());
		operation.setFeatureName("name"); //$NON-NLS-1$
		operation.setNewValue(value);
		return operation;
	}

	private static CompositeOperation composite(String... values) {
		final CompositeOperation composite = OperationsFactory.eINSTANCE.createCompositeOperation();
		composite.setCompositeName("composite " + values.length); //$NON-NLS-1$
		for (final String value : values) {
			composite.getSubOperations().add(attribute(value));
		}
		return composite;
	}

	private static String describe(AbstractOperation operation) {
		if (operation instanceof CompositeOperation) {
			final StringBuilder text = new StringBuilder(((CompositeOperation) operation).getCompositeName());
			for (final AbstractOperation sub : ((CompositeOperation) operation).getSubOperations()) {
				text.append('[').append(describe(sub)).append(']');
			}
			return text.toString();
		}
		final AttributeOperation attribute = (AttributeOperation) operation;
		return attribute.getModelElementId().getId() + '=' + attribute.getNewValue();
	}

	private static List<String> describeAll(List<AbstractOperation> operations) {
		final List<String> result = new ArrayList<String>();
		for (final AbstractOperation operation : operations) {
			result.add(describe(operation));
		}
		return result;
	}

	private static List<AbstractOperation> read(File file, Direction direction) throws IOException {
		final List<AbstractOperation> result = new ArrayList<AbstractOperation>();
		final OperationEmitter emitter = new OperationEmitter(direction, file);
		try {
			Optional<AbstractOperation> operation;
			while ((operation = emitter.tryEmit()).isPresent()) {
				result.add(operation.get());
			}
		} finally {
			emitter.close();
		}
		return result;
	}

	private static String large() {
		final StringBuilder text = new StringBuilder();
		while (text.length() < 200000) {
			text.append("long value ").append(text.length()).append(' '); //$NON-NLS-1$
		}
		return text.toString();
	}

	private static List<AbstractOperation> mixed() {
		final List<AbstractOperation> operations = new ArrayList<AbstractOperation>();
		operations.add(attribute("plain")); //$NON-NLS-1$
		operations.add(attribute("h\u00e9llo w\u00f6rld \u4e2d\u6587 \ud83d\ude00")); //$NON-NLS-1$
		operations.add(attribute("two\nlines\r\nand a tab\t<&>\"'")); //$NON-NLS-1$
		operations.add(composite("a", "b", "c")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		operations.add(attribute(large()));
		operations.add(attribute("")); //$NON-NLS-1$
		for (int i = 0; i < 300; i++) {
			operations.add(i % 7 == 0 ? composite("x" + i, "y" + i) : attribute("value " + i)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		}
		return operations;
	}

	@Test
	public void bothDirectionsReadWhatWasWritten() throws IOException {
		final List<AbstractOperation> written = mixed();
		final List<String> expected = describeAll(written);
		final FileBasedChangePackage changePackage = changePackage(written);
		final File file = new File(changePackage.getTempFilePath());

		assertEquals(expected, describeAll(read(file, Direction.Forward)));
		final List<String> backward = describeAll(read(file, Direction.Backward));
		Collections.reverse(backward);
		assertEquals(expected, backward);

		final List<String> iterated = new ArrayList<String>();
		final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				iterated.add(describe(operation));
			}
		} finally {
			operations.close();
		}
		assertEquals(expected, iterated);
	}

	@Test
	public void windowsLineEndingsAreRead() throws IOException {
		final List<AbstractOperation> written = mixed().subList(0, 6);
		final List<String> expected = describeAll(written);
		final File file = new File(changePackage(written).getTempFilePath());
		final String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
		Files.write(file.toPath(), text.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$ //$NON-NLS-2$

		assertEquals(expected, describeAll(read(file, Direction.Forward)));
		final List<String> backward = describeAll(read(file, Direction.Backward));
		Collections.reverse(backward);
		assertEquals(expected, backward);
	}

	@Test
	public void removingFromTheEndLeavesTheRest() throws IOException {
		final List<AbstractOperation> written = mixed();
		final List<String> expected = describeAll(written);
		final FileBasedChangePackage changePackage = changePackage(written);

		final List<String> removed = describeAll(changePackage.removeAtEnd(5));
		final List<String> lastFive = new ArrayList<String>(expected.subList(expected.size() - 5, expected.size()));
		Collections.reverse(lastFive);
		assertEquals(lastFive, removed);
		assertEquals(expected.subList(0, expected.size() - 5),
			describeAll(read(new File(changePackage.getTempFilePath()), Direction.Forward)));

		// past the large operation, then everything
		changePackage.removeAtEnd(expected.size() - 7);
		assertEquals(expected.subList(0, 2),
			describeAll(read(new File(changePackage.getTempFilePath()), Direction.Forward)));
		assertEquals(2, changePackage.removeAtEnd(10).size());
		assertTrue(changePackage.isEmpty());
		assertTrue(read(new File(changePackage.getTempFilePath()), Direction.Backward).isEmpty());

		// the file still takes operations
		changePackage.add(attribute("again")); //$NON-NLS-1$
		assertEquals(Collections.singletonList(describe(read(new File(changePackage.getTempFilePath()),
			Direction.Forward).get(0))), describeAll(read(new File(changePackage.getTempFilePath()),
				Direction.Backward)));
		assertEquals(1, changePackage.size());
	}

	@Test
	public void serializedValuesAreFiltered() throws IOException {
		final AttributeOperation allowed = attribute("x"); //$NON-NLS-1$
		allowed.setNewValue(new java.math.BigDecimal("2.5")); //$NON-NLS-1$
		final File good = new File(changePackage(Collections.<AbstractOperation> singletonList(allowed)).getTempFilePath());
		assertEquals(new java.math.BigDecimal("2.5"), //$NON-NLS-1$
			((AttributeOperation) read(good, Direction.Forward).get(0)).getNewValue());
		final AttributeOperation refused = attribute("y"); //$NON-NLS-1$
		refused.setNewValue(new java.util.HashMap<Object, Object>());
		final File bad = new File(changePackage(Collections.<AbstractOperation> singletonList(refused)).getTempFilePath());
		for (final Direction direction : Direction.values()) {
			try {
				final List<AbstractOperation> operations = read(bad, direction);
				fail("Read " + operations); //$NON-NLS-1$
			} catch (final IOException expected) {
				SerializationFilterTest.assertRefusedByFilter(expected);
			}
		}
	}

	@Test
	public void emptyAndMissingFilesHaveNoOperations() throws IOException {
		final File file = new File(changePackage(new ArrayList<AbstractOperation>()).getTempFilePath());
		assertTrue(read(file, Direction.Forward).isEmpty());
		assertTrue(read(file, Direction.Backward).isEmpty());
		final File missing = new File(file.getParentFile(), "missing-" + System.nanoTime()); //$NON-NLS-1$
		assertFalse(missing.exists());
		assertTrue(read(missing, Direction.Forward).isEmpty());
		assertTrue(read(missing, Direction.Backward).isEmpty());
	}

	@Test
	public void readingCostsDoNotGrowWithTheFile() throws IOException {
		final List<AbstractOperation> operations = new ArrayList<AbstractOperation>();
		for (int i = 0; i < 6600; i++) {
			operations.add(i % 10 == 0 ? composite("x" + i, "y" + i) : attribute("value " + i)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		}
		final FileBasedChangePackage changePackage = changePackage(operations);
		final File file = new File(changePackage.getTempFilePath());
		long start = System.nanoTime();
		assertEquals(6600, read(file, Direction.Forward).size());
		final long forward = (System.nanoTime() - start) / 1000000;
		start = System.nanoTime();
		assertEquals(6600, read(file, Direction.Backward).size());
		final long backward = (System.nanoTime() - start) / 1000000;
		start = System.nanoTime();
		for (int i = 0; i < 200; i++) {
			changePackage.removeAtEnd(1);
		}
		final long removals = (System.nanoTime() - start) / 1000000;
		System.out.println("MEASURE 6600 operations: forward " + forward + " ms, backward " + backward //$NON-NLS-1$ //$NON-NLS-2$
			+ " ms, 200 single removals from the end " + removals + " ms"); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(6400, changePackage.size());
	}
}
