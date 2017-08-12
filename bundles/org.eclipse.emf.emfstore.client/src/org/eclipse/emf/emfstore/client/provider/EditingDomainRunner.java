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

/**
 * @author Owner
 *
 */
public interface EditingDomainRunner {

	public void setEditingDomain(EditingDomain editingDomain);

	public EditingDomain getEditingDomain();

	public void run(final Callable<Void> callable);

	public <T> T runWithResult(final Callable<T> callable);

	public <T extends Exception> void run(final Class<T> exceptionType, final Callable<Void> callable)
		throws T;

	public <T, E extends Exception> T runWithResult(final Class<E> exceptionType, final Callable<T> callable)
		throws E;

	public void runReadOnly(final Callable<Void> callable);

	public <T> T runReadOnlyWithResult(final Callable<T> callable);
}
