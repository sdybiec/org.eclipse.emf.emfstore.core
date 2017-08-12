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

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;

import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.emfstore.client.provider.DefaultEditingDomainRunner;
import org.eclipse.emf.emfstore.client.provider.ESEditingDomainRunnerProvider;
import org.eclipse.emf.emfstore.client.provider.EditingDomainRunner;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPoint;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;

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
			final EditingDomain editingDomain = ESWorkspaceProviderImpl.getInstance().getEditingDomain();
			return getEditingDomainRunner(editingDomain).runWithResult(exceptionType, callable);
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
			final EditingDomain editingDomain = ESWorkspaceProviderImpl.getInstance().getEditingDomain();
			getEditingDomainRunner(editingDomain).run(exceptionType, callable);
		}
	}

	/**
	 * Executes the given {@link Callable} and returns the result.
	 *
	 * @param callable
	 *            the callable to be executed
	 */
	public static void run(final Callable<Void> callable) {
		final EditingDomain editingDomain = ESWorkspaceProviderImpl.getInstance().getEditingDomain();
		getEditingDomainRunner(editingDomain).run(callable);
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
		final EditingDomain editingDomain = ESWorkspaceProviderImpl.getInstance().getEditingDomain();
		return getEditingDomainRunner(editingDomain).runWithResult(callable);
	}

	/**
	 * Executes the given {@link Callable} and returns the result.
	 *
	 * @param callable
	 *            the callable to be executed
	 */
	public static void runReadOnly(final Callable<Void> callable) {
		final EditingDomain editingDomain = ESWorkspaceProviderImpl.getInstance().getEditingDomain();
		getEditingDomainRunner(editingDomain).runReadOnly(callable);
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
	public static <T> T runReadOnlyWithResult(final Callable<T> callable) {
		final EditingDomain editingDomain = ESWorkspaceProviderImpl.getInstance().getEditingDomain();
		return getEditingDomainRunner(editingDomain).runReadOnlyWithResult(callable);
	}

	private static Map<EditingDomain, EditingDomainRunner> editingDomainRunnerMap = new HashMap<EditingDomain, EditingDomainRunner>();

	private static EditingDomainRunner getEditingDomainRunner(EditingDomain editingDomain) {
		EditingDomainRunner editingDomainRunner = editingDomainRunnerMap.get(editingDomain);
		if (editingDomainRunner == null) {
			editingDomainRunner = createEditingDomainRunner(editingDomain);
			editingDomainRunnerMap.put(editingDomain, editingDomainRunner);
		}
		return editingDomainRunner;
	}

	private static EditingDomainRunner createEditingDomainRunner(EditingDomain editingDomain) {
		final ESEditingDomainRunnerProvider domainRunnerProvider = getDomainRunnerProvider();
		if (domainRunnerProvider != null) {
			final EditingDomainRunner editingDomainRunner = domainRunnerProvider.getEditingDomainRunner(editingDomain);
			editingDomainRunner.setEditingDomain(editingDomain);
			return editingDomainRunner;
		}

		return new DefaultEditingDomainRunner();
	}

	private static ESEditingDomainRunnerProvider getDomainRunnerProvider() {
		return new ESExtensionPoint("org.eclipse.emf.emfstore.client.editingDomainRunnerProvider") //$NON-NLS-1$
			.getClass("class", //$NON-NLS-1$
				ESEditingDomainRunnerProvider.class);
	}
}