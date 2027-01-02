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
package org.eclipse.emf.emfstore.client.directory.test;

import org.junit.runner.RunWith;
import org.junit.runners.Suite;
import org.junit.runners.Suite.SuiteClasses;

/**
 * Runs all tests of the project folder tree.
 */
@RunWith(Suite.class)
@SuiteClasses({ ProjectDirectoriesTest.class, DirectoryMergeRulesTest.class,
	PrototypeMigrationTest.class, DirectoryRandomTest.class })
public class AllDirectoryTests {
}
