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
import static org.junit.Assert.fail;

import java.util.List;

import org.eclipse.emf.emfstore.internal.admin.Json;
import org.junit.Test;

/**
 * Reading and writing JSON.
 */
public class JsonTest {

	/** What is written is read again. */
	@Test
	public void readsWhatItWrites() {
		final String text = "{\"a\":[1,-2.5,true,false,null,\"\"],\"b\":{},\"c\":[],\"d \\\"\\\\\\u000a\u00e9\\u2028\":\"\ud83d\ude00\"}";
		assertEquals(text, Json.write(Json.parse(text)));
		assertEquals("[\"/\\u0008\\u000c\\u000d\\u0009A\"]", Json.write(Json.parse(" [ \"\\/\\b\\f\\r\\t\\u0041\" ] ")));
		assertEquals(1e30, Json.parse("1000000000000000000000000000000"));
	}

	/** Anything else is refused. */
	@Test
	public void refusesOtherText() {
		for (final String text : List.of("", "{", "[1,]", "{\"a\"}", "{\"a\":1,}", "{a:1}", "01", "+1", "1 2", "nul",
			"\"", "\"\n\"", "\"\\x\"", "\"\\u12\"", "\"\\u+123\"", "NaN", "'a'", "[".repeat(1000))) {
			try {
				Json.parse(text);
				fail("read " + text);
			} catch (final IllegalArgumentException ex) {
				// expected
				continue;
			}
		}
	}
}
