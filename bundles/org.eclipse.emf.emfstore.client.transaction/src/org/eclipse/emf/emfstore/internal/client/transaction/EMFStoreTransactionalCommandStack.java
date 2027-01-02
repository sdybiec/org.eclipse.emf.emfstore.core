/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Maximilian Koegel - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.transaction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.command.CompoundCommand;
import org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver;
import org.eclipse.emf.emfstore.client.changetracking.ESCommandStack;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.changeTracking.commands.EMFStoreCommandNotifier;
import org.eclipse.emf.emfstore.internal.client.model.changeTracking.commands.RecordingRollback;
import org.eclipse.emf.emfstore.internal.client.model.util.AbstractEMFStoreCommand;
import org.eclipse.emf.emfstore.internal.client.model.util.CutReferences;
import org.eclipse.emf.emfstore.internal.client.model.util.ExclusiveReader;
import org.eclipse.emf.emfstore.internal.client.model.util.UndoExemptWriter;
import org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;
import org.eclipse.emf.transaction.RecordingCommand;
import org.eclipse.emf.transaction.RollbackException;
import org.eclipse.emf.transaction.Transaction;
import org.eclipse.emf.transaction.TransactionalEditingDomain;
import org.eclipse.emf.transaction.impl.InternalTransaction;

/**
 * Command Stack with additional support for command listing.
 *
 * @author koegel
 */
