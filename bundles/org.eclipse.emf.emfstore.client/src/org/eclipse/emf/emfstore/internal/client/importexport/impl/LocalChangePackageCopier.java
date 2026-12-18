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
package org.eclipse.emf.emfstore.internal.client.importexport.impl;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;

/**
 * Copies the operations of a project space's local change package, so that an exported project space carries its
 * local changes instead of a reference to another project space's operations file.
 */
public final class LocalChangePackageCopier {

	private LocalChangePackageCopier() {
		// utility class
	}

	/**
	 * Returns copies of the operations in the given change package.
	 *
	 * <p>
	 * A file-based change package is read from its file. If that file no longer exists, for example because the
	 * change package comes from an export made on another machine, no operations are returned and the loss is logged.
	 * </p>
	 *
	 * @param changePackage
	 *            the change package to copy, may be {@code null}
	 * @return copies of its operations, in order; empty if there are none
	 */
	public static List<AbstractOperation> copyOperations(AbstractChangePackage changePackage) {
		final List<AbstractOperation> copies = new ArrayList<AbstractOperation>();
		if (changePackage == null) {
			return copies;
		}
		if (changePackage instanceof FileBasedChangePackage) {
			final String path = FileBasedChangePackage.class.cast(changePackage).getTempFilePath();
			if (path == null || !new File(path).exists()) {
				WorkspaceUtil.logWarning(
					"The local changes of the imported project space cannot be read and are not imported: " //$NON-NLS-1$
						+ path,
					null);
				return copies;
			}
		}
		final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				copies.add(ModelUtil.clone(operation));
			}
		} finally {
			operations.close();
		}
		return copies;
	}

	/**
	 * Creates an in-memory change package that holds copies of the operations in the given change package.
	 *
	 * @param changePackage
	 *            the change package to copy, may be {@code null}
	 * @return the in-memory copy
	 */
	public static ChangePackage copyToMemory(AbstractChangePackage changePackage) {
		final ChangePackage copy = VersioningFactory.eINSTANCE.createChangePackage();
		copy.addAll(copyOperations(changePackage));
		return copy;
	}
}
