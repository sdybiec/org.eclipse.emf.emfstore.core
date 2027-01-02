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
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.emf.common.command.AbortExecutionException;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver;
import org.eclipse.emf.emfstore.client.changetracking.ESCommandStack;
import org.eclipse.emf.emfstore.internal.client.model.util.AbstractEMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.CutReferences;
import org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;

/**
 * Basic Command Stack for EMFStore. Allows tracking of command start and end.
 *
 * @author koegel
 */
public class EMFStoreBasicCommandStack extends BasicCommandStack implements ESCommandStack,
	UndoHistory.EditableHistory {

	private final EMFStoreCommandNotifier notifier;

	/**
	 * The outermost command running on each thread. Commands of different project spaces may run on different
	 * threads at once, so this is per thread.
	 */
	private final ThreadLocal<Command> currentCommand = new ThreadLocal<Command>();

	/**
	 * While a command runs outside the history on a thread, the commands that thread added to the list, so that
	 * exactly those are taken back out, and never a command another thread added meanwhile.
	 */
	private final ThreadLocal<List<Command>> addedOutsideHistory = new ThreadLocal<List<Command>>();
	/*
	 * One command at a time, as a transactional editing domain allows one write transaction at a time. All
	 * project spaces of a workspace share this stack, and every project space's operation recorder reacts
	 * to every command's start and end: two commands at once on different threads would mix up the
	 * recorders, and an update in one project space could lose the ids reserved for incoming elements.
	 */
	private final ReentrantLock lock = new ReentrantLock();

	/**
	 * Default constructor.
	 */
	public EMFStoreBasicCommandStack() {
		super();
		notifier = new EMFStoreCommandNotifier();
	}

	@Override
	protected void handleError(Exception exception) {
		super.handleError(exception);
		final Command command = currentCommand.get();
		notifier.notifiyListenersAboutCommandFailed(command, exception);
		UndoHistory.commandEnded(command);
		currentCommand.remove();
	}

	@Override
	public void undo() {
		lock.lock();
		try {
			undoLocked();
		} finally {
			lock.unlock();
		}
	}

	private void undoLocked() {
		if (canUndo()) {
			final Command command = commandList.get(top);
			UndoHistory.commandStarted(command);
			IdEObjectCollectionImpl.beginRestoring();
			try {
				notifier.notifiyListenersAboutStart(command);
				CutReferences.beforeUndo(command);
				super.undo();
				rethrowComamndInCaseOfError(command);
				notifier.notifiyListenersAboutCommandCompleted(command);
				RecordingRollback.throwIfFailed();
			} finally {
				IdEObjectCollectionImpl.endRestoring();
				UndoHistory.commandEnded(command);
			}
		}
	}

	@Override
	public void redo() {
		lock.lock();
		try {
			redoLocked();
		} finally {
			lock.unlock();
		}
	}

	private void redoLocked() {
		if (canRedo()) {
			final Command command = commandList.get(top + 1);
			UndoHistory.commandStarted(command);
			IdEObjectCollectionImpl.beginRestoring();
			try {
				notifier.notifiyListenersAboutStart(command);
				CutReferences.beforeRedo(command);
				super.redo();
				rethrowComamndInCaseOfError(command);
				notifier.notifiyListenersAboutCommandCompleted(command);
				RecordingRollback.throwIfFailed();
			} finally {
				IdEObjectCollectionImpl.endRestoring();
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
		lock.lock();
		try {
			executeInHistoryLocked(command);
		} finally {
			lock.unlock();
		}
	}

	private void executeInHistoryLocked(Command command) {
		final boolean outermost = currentCommand.get() == null;
		if (outermost) {
			RecordingRollback.discardStale();
			currentCommand.set(command);
			UndoHistory.commandStarted(command);
		}
		try {
			if (outermost) {
				notifier.notifiyListenersAboutStart(command);
			}
			final boolean completed = basicExecute(command);

			rethrowComamndInCaseOfError(command);

			if (currentCommand.get() == command) {
				// check again if command was really completed.
				if (completed) {
					notifier.notifiyListenersAboutCommandCompleted(command);
				}
				currentCommand.remove();
			}
		} finally {
			if (outermost) {
				// whatever escaped, the command has ended: a stale current command would make every later
				// command count as nested, so that EMFStore never sees one complete again
				if (currentCommand.get() == command) {
					currentCommand.remove();
				}
				UndoHistory.commandEnded(command);
			}
		}
		if (outermost) {
			// this stack cannot roll the command back: the project keeps the unrecorded changes and is blocked
			RecordingRollback.throwIfFailed();
		}
	}

	/**
	 * Does what {@link BasicCommandStack#execute(Command)} does, but changes the command list under this stack's
	 * lock: the command itself runs unlocked, as before, and commands of different project spaces may run on
	 * different threads at once.
	 *
	 * @return whether the command ran and was recorded
	 */
	private boolean basicExecute(Command command) {
		if (command == null) {
			return false;
		}
		if (!command.canExecute()) {
			command.dispose();
			return false;
		}
		// only this thread changes the history until the outermost command ends
		final int topBefore = top;
		final Command lastBefore = topBefore < 0 ? null : commandList.get(topBefore);
		try {
			command.execute();
		} catch (final AbortExecutionException exception) {
			command.dispose();
			return false;
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException exception) {
			// END SUPRESS CATCH EXCEPTION
			handleError(exception);
			synchronized (this) {
				mostRecentCommand = null;
			}
			command.dispose();
			notifyListeners();
			return false;
		}
		synchronized (this) {
			for (final Iterator<Command> redo = commandList.listIterator(top + 1); redo.hasNext();) {
				final Command undone = redo.next();
				redo.remove();
				undone.dispose();
			}
			mostRecentCommand = command;
			commandList.add(command);
			++top;
			if (topBefore < 0 || topBefore < top && commandList.get(topBefore) == lastBefore) {
				top = UndoHistory.removeNested(commandList, top, topBefore, false);
			}
			if (saveIndex >= top) {
				// the save point was in the redo part just cleared: it can no longer be reached
				saveIndex = -2;
			}
			final List<Command> added = addedOutsideHistory.get();
			if (added != null) {
				added.add(command);
			}
		}
		notifyListeners();
		return true;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory.EditableHistory#executeOutsideHistory(org.eclipse.emf.common.command.Command)
	 */
	public void executeOutsideHistory(Command command) {
		final List<Command> outer = addedOutsideHistory.get();
		if (outer != null) {
			// nested: the outermost call takes everything back out
			executeInHistory(command);
			return;
		}
		final List<Command> added = new ArrayList<Command>();
		final int saveIndexBefore;
		synchronized (this) {
			saveIndexBefore = saveIndex;
		}
		addedOutsideHistory.set(added);
		try {
			executeInHistory(command);
		} finally {
			addedOutsideHistory.remove();
			boolean removed = false;
			synchronized (this) {
				for (final Command addedCommand : added) {
					final int index = UndoHistory.indexOf(commandList, addedCommand);
					if (index >= 0) {
						commandList.remove(index);
						if (index <= top) {
							top--;
						}
						removed = true;
					}
				}
				if (removed) {
					saveIndex = saveIndexBefore;
					mostRecentCommand = top >= 0 ? commandList.get(top) : null;
				}
			}
			if (removed) {
				notifyListeners();
			}
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory.EditableHistory#getUndoableCommands()
	 */
	public synchronized List<Command> getUndoableCommands() {
		return new ArrayList<Command>(commandList.subList(0, top + 1));
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory.EditableHistory#truncateThrough(org.eclipse.emf.common.command.Command)
	 */
	public int truncateThrough(Command command) {
		final int removed;
		synchronized (this) {
			final int index = UndoHistory.indexOf(commandList, command);
			if (index < 0 || index > top) {
				return 0;
			}
			commandList.subList(0, index + 1).clear();
			top -= index + 1;
			saveIndex = UndoHistory.shiftSaveIndex(saveIndex, index + 1);
			removed = index + 1;
		}
		notifyListeners();
		return removed;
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
