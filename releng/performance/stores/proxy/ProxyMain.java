/*
 * Copyright (c) 2026 Contributors to this EMFStore fork.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */

import java.io.BufferedReader;
import java.io.InputStreamReader;

import org.eclipse.emf.emfstore.performance.test.scenario.LatencyProxy;
import org.eclipse.emf.emfstore.performance.test.scenario.LatencyProxy.Traffic;

/** Runs the scenario harness's network proxy as a process of its own: prints the counters for each line it reads. */
public final class ProxyMain {
	public static void main(String[] args) throws Exception {
		try (LatencyProxy proxy = new LatencyProxy("localhost", Integer.parseInt(args[0]), Long.parseLong(args[1]),
				Long.parseLong(args[2])); BufferedReader in = new BufferedReader(new InputStreamReader(System.in))) {
			System.out.println("@@ " + proxy.getPort());
			while (in.readLine() != null) {
				Traffic t = proxy.snapshot();
				System.out.println("@@ [" + t.getRoundTrips() + "," + t.getBytesUp() + "," + t.getBytesDown() + ","
						+ t.getConnections() + "]");
			}
		}
	}
}
