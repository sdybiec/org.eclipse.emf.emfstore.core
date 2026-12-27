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
package org.eclipse.emf.emfstore.internal.client.model.impl.api;

import java.text.MessageFormat;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.emf.emfstore.client.ESWorkspaceHandle;
import org.eclipse.emf.emfstore.client.ESWorkspaceScope;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.WorkspaceLocator;

/**
 * Holds a named workspace.
 */
public final class ESWorkspaceHandleImpl implements ESWorkspaceHandle {

	private final String name;
	private final ESWorkspaceProviderImpl provider;
	private final AtomicBoolean closed = new AtomicBoolean();

	private ESWorkspaceHandleImpl(String name, ESWorkspaceProviderImpl provider) {
		this.name = name;
		this.provider = provider;
	}

	/**
	 * Opens a named workspace.
	 *
	 * @param name the name
	 * @return the handle that keeps it open
	 */
	public static ESWorkspaceHandle open(String name) {
		if (name == null || name.isEmpty()) {
			throw new IllegalArgumentException("A workspace needs a name"); //$NON-NLS-1$
		}
		while (true) {
			final ESWorkspaceProviderImpl provider = WorkspaceLocator.getWorkspaceById(name).retain();
			if (!provider.isDisposed()) {
				return new ESWorkspaceHandleImpl(name, provider);
			}
			// it was disposed as unused just before this session held it
			provider.release();
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESWorkspaceHandle#getName()
	 */
	public String getName() {
		return name;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESWorkspaceHandle#bind()
	 */
	public ESWorkspaceScope bind() {
		if (closed.get()) {
			throw new IllegalStateException(MessageFormat.format("The workspace {0} is closed", name)); //$NON-NLS-1$
		}
		return ESWorkspaceProviderImpl.bind(provider);
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.ESWorkspaceHandle#close()
	 */
	public void close() {
		if (closed.compareAndSet(false, true)) {
			provider.release();
		}
	}
}
