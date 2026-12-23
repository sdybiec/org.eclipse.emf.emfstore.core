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

import java.io.File;

import org.eclipse.emf.emfstore.server.ESLocationProvider;

/** Keeps the EMFStore server's files in the folder a system property names. */
public final class ServerLocation implements ESLocationProvider {

	static final String PROPERTY = "benchmark.emfstore.server";

	@Override
	public String getWorkspaceDirectory() {
		return System.getProperty(PROPERTY) + File.separator;
	}
}
