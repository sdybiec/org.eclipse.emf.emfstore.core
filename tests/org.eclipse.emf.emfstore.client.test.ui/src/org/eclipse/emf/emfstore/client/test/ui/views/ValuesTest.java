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
package org.eclipse.emf.emfstore.client.test.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.List;

import org.eclipse.emf.emfstore.internal.client.ui.admin.Values;
import org.junit.Test;

/** How the administration view writes values. */
public class ValuesTest {

	/** Each kind of value is written for people. */
	@Test
	public void writesValues() {
		assertEquals("", Values.format("by", null));
		assertEquals("yes", Values.format("acceptsChanges", true));
		assertEquals("a, b", Values.format("roles", List.of("a", "b")));
		assertEquals("12", Values.format("version", 12L));
		assertEquals("999 B", Values.format("bytes", 999L));
		assertEquals("15 MB", Values.format("memoryUsedBytes", 15L * 1024 * 1024));
		assertEquals("7 s", Values.format("endsInMs", 7000L));
		assertEquals("2 min 5 s", Values.format("uptimeSeconds", 125L));
		assertEquals("1 h 1 min", Values.format("uptimeSeconds", 3660L));
		assertEquals("2 d 3 h", Values.format("uptimeSeconds", 2 * 86400L + 3 * 3600));
	}

	/** Times are shown in the reader's time zone, and only times are changed. */
	@Test
	public void writesTimes() {
		assertFalse(Values.format("created", "2026-12-24T10:00:00Z").contains("T10"));
		assertFalse(Values.format("time", "2026-12-24T10:00:00.123Z").contains("Z"));
		assertEquals("Plan 2026-12-24", Values.format("name", "Plan 2026-12-24"));
	}
}
