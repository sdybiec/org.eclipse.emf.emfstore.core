/*******************************************************************************
 * Copyright (c) 2011-2022 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Owner - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model;

/**
 * @author Owner
 *
 */
public interface IProjectSpaceProvider {
	ProjectSpace getProjectSpace();

	void setProjectSpace(ProjectSpace projectSpace);
}
