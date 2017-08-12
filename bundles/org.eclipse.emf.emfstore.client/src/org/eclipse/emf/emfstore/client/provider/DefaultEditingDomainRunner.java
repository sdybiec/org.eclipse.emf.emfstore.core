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
package org.eclipse.emf.emfstore.client.provider;

import java.util.concurrent.Callable;

import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommandWithException;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommandWithResult;
import org.eclipse.emf.emfstore.internal.client.model.util.EMFStoreCommandWithResultAndException;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;

/**
 * EMFStore's default runner uses EMF commands for all run methods.
 *
 * @author Owner
 *
 */
public class DefaultEditingDomainRunner implements EditingDomainRunner {

	EditingDomain editingDomain;

	public void run(final Callable<Void> callable) {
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

	public <T> T runWithResult(final Callable<T> callable) {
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

	public void runReadOnly(final Callable<Void> callable) {
		run(callable);
	}

	public <T> T runReadOnlyWithResult(final Callable<T> callable) {
		return runWithResult(callable);
	}

	public <T extends Exception> void run(final Class<T> exceptionType, final Callable<Void> callable) throws T {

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

	public <T, E extends Exception> T runWithResult(final Class<E> exceptionType, final Callable<T> callable) throws E {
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

	public EditingDomain getEditingDomain() {
		return editingDomain;
	}

	public void setEditingDomain(EditingDomain editingDomain) {
		this.editingDomain = editingDomain;
	}

}
