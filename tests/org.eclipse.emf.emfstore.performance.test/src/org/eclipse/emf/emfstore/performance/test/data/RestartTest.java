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
package org.eclipse.emf.emfstore.performance.test.data;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.Test;

/**
 * Whether versions that clients committed can still be read after the server restarts. Release 2.0.0 of the fork stored
 * links to a resource that was only in memory; this is the same test on 1.9.0. Runs with a client's default settings, or
 * with change packages in memory if the system property emfstore.inMemoryChangePackage is true.
 */
@SuppressWarnings("nls")
public class RestartTest {

	private static void commitElement(final ESLocalProject project) throws Exception {
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
				element.setName("element");
				project.getModelElements().add(element);
				return null;
			}
		});
		System.out.println("RESTART commits a "
			+ ((ESLocalProjectImpl) project).toInternalAPI().getLocalChangePackage().eClass().getName());
		project.commit("Add an element", null, new NullProgressMonitor());
	}

	private static List<Path> storedChanges() throws Exception {
		try (Stream<Path> files = Files.walk(new File(ServerConfiguration.getServerHome()).toPath())) {
			return files.filter(p -> p.getFileName().toString().startsWith("changepackage-")).sorted()
				.collect(Collectors.toList());
		}
	}

	/** Checks out every version and updates an old copy after a restart. */
	@Test
	public void oldVersionsSurviveARestart() throws Exception {
		CommonUtil.setTesting(true);
		System.out.println("RESTART in memory: " + Configuration.getClientBehavior().useInMemoryChangePackage());
		ESServer server = ESServer.FACTORY.createAndStartLocalServer();
		ESUsersession session = server.login("super", "super");
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("restart");
		project.shareProject(session, new NullProgressMonitor());
		commitElement(project);
		final ESLocalProject old = remote(server, session).checkout("old", session, new NullProgressMonitor());
		commitElement(project);
		commitElement(project);

		final List<Path> stored = storedChanges();
		assertEquals(3, stored.size());
		for (final Path file : stored) {
			final String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
			System.out.println("RESTART " + file.getFileName() + " contains the element: "
				+ text.contains("TestElement") + ", links to memory: " + text.contains("virtualResource"));
		}

		final EMFStoreController before = EMFStoreController.getInstance();
		ESServer.FACTORY.stopLocalServer();
		server = ESServer.FACTORY.createAndStartLocalServer();
		System.out.println("RESTART new server: " + (before != EMFStoreController.getInstance()));
		session = server.login("super", "super");
		for (int version = 0; version <= 3; version++) {
			final ESLocalProject checkout = remote(server, session).checkout("v" + version, session,
				ESVersionSpec.FACTORY.createPRIMARY(version), new NullProgressMonitor());
			System.out.println("RESTART version " + version + " has " + checkout.getModelElements().size());
			assertEquals(version, checkout.getModelElements().size());
		}
		old.update(new NullProgressMonitor());
		System.out.println("RESTART updated copy has " + old.getModelElements().size());
		assertEquals(3, old.getModelElements().size());
	}

	private static ESRemoteProject remote(ESServer server, ESUsersession session) throws Exception {
		return server.getRemoteProjects(session).get(0);
	}
}
