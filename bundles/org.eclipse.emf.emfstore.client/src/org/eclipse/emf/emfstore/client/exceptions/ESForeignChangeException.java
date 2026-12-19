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
package org.eclipse.emf.emfstore.client.exceptions;

import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * An update stopped because code other than EMFStore changed the model while EMFStore applied
 * operations, typically a listener that changed the model in response to a notification. Such a
 * change is neither recorded nor on the server, so the update would otherwise have ended in a
 * checksum error. The update has been rolled back, local changes included.
 *
 * <p>
 * Move the listener's work out of the update: make a derived feature transient, or queue a change
 * that must be shared with {@link org.eclipse.emf.emfstore.client.ESLocalProject#runAfterIncomingChanges
 * runAfterIncomingChanges}.
 * </p>
 *
 * @since 1.10
 */
public class ESForeignChangeException extends ESException {

	private static final long serialVersionUID = 1L;

	private final String changedBy;
	private final String changedElement;
	private final String changedFeature;
	private final String step;
	private final int changeCount;

	/**
	 * Constructor.
	 *
	 * @param message the message
	 * @param changedBy the class of the code that made the first such change, or {@code null} if unknown
	 * @param changedElement a description of the element changed first
	 * @param changedFeature the name of the feature changed first, or {@code null}
	 * @param step the step of the update during which the first change was made
	 * @param changeCount how many such changes were made
	 * @param cause the stack at the first change, or {@code null}
	 */
	public ESForeignChangeException(String message, String changedBy, String changedElement,
		String changedFeature, String step, int changeCount, Throwable cause) {
		super(message, cause);
		this.changedBy = changedBy;
		this.changedElement = changedElement;
		this.changedFeature = changedFeature;
		this.step = step;
		this.changeCount = changeCount;
	}

	/**
	 * @return the fully qualified name of the class that made the first change, or {@code null} if
	 *         it could not be found on the stack
	 */
	public String getChangedBy() {
		return changedBy;
	}

	/**
	 * @return a description of the element changed first
	 */
	public String getChangedElement() {
		return changedElement;
	}

	/**
	 * @return the name of the feature changed first, or {@code null}
	 */
	public String getChangedFeature() {
		return changedFeature;
	}

	/**
	 * @return the step of the update during which the first change was made
	 */
	public String getStep() {
		return step;
	}

	/**
	 * @return how many changes the update saw that it did not make
	 */
	public int getChangeCount() {
		return changeCount;
	}
}
