/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * wesendon
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.transaction;

import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.emfstore.client.provider.ESEditingDomainProvider;
import org.eclipse.emf.transaction.TransactionalEditingDomain;
import org.eclipse.emf.transaction.impl.TransactionalEditingDomainImpl;
import org.eclipse.emf.transaction.impl.TransactionalEditingDomainImpl.FactoryImpl;

/**
 * Transactional EditingDomain provider for the EMFStore.
 *
 * @author wesendon
 */
public class TransactionalEditingDomainProvider implements ESEditingDomainProvider {

	private static final String TRANSACTIONAL_EDITINGDOMAIN_ID = "org.eclipse.emf.emfstore.EditingDomain";

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.provider.ESEditingDomainProvider#getEditingDomain(org.eclipse.emf.ecore.resource.ResourceSet)
	 */
	public EditingDomain getEditingDomain(ResourceSet resourceSet) {
		final TransactionalEditingDomain domain = new TransactionalEditingDomainImpl(new ComposedAdapterFactory(
			ComposedAdapterFactory.Descriptor.Registry.INSTANCE), new EMFStoreTransactionalCommandStack(), resourceSet);
		((FactoryImpl) TransactionalEditingDomain.Factory.INSTANCE).mapResourceSet(domain);
		synchronized (TransactionalEditingDomain.Registry.INSTANCE) {
			// only the first workspace's domain is registered under the well-known id; a later workspace, such as
			// a named one in a web application, must not take that id away from it
			if (TransactionalEditingDomain.Registry.INSTANCE.getEditingDomain(TRANSACTIONAL_EDITINGDOMAIN_ID) == null) {
				TransactionalEditingDomain.Registry.INSTANCE.add(TRANSACTIONAL_EDITINGDOMAIN_ID, domain);
				domain.setID(TRANSACTIONAL_EDITINGDOMAIN_ID);
			}
		}
		return domain;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.provider.ESEditingDomainProvider#disposeEditingDomain(org.eclipse.emf.edit.domain.EditingDomain)
	 */
	@Override
	public void disposeEditingDomain(EditingDomain editingDomain) {
		if (!(editingDomain instanceof TransactionalEditingDomain)) {
			return;
		}
		final TransactionalEditingDomain domain = (TransactionalEditingDomain) editingDomain;
		synchronized (TransactionalEditingDomain.Registry.INSTANCE) {
			if (TransactionalEditingDomain.Registry.INSTANCE.getEditingDomain(TRANSACTIONAL_EDITINGDOMAIN_ID) == domain) {
				TransactionalEditingDomain.Registry.INSTANCE.remove(TRANSACTIONAL_EDITINGDOMAIN_ID);
			}
		}
		domain.dispose();
	}

}
