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
package org.eclipse.emf.emfstore.internal.client.ui.handlers;

import org.eclipse.emf.emfstore.internal.client.ui.controller.UISaveRevisionController;
import org.eclipse.emf.emfstore.internal.client.ui.views.historybrowserview.HistoryBrowserView;
import org.eclipse.emf.emfstore.internal.server.model.versioning.HistoryInfo;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Saves the model as it was in the selected version to a file.
 */
public class SaveRevisionHandler extends AbstractEMFStoreHandler {

	/**
	 * {@inheritDoc}
	 */
	@Override
	public void handle() {
		final IWorkbenchPart part = HandlerUtil.getActivePart(getEvent());
		if (!(part instanceof HistoryBrowserView)) {
			return;
		}
		new UISaveRevisionController(getShell(), ((HistoryBrowserView) part).getProjectSpace().toAPI(),
			requireSelection(HistoryInfo.class).toAPI().getPrimarySpec()).execute();
	}
}
