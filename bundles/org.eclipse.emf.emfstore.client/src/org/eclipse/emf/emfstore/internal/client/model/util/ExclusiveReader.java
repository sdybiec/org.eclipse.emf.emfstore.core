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
package org.eclipse.emf.emfstore.internal.client.model.util;

import java.util.concurrent.Callable;

/**
 * Implemented by a command stack whose editing domain can run code that only reads the model in
 * a read-only transaction: no command is executed or added to the undo history, and no change
 * notifications are sent to command stack or resource set listeners.
 *
 * <p>
 * {@link org.eclipse.emf.emfstore.client.util.RunESCommand#runReadOnly(Callable)} uses it when the
 * workspace's command stack implements it, and otherwise calls the code directly.
 * </p>
 */
public interface ExclusiveReader {

	/**
	 * Runs the callable in a read-only transaction, waiting for any write transaction of another
	 * thread to finish first.
	 *
	 * @param callable the code to run; it must not change the model
	 * @param <T> the result type
	 * @return the callable's result
	 * @throws InterruptedException if the thread is interrupted while waiting for the transaction
	 * @throws Exception whatever the callable throws
	 */
	<T> T runExclusive(Callable<T> callable) throws Exception;
}
