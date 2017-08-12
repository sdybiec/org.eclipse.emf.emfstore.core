/*******************************************************************************
 * Copyright (c) 2011-2016 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Owner - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.transaction;

import java.util.concurrent.Callable;

import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.emfstore.client.provider.DefaultEditingDomainRunner;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.transaction.RunnableWithResult;
import org.eclipse.emf.transaction.TransactionalEditingDomain;

/**
 * @author Owner
 *
 */
public class TransactionalEditingDomainRunner extends DefaultEditingDomainRunner {
	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.provider.DefaultEditingDomainRunner#runReadOnly(java.util.concurrent.Callable)
	 */
	@Override
	public void runReadOnly(final Callable<Void> callable) {
		final EditingDomain editingDomain = getEditingDomain();
		if (editingDomain instanceof TransactionalEditingDomain) {
			final TransactionalEditingDomain transactionalEditingDomain = (TransactionalEditingDomain) editingDomain;
			try {
				transactionalEditingDomain.runExclusive(new Runnable() {

					public void run() {
						try {
							callable.call();
						} catch (final Exception ex) {
							WorkspaceUtil.logException("Exception occurred during command execution.", ex); //$NON-NLS-1$
						}
					}

				});
			} catch (final InterruptedException ex) {
				WorkspaceUtil.logException("Exception occurred during command execution.", ex); //$NON-NLS-1$
			}
		} else {
			super.runReadOnly(callable);
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.provider.DefaultEditingDomainRunner#runReadOnlyWithResult(java.util.concurrent.Callable)
	 */
	@SuppressWarnings("unchecked")
	@Override
	public <T> T runReadOnlyWithResult(final Callable<T> callable) {
		T result;
		final EditingDomain editingDomain = getEditingDomain();
		if (editingDomain instanceof TransactionalEditingDomain) {
			final TransactionalEditingDomain transactionalEditingDomain = (TransactionalEditingDomain) editingDomain;

			final RunnableWithResult<T> runnableWithResult = new RunnableWithResult.Impl<T>() {

				public void run() {
					try {
						final T result = callable.call();
						setResult(result);
					} catch (final Exception ex) {
						WorkspaceUtil.logException("Exception occurred during command execution.", ex); //$NON-NLS-1$
					}
				}

			};
			try {
				result = (T) transactionalEditingDomain.runExclusive(runnableWithResult);
			} catch (final InterruptedException ex) {
				WorkspaceUtil.logException("Exception occurred during command execution.", ex); //$NON-NLS-1$
				result = null;
			}

		} else {
			WorkspaceUtil.log(
				"Expected TransactionalEditingDomain to run read-only transaction, but found " //$NON-NLS-1$
					+ editingDomain.getClass().getName() + " instead. Defaulting to use write transaction.", //$NON-NLS-1$
				0);
			result = super.runReadOnlyWithResult(callable);
		}
		return result;
	}
}
