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
package org.eclipse.emf.emfstore.internal.client.test.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.util.EventObject;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.command.CommandStackListener;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTest;
import org.eclipse.emf.emfstore.client.test.common.dsl.Add;
import org.eclipse.emf.emfstore.client.test.common.dsl.Create;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.ExclusiveReader;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Reads through the client API run without a command: they leave no entry in the undo history and
 * send no command stack events, which under a transactional editing domain used to cause a flood
 * of change notifications for every getter call.
 */
public class ReadOnlyAccessTest extends ESTest {

	private static final String NAME = "name"; //$NON-NLS-1$

	private final AtomicInteger commandStackEvents = new AtomicInteger();
	private final CommandStackListener listener = new CommandStackListener() {
		public void commandStackChanged(EventObject event) {
			commandStackEvents.incrementAndGet();
		}
	};

	@Override
	@Before
	public void before() {
		super.before();
		final TestElement element = Create.testElement(NAME);
		Add.toProject(getLocalProject(), element);
		commandStack().addCommandStackListener(listener);
		commandStackEvents.set(0);
	}

	@Override
	@After
	public void after() {
		commandStack().removeCommandStackListener(listener);
		super.after();
	}

	@Test
	public void gettersDoNotExecuteCommands() {
		final ESLocalProject project = getLocalProject();
		final boolean couldUndo = commandStack().canUndo();
		final Object undoCommand = commandStack().getUndoCommand();

		assertEquals(1, project.getModelElements().size());
		assertEquals(1, project.getAllModelElements().size());
		assertEquals(1, project.getAllModelElementsByClass(TestElement.class).size());
		assertEquals(1, project.getAllModelElementsByClass(TestElement.class, true).size());
		project.getProjectName();
		project.getLocalProjectId();
		project.getModelElement(project.getModelElementId(project.getModelElements().get(0)));

		assertEquals("Reading sent command stack events", 0, commandStackEvents.get()); //$NON-NLS-1$
		assertEquals(couldUndo, commandStack().canUndo());
		assertSame("Reading added to the undo history", undoCommand, commandStack().getUndoCommand()); //$NON-NLS-1$
	}

	@Test
	public void runReadOnlyReturnsTheResult() {
		final String name = RunESCommand.runReadOnly(new Callable<String>() {
			public String call() {
				return ((TestElement) getLocalProject().getModelElements().get(0)).getName();
			}
		});
		assertEquals(NAME, name);
		assertEquals(0, commandStackEvents.get());
	}

	@Test
	public void runReadOnlyRethrowsRuntimeExceptions() {
		final IllegalArgumentException thrown = new IllegalArgumentException();
		try {
			RunESCommand.runReadOnly(new Callable<Void>() {
				public Void call() {
					throw thrown;
				}
			});
			fail("The exception was swallowed"); //$NON-NLS-1$
		} catch (final IllegalArgumentException e) {
			assertSame(thrown, e);
		}
	}

	@Test
	public void runReadOnlyWrapsCheckedExceptions() {
		final IOException thrown = new IOException();
		try {
			RunESCommand.runReadOnly(new Callable<Void>() {
				public Void call() throws IOException {
					throw thrown;
				}
			});
			fail("The exception was swallowed"); //$NON-NLS-1$
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			assertSame(thrown, e.getCause());
		}
	}

	@Test
	public void runReadOnlyWithExceptionTypeRethrowsThatType() {
		final IOException thrown = new IOException();
		try {
			RunESCommand.WithException.runReadOnly(IOException.class, new Callable<Void>() {
				public Void call() throws IOException {
					throw thrown;
				}
			});
			fail("The exception was swallowed"); //$NON-NLS-1$
		} catch (final IOException e) {
			assertSame(thrown, e);
		}
	}

	@Test
	public void runReadOnlyRefusesChangesUnderTransactionalEditingDomain() {
		assumeTrue(commandStack() instanceof ExclusiveReader);
		final TestElement element = (TestElement) getLocalProject().getModelElements().get(0);
		try {
			RunESCommand.runReadOnly(new Callable<Void>() {
				public Void call() {
					element.setName("changed"); //$NON-NLS-1$
					return null;
				}
			});
			fail("A change inside a read-only transaction was accepted"); //$NON-NLS-1$
		} catch (final IllegalStateException expected) {
			// the transactional editing domain refuses changes in a read-only transaction; it does not
			// undo them, so a read-only callable that writes leaves the model changed and unrecorded
		}
	}

	@Test
	public void runReadOnlyKeepsTheInterruptFlag() {
		try {
			RunESCommand.runReadOnly(new Callable<Void>() {
				public Void call() throws InterruptedException {
					throw new InterruptedException();
				}
			});
			fail("The interrupt was swallowed"); //$NON-NLS-1$
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			assertTrue(e.getCause() instanceof InterruptedException);
		} finally {
			assertTrue("The interrupt was lost", Thread.interrupted()); //$NON-NLS-1$
		}
	}

	private static CommandStack commandStack() {
		return ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack();
	}
}
