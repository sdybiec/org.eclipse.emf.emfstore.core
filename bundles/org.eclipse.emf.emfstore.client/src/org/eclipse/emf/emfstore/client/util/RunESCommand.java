/*******************************************************************************
 * Copyright (c) 2012-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Edgar Mueller - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.client.util;

import java.util.concurrent.Callable;

import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommandWithException;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommandWithResult;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommandWithResultAndException;
import org.eclipse.emf.emfstore.internal.client.model.util.ExclusiveReader;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;

/**
 * Utility class for automatically wrapping changes against a model element
 * in a command within an EMFStore project.
 *
 * @author emueller
 *
 **/
public final class RunESCommand {

	/**
	 * Private constructor.
	 */
	private RunESCommand() {

	}

	/**
	 * The {@link Callable} to be executed may throw an exception.
	 */
	public static class WithException {

		/**
		 * Executes the given @link Callable} and returns the result.
		 *
		 * @param callable
		 *            the callable to be execued
		 * @param exceptionType the type of the exception that might be thrown during execution
		 * @return the return value of the Callable
		 *
		 * @param <E> Exception in case an error occurs during execution of the Callable
		 * @param <T> the return type of the Callable
		 * @throws E on execution failure
		 */
		public static <T, E extends Exception> T runWithResult(final Class<E> exceptionType, final Callable<T> callable)
			throws E {
			final EMFStoreCommandWithResultAndException<T, E> cmd = new EMFStoreCommandWithResultAndException<T, E>() {
				@Override
				protected T doRun() {
					try {
						return callable.call();
						// BEGIN SUPRESS CATCH EXCEPTION
					} catch (final Exception e) {
						// END SUPRESS CATCH EXCEPTION
						if (exceptionType.isInstance(e)) {
							setException(exceptionType.cast(e));
						} else if (e instanceof RuntimeException) {
							throw (RuntimeException) e;
						} else {
							throw new RuntimeException(e);
						}
					}

					return null;
				}
			};

			final T result = cmd.run(false);

			if (cmd.hasException()) {
				throw cmd.getException();
			}

			return result;
		}

		/**
		 * Executes the given {@link Callable} and returns the result.
		 *
		 * @param callable
		 *            the callable to be executed
		 * @param exceptionType the type of the exception
		 * @param <T> the exception type
		 * @throws T in case an error occurs during execution of the callable
		 */
		public static <T extends Exception> void run(final Class<T> exceptionType, final Callable<Void> callable)
			throws T {

			final EMFStoreCommandWithException<T> cmd = new EMFStoreCommandWithException<T>() {
				@Override
				protected void doRun() {
					try {
						callable.call();
						// BEGIN SUPRESS CATCH EXCEPTION
					} catch (final Exception e) {
						// END SUPRESS CATCH EXCEPTION
						if (exceptionType.isInstance(e)) {
							setException(exceptionType.cast(e));
						} else if (e instanceof RuntimeException) {
							throw (RuntimeException) e;
						} else {
							throw new RuntimeException(e);
						}
					}
				}
			};

			cmd.run(false);

			if (cmd.hasException()) {
				throw cmd.getException();
			}
		}

		/**
		 * Runs code that only reads the model, without a command. Under a transactional editing
		 * domain it runs in a read-only transaction: it waits for another thread's write
		 * transaction, but adds nothing to the undo history and sends no change notifications.
		 * Without one, it calls the code directly.
		 *
		 * @param exceptionType the type of the exception the callable may throw
		 * @param callable the code to run; it must not change the model
		 * @param <T> the result type
		 * @param <E> the exception type
		 * @return the callable's result
		 * @throws E if the callable throws it
		 */
		public static <T, E extends Exception> T runReadOnly(final Class<E> exceptionType,
			final Callable<T> callable) throws E {
			try {
				return readExclusively(callable);
				// BEGIN SUPRESS CATCH EXCEPTION
			} catch (final Exception e) {
				// END SUPRESS CATCH EXCEPTION
				if (exceptionType.isInstance(e)) {
					throw exceptionType.cast(e);
				}
				throw asRuntimeException(e);
			}
		}
	}

	/**
	 * Runs code that only reads the model, without a command. Under a transactional editing domain
	 * it runs in a read-only transaction: it waits for another thread's write transaction, but adds
	 * nothing to the undo history and sends no change notifications. Without one, it calls the code
	 * directly.
	 *
	 * <p>
	 * Unlike {@link #runWithResult(Callable)}, an exception is not logged and swallowed: a runtime
	 * exception is rethrown as it is, any other exception wrapped in a {@link RuntimeException}.
	 * </p>
	 *
	 * @param callable the code to run; it must not change the model
	 * @param <T> the result type
	 * @return the callable's result
	 */
	public static <T> T runReadOnly(final Callable<T> callable) {
		try {
			return readExclusively(callable);
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final Exception e) {
			// END SUPRESS CATCH EXCEPTION
			throw asRuntimeException(e);
		}
	}

	private static <T> T readExclusively(final Callable<T> callable) throws Exception {
		final EditingDomain editingDomain = ESWorkspaceProviderImpl.getInstance().getEditingDomain();
		final CommandStack commandStack = editingDomain == null ? null : editingDomain.getCommandStack();
		if (commandStack instanceof ExclusiveReader) {
			return ((ExclusiveReader) commandStack).runExclusive(callable);
		}
		return callable.call();
	}

	private static RuntimeException asRuntimeException(Exception e) {
		if (e instanceof InterruptedException) {
			// interrupted while waiting for the transaction: keep the interrupt for the caller
			Thread.currentThread().interrupt();
		}
		if (e instanceof RuntimeException) {
			return (RuntimeException) e;
		}
		return new RuntimeException(e);
	}

	/**
	 * Executes the given {@link Callable} and returns the result.
	 *
	 * @param callable
	 *            the callable to be executed
	 */
	public static void run(final Callable<Void> callable) {
		new EMFStoreCommand() {
			@Override
			protected void doRun() {
				try {
					callable.call();
					// BEGIN SUPRESS CATCH EXCEPTION
				} catch (final Exception e) {
					// END SUPRESS CATCH EXCEPTION
					// TODO: externalize
					WorkspaceUtil.logException("Exception occurred during command execution.", e); //$NON-NLS-1$
				}
			}
		}.run(false);
	}

	/**
	 * Executes the given {@link Callable} and returns the result.
	 *
	 * @param callable
	 *            the callable to be executed
	 * @return the return value of the callable
	 *
	 * @param <T> the return type of the callable
	 */
	public static <T> T runWithResult(final Callable<T> callable) {
		return new EMFStoreCommandWithResult<T>() {
			@Override
			protected T doRun() {
				try {
					return callable.call();
					// BEGIN SUPRESS CATCH EXCEPTION
				} catch (final Exception e) {
					// END SUPRESS CATCH EXCEPTION
					// TODO: externalize
					WorkspaceUtil.logException("Exception occurred during command execution.", e); //$NON-NLS-1$
				}
				return null;
			}
		}.run(false);
	}
}