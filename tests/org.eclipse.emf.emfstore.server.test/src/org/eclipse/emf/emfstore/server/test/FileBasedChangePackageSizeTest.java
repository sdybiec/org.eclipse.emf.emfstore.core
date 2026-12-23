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

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.util.FileUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AttributeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.junit.After;
import org.junit.Test;

/**
 * The operation count of a file based change package is kept between calls, and is right after every way the file
 * can change.
 */
public class FileBasedChangePackageSizeTest {

	private final List<FileBasedChangePackage> created = new ArrayList<FileBasedChangePackage>();

	@After
	public void deleteFiles() {
		for (final FileBasedChangePackage changePackage : created) {
			new File(changePackage.getFilePath()).delete();
			new File(changePackage.getTempFilePath()).delete();
		}
	}

	private FileBasedChangePackage empty() throws IOException {
		final File file = File.createTempFile("size-", ".eoc"); //$NON-NLS-1$ //$NON-NLS-2$
		final FileBasedChangePackage changePackage = VersioningFactory.eINSTANCE.createFileBasedChangePackage();
		changePackage.initialize(file.getAbsolutePath());
		created.add(changePackage);
		return changePackage;
	}

	/** A new object on the same file, so it counts the file afresh. */
	private static FileBasedChangePackage fresh(FileBasedChangePackage changePackage) {
		final FileBasedChangePackage other = VersioningFactory.eINSTANCE.createFileBasedChangePackage();
		other.setFilePath(changePackage.getFilePath());
		return other;
	}

	private static AttributeOperation attribute(int i) {
		final AttributeOperation operation = OperationsFactory.eINSTANCE.createAttributeOperation();
		operation.setModelElementId(ModelFactory.eINSTANCE.createModelElementId());
		operation.setFeatureName("name"); //$NON-NLS-1$
		operation.setNewValue("value " + i); //$NON-NLS-1$
		return operation;
	}

	private static CompositeOperation composite(int subOperations) {
		final CompositeOperation composite = OperationsFactory.eINSTANCE.createCompositeOperation();
		composite.setCompositeName("composite"); //$NON-NLS-1$
		for (int i = 0; i < subOperations; i++) {
			composite.getSubOperations().add(attribute(i));
		}
		return composite;
	}

	private static void assertCounts(int size, int leafSize, FileBasedChangePackage changePackage) {
		assertEquals(size, changePackage.size());
		assertEquals(leafSize, changePackage.leafSize());
		assertEquals(size == 0, changePackage.isEmpty());
		final FileBasedChangePackage recounted = fresh(changePackage);
		assertEquals("as counted from the file", size, recounted.size()); //$NON-NLS-1$
		assertEquals("as counted from the file", leafSize, recounted.leafSize()); //$NON-NLS-1$
	}

	@Test
	public void countFollowsAddsRemovalsAndClear() throws IOException {
		final FileBasedChangePackage changePackage = empty();
		assertCounts(0, 0, changePackage);
		changePackage.add(attribute(0));
		assertCounts(1, 1, changePackage);
		// a composite counts as one operation, and as itself and its sub-operations in the leaf size
		changePackage.add(composite(3));
		assertCounts(2, 5, changePackage);
		for (int i = 1; i <= 5; i++) {
			changePackage.add(attribute(i));
		}
		assertCounts(7, 10, changePackage);

		changePackage.removeAtEnd(5);
		assertCounts(2, 5, changePackage);
		// removing one operation and adding one of the same length gives the file its earlier length back
		changePackage.add(attribute(8));
		changePackage.size();
		changePackage.removeAtEnd(1);
		changePackage.add(attribute(9));
		assertCounts(3, 6, changePackage);

		changePackage.clear();
		assertCounts(0, 0, changePackage);
		changePackage.add(composite(2));
		assertCounts(1, 3, changePackage);
	}

	@Test
	public void addsWithoutCountingInBetweenAreCounted() throws IOException {
		final FileBasedChangePackage changePackage = empty();
		for (int i = 0; i < 4; i++) {
			changePackage.add(attribute(i));
		}
		assertCounts(4, 4, changePackage);
	}

	@Test
	public void fileReplacedByOtherCodeIsCountedAgain() throws IOException {
		final FileBasedChangePackage changePackage = empty();
		for (int i = 0; i < 3; i++) {
			changePackage.add(attribute(i));
		}
		assertCounts(3, 3, changePackage);
		final File saved = File.createTempFile("saved-", ".eoc"); //$NON-NLS-1$ //$NON-NLS-2$
		try {
			// as restoring a saved copy after a failed update does
			FileUtil.copyFile(new File(changePackage.getTempFilePath()), saved);
			changePackage.add(composite(2));
			assertCounts(4, 6, changePackage);
			FileUtil.copyFile(saved, new File(changePackage.getTempFilePath()));
			assertCounts(3, 3, changePackage);

			// another object writes to the same file
			fresh(changePackage).add(attribute(7));
			assertCounts(4, 4, changePackage);
		} finally {
			saved.delete();
		}
	}

	@Test
	public void movedFileKeepsItsCount() throws IOException {
		final FileBasedChangePackage changePackage = empty();
		changePackage.add(composite(2));
		changePackage.save();
		final File target = File.createTempFile("moved-", ".eoc"); //$NON-NLS-1$ //$NON-NLS-2$
		target.delete();
		changePackage.move(target.getAbsolutePath());
		assertCounts(1, 3, changePackage);
	}

	@Test
	public void repeatedSizeCallsDoNotReadTheFile() throws IOException {
		final FileBasedChangePackage changePackage = empty();
		for (int i = 0; i < 6600; i++) {
			changePackage.add(attribute(i));
		}
		long start = System.nanoTime();
		for (int i = 0; i < 10; i++) {
			assertEquals(6600, fresh(changePackage).size());
		}
		final long uncached = System.nanoTime() - start;
		// the first call counts the file, as the count starts unknown
		assertEquals(6600, changePackage.size());
		start = System.nanoTime();
		for (int i = 0; i < 10; i++) {
			assertEquals(6600, changePackage.size());
		}
		final long cached = System.nanoTime() - start;
		System.out.println("MEASURE size() x10 on 6600 operations: counting " + uncached / 1000000 //$NON-NLS-1$
			+ " ms, cached " + cached / 1000000 + " ms"); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("cached calls are at least 10 times faster: " + uncached + " vs " + cached, true, //$NON-NLS-1$ //$NON-NLS-2$
			cached * 10 < uncached);
	}

	/** Revert removes one operation at a time and asks after each whether any are left. */
	@Test
	public void removingOneAtATimeKeepsTheCount() throws IOException {
		final FileBasedChangePackage changePackage = empty();
		for (int i = 0; i < 2000; i++) {
			changePackage.add(i % 10 == 0 ? composite(2) : attribute(i));
		}
		assertCounts(2000, 2400, changePackage);
		final long start = System.nanoTime();
		int removed = 0;
		while (!changePackage.isEmpty()) {
			changePackage.removeAtEnd(1);
			removed++;
		}
		System.out.println("MEASURE removing 2000 operations one at a time: " //$NON-NLS-1$
			+ (System.nanoTime() - start) / 1000000 + " ms"); //$NON-NLS-1$
		assertEquals(2000, removed);
		assertCounts(0, 0, changePackage);
	}
}
