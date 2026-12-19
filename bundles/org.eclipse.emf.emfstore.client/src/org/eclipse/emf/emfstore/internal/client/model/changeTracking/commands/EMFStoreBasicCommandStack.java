/*******************************************************************************
 * Copyright (c) 2008-2014 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Maximilian Koegel - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.model.changeTracking.commands;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver;
import org.eclipse.emf.emfstore.client.changetracking.ESCommandStack;
import org.eclipse.emf.emfstore.internal.client.model.util.AbstractEMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory;

/**
 * Basic Command Stack for EMFStore. Allows tracking of command start and end.
 *
 * @author koegel
 */
public class EMFStoreBasicCommandStack extends BasicCommandStack implements ESCommandStack,
	UndoHistory.EditableHistory {

	private final EMFStoreCommandNotifier notifier;
	private Command currentCommand;

	/**
	 * Default constructor.
	 */
	public EMFStoreBasicCommandStack() {
		super();
		notifier = new EMFStoreCommandNotifier();
	}

	@Override
	protected void handleError(Exception exception) {
		notifier.notifiyListenersAboutCommandFailed(currentCommand, exception);
		UndoHistory.commandEnded(currentCommand);
		currentCommand = null;
	}

	@Override
	public void undo() {
		if (canUndo()) {
			final Command command = commandList.get(top);
			UndoHistory.commandStarted(command);
			try {
				notifier.notifiyListenersAboutStart(command);
				super.undo();
				rethrowComamndInCaseOfError(command);
				notifier.notifiyListenersAboutCommandCompleted(command);
			} finally {
				UndoHistory.commandEnded(command);
			}
		}
	}

	@Override
	public void redo() {
		if (canRedo()) {
			final Command command = commandList.get(top + 1);
			UndoHistory.commandStarted(command);
			try {
				notifier.notifiyListenersAboutStart(command);
				super.redo();
				rethrowComamndInCaseOfError(command);
				notifier.notifiyListenersAboutCommandCompleted(command);
			} finally {
				UndoHistory.commandEnded(command);
			}
		}
	}

	@Override
	public void execute(Command command) {
		if (UndoHistory.isOutsideHistory()) {
			executeOutsideHistory(command);
			return;
		}
		executeInHistory(command);
	}

	private void executeInHistory(Command command) {
		final boolean outermost = currentCommand == null;
		if (outermost) {
			currentCommand = command;
			UndoHistory.commandStarted(command);
			notifier.notifiyListenersAboutStart(command);
		}
		try {
			super.execute(command);

			rethrowComamndInCaseOfError(command);

			if (currentCommand == command) {
				// check again if command was really completed.
				if (mostRecentCommand == command) {
					notifier.notifiyListenersAboutCommandCompleted(command);
				}
				currentCommand = null;
			}
		} finally {
			if (outermost) {
				UndoHistory.commandEnded(command);
			}
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory.EditableHistory#executeOutsideHistory(org.eclipse.emf.common.command.Command)
	 */
	public void executeOutsideHistory(Command command) {
		final List<Command> before = new ArrayList<Command>(commandList);
		final int saveIndexBefore = saveIndex;
		try {
			executeInHistory(command);
		} finally {
			final int sizeAfter = commandList.size();
			top = UndoHistory.removeAdded(commandList, before, top);
			if (commandList.size() != sizeAfter) {
				saveIndex = saveIndexBefore;
				mostRecentCommand = top >= 0 ? commandList.get(top) : null;
				notifyListeners();
			}
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory.EditableHistory#getUndoableCommands()
	 */
	public List<Command> getUndoableCommands() {
		return new ArrayList<Command>(commandList.subList(0, top + 1));
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory.EditableHistory#truncateThrough(org.eclipse.emf.common.command.Command)
	 */
	public int truncateThrough(Command command) {
		final int index = UndoHistory.indexOf(commandList, command);
		if (index < 0 || index > top) {
			return 0;
		}
		commandList.subList(0, index + 1).clear();
		top -= index + 1;
		saveIndex = UndoHistory.shiftSaveIndex(saveIndex, index + 1);
		notifyListeners();
		return index + 1;
	}

	private void rethrowComamndInCaseOfError(Command command) {
		// handle EMFStore commands
		if (command instanceof AbstractEMFStoreCommand) {
			final AbstractEMFStoreCommand emfStoreCmd = (AbstractEMFStoreCommand) command;

			// rethrow runtime exceptions if neccessary
			if (!emfStoreCmd.shouldIgnoreExceptions() && emfStoreCmd.getRuntimeException() != null) {
				throw emfStoreCmd.getRuntimeException();
			}
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.changetracking.ESCommandStack#addCommandStackObserver(org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver)
	 */
	public void addCommandStackObserver(ESCommandObserver observer) {
		notifier.addCommandStackObserver(observer);
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.changetracking.ESCommandStack#removeCommandStackObserver(org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver)
	 */
	public void removeCommandStackObserver(ESCommandObserver observer) {
		notifier.removeCommandStackObserver(observer);
	}

}