public class EMFStoreTransactionalCommandStack extends AbstractEMFStoreTransactionalCommandStackImpl implements
	ESCommandStack, ExclusiveReader, UndoHistory.EditableHistory, UndoExemptWriter {

	private Command currentCommand;
	// commands added to the history while EMFStore ran its own work; only touched inside a transaction
	private final List<Command> addedOutsideHistory = new ArrayList<Command>();
	private int outsideHistoryDepth;
	private int saveIndexBeforeOutsideHistory;
	private final EMFStoreCommandNotifier notifier;

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.util.ExclusiveReader#runExclusive(java.util.concurrent.Callable)
	 */
	public <T> T runExclusive(final Callable<T> callable) throws Exception {
		final List<T> result = new ArrayList<T>(1);
		final List<Exception> failure = new ArrayList<Exception>(1);
		getDomain().runExclusive(new Runnable() {
			public void run() {
				try {
					result.add(callable.call());
					// BEGIN SUPRESS CATCH EXCEPTION
				} catch (final Exception e) {
					// END SUPRESS CATCH EXCEPTION
					failure.add(e);
				}
			}
		});
		if (!failure.isEmpty()) {
			throw failure.get(0);
		}
		return result.get(0);
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Inside a write transaction of this thread, the changes run in a nested transaction that keeps no
	 * undo information, so undoing the enclosing command leaves them in place.
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.util.UndoExemptWriter#runWithoutUndo(java.lang.Runnable)
	 */
	public void runWithoutUndo(Runnable changes) {
		final InternalTransaction active = getDomain().getActiveTransaction();
		if (active == null || active.isReadOnly() || active.getOwner() != Thread.currentThread()) {
			changes.run();
			return;
		}
		final Transaction nested;
		try {
			nested = getDomain().startTransaction(false,
				Collections.singletonMap(Transaction.OPTION_NO_UNDO, Boolean.TRUE));
		} catch (final InterruptedException ex) {
			// cannot happen for a transaction nested in this thread's own; keep the interrupt
			Thread.currentThread().interrupt();
			changes.run();
			return;
		}
		boolean done = false;
		try {
			changes.run();
			done = true;
		} finally {
			if (done) {
				try {
					nested.commit();
				} catch (final RollbackException ex) {
					throw new IllegalStateException(ex.getMessage(), ex);
				}
			} else {
				nested.rollback();
			}
		}
	}

	/**
	 * Default Constructor.
	 */
	public EMFStoreTransactionalCommandStack() {
		notifier = new EMFStoreCommandNotifier();
	}

	@Override
	public void execute(final Command command) {
		try {
			if (UndoHistory.isOutsideHistory()) {
				executeOutsideHistory(command);
				return;
			}
			executeInHistory(command);
		} catch (final RecordingRollback rollback) {
			// the transaction has been rolled back: the model and the local changes are as before the command
			throw rollback.rolledBack();
		}
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Throws {@link org.eclipse.emf.emfstore.client.exceptions.ESRecordingFailedException} if EMFStore could not
	 * record the command's changes; the transaction has then been rolled back.
	 */
	@Override
	public void execute(Command command, java.util.Map<?, ?> options) throws InterruptedException, RollbackException {
		try {
			super.execute(command, options);
		} catch (final RecordingRollback rollback) {
			throw rollback.rolledBack();
		}
	}

	private void executeInHistory(final Command command) {
		// handle EMFStore commands
		if (command instanceof AbstractEMFStoreCommand) {
			runEMFStoreCommand((AbstractEMFStoreCommand) command);
			return;
		}
		super.execute(command);
	}

	private void runEMFStoreCommand(final AbstractEMFStoreCommand cmd) {
		// wrap EMFStoreCommands in RecordingCommands
		final RecordingCommand recordingCommand = new RecordingCommand(
			(TransactionalEditingDomain) ESWorkspaceProviderImpl.getInstance().getEditingDomain()) {
			@Override
			protected void doExecute() {
				cmd.execute();
			}
		};
		super.execute(recordingCommand);

		// rethrow runtime exceptions if neccessary
		if (!cmd.shouldIgnoreExceptions() && cmd.getRuntimeException() != null) {
			throw cmd.getRuntimeException();
		}
	}

	@Override
	protected void basicRedo() {
		final Command command = commandList.get(top + 1);
		UndoHistory.commandStarted(command);
		IdEObjectCollectionImpl.beginRestoring();
		try {
			notifier.notifiyListenersAboutStart(command);
			CutReferences.beforeRedo(command);
			redoOfBasicCommandStack();
			rethrowComamndInCaseOfError(command);
			notifier.notifiyListenersAboutCommandCompleted(command);
			RecordingRollback.throwIfFailed();
		} finally {
			IdEObjectCollectionImpl.endRestoring();
			UndoHistory.commandEnded(command);
		}
	}

	@Override
	protected void basicUndo() {
		final Command command = commandList.get(top);
		UndoHistory.commandStarted(command);
		IdEObjectCollectionImpl.beginRestoring();
		try {
			notifier.notifiyListenersAboutStart(command);
			CutReferences.beforeUndo(command);
			undoOfBasicCommandStack();
			rethrowComamndInCaseOfError(command);
			notifier.notifiyListenersAboutCommandCompleted(command);
			RecordingRollback.throwIfFailed();
		} finally {
			IdEObjectCollectionImpl.endRestoring();
			UndoHistory.commandEnded(command);
		}
	}

	private void redoOfBasicCommandStack() {
		final Command command = commandList.get(++top);

		try {
			command.redo();
			mostRecentCommand = command;
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException exception)
		// END SUPRESS CATCH EXCEPTION
		{
			handleError(exception);

			mostRecentCommand = null;

			// Clear the list past the top.
			//
			for (final Iterator<Command> commands = commandList.listIterator(top--); commands.hasNext(); commands
				.remove()) {
				final Command otherCommand = commands.next();
				otherCommand.dispose();
			}
		}

		notifyListeners();
	}

	private void undoOfBasicCommandStack() {
		final Command command = commandList.get(top--);
		try {
			command.undo();
			mostRecentCommand = command;
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException exception)
		// END SUPRESS CATCH EXCEPTION
		{
			handleError(exception);

			mostRecentCommand = null;
			flush();
		}

		notifyListeners();
		// ((BasicCommandStack) this).undo();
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
	 * @see org.eclipse.emf.transaction.impl.AbstractTransactionalCommandStack#basicExecute(org.eclipse.emf.common.command.Command)
	 */
	@Override
	protected void basicExecute(Command command) {
		// Notify about the command started!
		// check if we are already inside of a command, if not then notify.
		final boolean outermost = currentCommand == null;
		if (outermost) {
			RecordingRollback.discardStale();
			currentCommand = command;
			UndoHistory.commandStarted(command);
		}
		try {
			if (outermost) {
				notifier.notifiyListenersAboutStart(command);
			}
			executeAndNotify(command, outermost);
		} finally {
			// whatever escaped, the command has ended: a stale current command would make every later command
			// count as nested, so that EMFStore never sees one complete again
			if (outermost && currentCommand == command) {
				currentCommand = null;
				UndoHistory.commandEnded(command);
			}
		}
	}

	private void executeAndNotify(Command command, boolean outermost) {
		final int topBefore = top;
		final Command lastBefore = topBefore < 0 ? null : commandList.get(topBefore);
		try {
			super.basicExecute(command);
			if (mostRecentCommand == command && top > topBefore && commandList.get(top) == command
				&& (topBefore < 0 || commandList.get(topBefore) == lastBefore)) {
				top = UndoHistory.removeNested(commandList, top, topBefore, command instanceof RecordingCommand);
				if (saveIndex >= top) {
					saveIndex = -2;
				}
			}
			if (UndoHistory.isOutsideHistory() && mostRecentCommand == command) {
				addedOutsideHistory.add(command);
			}
		} catch (final OperationCanceledException e) {
			notifier.notifiyListenersAboutCommandFailed(command, e);
			currentCommand = null;
			if (outermost) {
				UndoHistory.commandEnded(command);
			}
			throw e;
		}
		// Notify someone that the command is done.
		// Check if we are really at the end of the most outer command.
		if (currentCommand == command) {
			try {
				// check again if command was really completed.
				if (mostRecentCommand == command) {
					notifier.notifiyListenersAboutCommandCompleted(command);
				}
				if (command instanceof RecordingCommand) {
					// its undo reverts the whole transaction, with what EMFStore just cut and added
					CutReferences.undoneByCommand(command);
				}
			} finally {
				currentCommand = null;
				UndoHistory.commandEnded(command);
			}
		}
		if (outermost) {
			final RecordingRollback rollback = RecordingRollback.take();
			if (rollback != null) {
				// EMFStore could not record the command's changes: make the transaction roll them back
				removeFromHistory(command);
				throw rollback;
			}
		}
	}

	private void removeFromHistory(Command command) {
		final int index = UndoHistory.indexOf(commandList, command);
		if (index >= 0) {
			commandList.remove(index);
			if (index <= top) {
				top--;
			}
			mostRecentCommand = top >= 0 ? commandList.get(top) : null;
			addedOutsideHistory.remove(command);
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.transaction.impl.TransactionalCommandStackImpl#handleRollback(org.eclipse.emf.common.command.Command,
	 *      org.eclipse.emf.transaction.RollbackException)
	 */
	@Override
	protected void handleRollback(Command command, RollbackException rbe) {
		super.handleRollback(command, rbe);
		Exception exception = null;
		if (rbe != null) {
			if (rbe.getCause() != null && rbe.getCause() instanceof Exception) {
				exception = (Exception) rbe.getCause();
			} else {
				exception = rbe;
			}
		}
		notifier.notifiyListenersAboutCommandFailed(command, exception);
		UndoHistory.commandEnded(command);

		if (currentCommand == command) {
			currentCommand = null;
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

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.util.UndoHistory.EditableHistory#executeOutsideHistory(org.eclipse.emf.common.command.Command)
	 */
	public void executeOutsideHistory(Command command) {
		if (outsideHistoryDepth++ == 0) {
			saveIndexBeforeOutsideHistory = saveIndex;
		}
		try {
			executeInHistory(command);
		} finally {
			final boolean outermost = --outsideHistoryDepth == 0;
			try {
				runExclusive(new Callable<Void>() {
					public Void call() {
						removeAddedOutsideHistory(outermost);
						return null;
					}
				});
				// BEGIN SUPRESS CATCH EXCEPTION
			} catch (final Exception e) {
				// END SUPRESS CATCH EXCEPTION
				// runExclusive was interrupted: edit the history without the lock
				removeAddedOutsideHistory(outermost);
			}
		}
	}

	private void removeAddedOutsideHistory(boolean outermost) {
		boolean removed = false;
		for (final Command added : addedOutsideHistory) {
			int index = UndoHistory.indexOf(commandList, added);
			if (index < 0) {
				// TED replaced it by a compound of it and its triggers
				for (int i = 0; i < commandList.size(); i++) {
					final Command candidate = commandList.get(i);
					if (candidate instanceof CompoundCommand
						&& UndoHistory.indexOf(((CompoundCommand) candidate).getCommandList(), added) >= 0) {
						index = i;
						break;
					}
				}
			}
			if (index >= 0) {
				commandList.remove(index);
				if (index <= top) {
					top--;
				}
				removed = true;
			}
		}
		addedOutsideHistory.clear();
		if (removed) {
			mostRecentCommand = top >= 0 ? commandList.get(top) : null;
			if (outermost) {
				saveIndex = saveIndexBeforeOutsideHistory;
			}
			notifyListeners();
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
		saveIndexBeforeOutsideHistory = UndoHistory.shiftSaveIndex(saveIndexBeforeOutsideHistory, index + 1);
		notifyListeners();
		return index + 1;
	}
}
