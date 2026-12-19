/*******************************************************************************
 * Copyright (c) 2011-2014 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * neilmack - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.test.workspace;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.commons.io.FileUtils;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.WorkspaceLocator;
import org.junit.After;
import org.junit.Test;

/**
 * Each thread that asks for a named workspace gets its own, and the binding stays with that thread.
 */
public class ThreadLocalWorkSpaceTest {

	private static final String[] IDS = { "tl-1", "tl-2", "tl-3" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

	private final List<Throwable> failures = new CopyOnWriteArrayList<Throwable>();

	@After
	public void after() throws IOException {
		for (final String id : IDS) {
			final ESWorkspaceProviderImpl workspace = WorkspaceLocator.find(id);
			if (workspace != null) {
				workspace.dispose();
			}
			FileUtils.deleteDirectory(new File(Configuration.getFileInfo().getWorkspaceDirectory(),
				WorkspaceLocator.toDirectoryName(id)));
		}
	}

	@Test
	public void test() throws InterruptedException {
		final List<Thread> threads = new ArrayList<Thread>();
		threads.add(new Client(IDS[0]));
		threads.add(new Client(IDS[1]));
		final AtomicReference<Object> seenBySubTask = new AtomicReference<Object>("unset"); //$NON-NLS-1$
		threads.add(new ClientWithSubTask(IDS[2], seenBySubTask));
		for (final Thread thread : threads) {
			thread.start();
		}
		for (final Thread thread : threads) {
			thread.join(60000);
		}
		if (!failures.isEmpty()) {
			throw new AssertionError(failures.get(0));
		}
		// a thread started by a bound thread does not inherit its workspace
		assertNull(seenBySubTask.get());
		assertEquals("default", ESWorkspaceProviderImpl.getInstance().getName()); //$NON-NLS-1$
	}

	/**
	 * Gets a named workspace and checks that it is bound to this thread.
	 */
	class Client extends Thread {

		Client(String name) {
			setName(name);
		}

		@Override
		public void run() {
			try {
				check();
				// BEGIN SUPRESS CATCH EXCEPTION
			} catch (final Throwable t) {
				// END SURPRESS CATCH EXCEPTION
				failures.add(t);
			}
		}

		protected ESWorkspaceProviderImpl check() {
			final ESWorkspaceProviderImpl instance = ESWorkspaceProviderImpl.getInstance(getName());
			assertEquals(getName(), instance.getName());
			assertEquals(getName(), ESWorkspaceProviderImpl.getInstance().getName());
			return instance;
		}
	}

	/**
	 * Also starts a thread of its own, which must not see this thread's workspace.
	 */
	class ClientWithSubTask extends Client {

		private final AtomicReference<Object> seenBySubTask;

		ClientWithSubTask(String name, AtomicReference<Object> seenBySubTask) {
			super(name);
			this.seenBySubTask = seenBySubTask;
		}

		@Override
		protected ESWorkspaceProviderImpl check() {
			final ESWorkspaceProviderImpl instance = super.check();
			final Thread subTask = new Thread() {
				@Override
				public void run() {
					seenBySubTask.set(ESWorkspaceProviderImpl.getBoundInstance());
				}
			};
			subTask.start();
			try {
				subTask.join(60000);
			} catch (final InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return instance;
		}
	}
}
