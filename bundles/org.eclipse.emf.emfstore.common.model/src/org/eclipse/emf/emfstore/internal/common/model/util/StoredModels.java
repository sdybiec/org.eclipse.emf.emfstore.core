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
package org.eclipse.emf.emfstore.internal.common.model.util;

import java.text.MessageFormat;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.ClassNotFoundException;
import org.eclipse.emf.ecore.xmi.FeatureNotFoundException;
import org.eclipse.emf.ecore.xmi.PackageNotFoundException;

/**
 * EMFStore's own models, in which servers and clients store and send data. Their nsURIs are the version of the format: a
 * change that older data doesn't fit gets new ones. So data with an nsURI, a class or a feature that this version
 * doesn't know comes from a newer one.
 */
public final class StoredModels {

	private static final String NS_URI_PREFIX = "http://eclipse.org/emf/emfstore/"; //$NON-NLS-1$

	private StoredModels() {
	}

	/**
	 * @param nsUri an nsURI
	 * @return whether it is of one of EMFStore's own models, in any version
	 */
	public static boolean isStoredModel(String nsUri) {
		return nsUri != null && nsUri.startsWith(NS_URI_PREFIX);
	}

	/**
	 * Explains why data can't be read, if it comes from a newer version of EMFStore.
	 *
	 * @param failure what was thrown
	 * @return the explanation, or <code>null</code> if something else is wrong
	 */
	public static String explainNewer(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof PackageNotFoundException) {
				return explainNewer(((PackageNotFoundException) cause).uri());
			}
			if (cause instanceof ClassNotFoundException && ((ClassNotFoundException) cause).getFactory() != null) {
				return explainNewer(((ClassNotFoundException) cause).getFactory().getEPackage(),
					((ClassNotFoundException) cause).getName());
			}
			if (cause instanceof FeatureNotFoundException && ((FeatureNotFoundException) cause).getObject() != null) {
				final EClass owner = ((FeatureNotFoundException) cause).getObject().eClass();
				return explainNewer(owner.getEPackage(),
					owner.getName() + '.' + ((FeatureNotFoundException) cause).getName());
			}
			if (cause.getCause() == cause) {
				break;
			}
		}
		return null;
	}

	/**
	 * @param nsUri the nsURI of a package that isn't known
	 * @return the explanation, or <code>null</code> if it isn't one of EMFStore's own models
	 */
	public static String explainNewer(String nsUri) {
		return isStoredModel(nsUri) ? message(nsUri) : null;
	}

	private static String explainNewer(EPackage ePackage, String name) {
		return ePackage != null && isStoredModel(ePackage.getNsURI()) ? message(name + " in " + ePackage.getNsURI()) //$NON-NLS-1$
			: null;
	}

	private static String message(String unknown) {
		return MessageFormat.format("The data comes from a newer version of EMFStore: this one doesn''t know {0}.", //$NON-NLS-1$
			unknown);
	}
}
