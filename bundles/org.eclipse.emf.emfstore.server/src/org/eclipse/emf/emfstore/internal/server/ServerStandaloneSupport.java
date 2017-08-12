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
package org.eclipse.emf.emfstore.internal.server;

import java.util.LinkedHashMap;

import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.emfstore.common.ClientStandaloneSupport;
import org.eclipse.emf.emfstore.internal.common.ResourceFactoryRegistry;

/**
 * @author Owner
 *
 */
public class ServerStandaloneSupport {

	private static String VERSION_ID = "1.7.0"; //$NON-NLS-1$
	private static Boolean isRunningInOSGI;

	public static boolean isRunningInOSGI() {
		if (isRunningInOSGI == null) {
			boolean result = false;
			try {
				result = Platform.isRunning();
			} catch (final Throwable exception) {
				// Assume that we aren't running.
			}
			isRunningInOSGI = result;
		}
		return isRunningInOSGI;
	}

	public static String getServerVersion() {
		return VERSION_ID;
	}

	public static void log(String message) {
		System.out.println(message);
	}

	public static ResourceSet createResourceSet() {
		final ResourceSetImpl oneResourceSet = new ResourceSetImpl();
		if (!ClientStandaloneSupport.isRunningInOSGI()) {
			oneResourceSet.setResourceFactoryRegistry(new ResourceFactoryRegistry());
			oneResourceSet.setURIResourceMap(new LinkedHashMap<URI, Resource>());
			// oneResourceSet.getLoadOptions().putAll(ModelUtil.getResourceLoadOptions());
			// new StandaloneProjectMap().initializeResourceSet(oneResourceSet);
		}
		return oneResourceSet;
	}
}
