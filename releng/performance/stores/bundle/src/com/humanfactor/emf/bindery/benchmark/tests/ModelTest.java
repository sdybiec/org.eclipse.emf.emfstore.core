/*
 * Copyright (c) 2026 Contributors to this EMFStore fork.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package com.humanfactor.emf.bindery.benchmark.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

/** Checks the generated model. Running it also makes Tycho write the runtime configuration run.py starts from. */
class ModelTest {

	@Test
	void theModelDependsOnlyOnItsSize() {
		assertEquals(Model.digest(Model.create("a", 100)), Model.digest(Model.create("a", 100)));
		assertNotEquals(Model.digest(Model.create("a", 100)), Model.digest(Model.create("a", 101)));
	}
}
