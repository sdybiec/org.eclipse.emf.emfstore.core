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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.command.CommandWrapper;
import org.eclipse.emf.common.command.CompoundCommand;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.edit.command.ChangeCommand;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;

/**
 * Keeps the user's undo history meaningful across sync.
 * <p>
 * Two parts:
 * <ul>
 * <li><b>Commands EMFStore runs itself stay out of the history.</b> While a server call is in progress on a thread
 * ({@link #enterServerCall()}), every command executed on that thread (applying an update, finishing a commit,
 * storing a login) is taken back out of the command stack once it has run. Otherwise such a command, which cannot be
 * undone, would block the undo of everything below it, and under TED, which wraps it in an undoable recording
 * command, an undo would roll back the sync itself.</li>
 * <li><b>Each user command remembers what it touched</b>: the model elements, by id, and the objects behind them,
 * taken from the operations EMFStore records for it. After an update brings in changes,
 * {@link #findStale(CommandStack, ProjectSpace, Set)} names the commands whose undo is no longer safe, and the
 * history is cut through the oldest of them.</li>
 * </ul>
 */
public final class UndoHistory {

	/**
	 * A command stack whose history EMFStore can edit.
	 */
	public interface EditableHistory {

		/**
		 * @return the commands that can be undone, oldest first
		 */
		List<Command> getUndoableCommands();

		/**
		 * Removes the given command and every older one from the undo history.
		 *
		 * @param command a command in the undo history
		 * @return the number of commands removed
		 */
		int truncateThrough(Command command);

		/**
		 * Runs the given command, then takes every command it added back out of the history, and restores the
		 * stack's save point.
		 *
		 * @param command the command
		 */
		void executeOutsideHistory(Command command);
	}

	private static final ThreadLocal<int[]> SERVER_CALL_DEPTH = new ThreadLocal<int[]>() {
		@Override
		protected int[] initialValue() {
			return new int[1];
		}
	};

	private static final Map<Command, Footprint> FOOTPRINTS = Collections
		.synchronizedMap(new WeakHashMap<Command, Footprint>());

	private static final ThreadLocal<List<Command>> CURRENT_COMMAND = new ThreadLocal<List<Command>>() {
		@Override
		protected List<Command> initialValue() {
			return new ArrayList<Command>();
		}
	};

	private UndoHistory() {
		// static only
	}

	/**
	 * Marks the start of a server call on this thread: commands run until the matching {@link #exitServerCall()}
	 * are kept out of the undo history.
	 */
	public static void enterServerCall() {
		SERVER_CALL_DEPTH.get()[0]++;
	}

	/**
	 * Marks the end of a server call on this thread.
	 */
	public static void exitServerCall() {
		final int[] depth = SERVER_CALL_DEPTH.get();
		if (depth[0] > 0) {
			depth[0]--;
		}
	}

	/**
	 * @return whether commands run now on this thread are kept out of the undo history
	 */
	public static boolean isOutsideHistory() {
		return SERVER_CALL_DEPTH.get()[0] > 0;
	}

	/**
	 * Called when the command stack starts running a command, its undo or its redo.
	 *
	 * @param command the command
	 */
	public static void commandStarted(Command command) {
		CURRENT_COMMAND.get().add(command);
	}

	/**
	 * Called when the command stack has finished running a command, its undo or its redo, or the command failed.
	 *
	 * @param command the command
	 */
	public static void commandEnded(Command command) {
		final List<Command> running = CURRENT_COMMAND.get();
		final int index = running.lastIndexOf(command);
		if (index >= 0) {
			running.subList(index, running.size()).clear();
		}
	}

	/**
	 * Attributes operations EMFStore has just recorded to the outermost command running on this thread.
	 *
	 * @param projectSpace the project space the operations were recorded in
	 * @param operations the operations
	 */
	public static void operationsRecorded(ProjectSpace projectSpace, List<? extends AbstractOperation> operations) {
		final List<Command> running = CURRENT_COMMAND.get();
		if (running.isEmpty() || isOutsideHistory()) {
			return;
		}
		final Command command = running.get(0);
		Footprint footprint;
		synchronized (FOOTPRINTS) {
			footprint = FOOTPRINTS.get(command);
			if (footprint == null) {
				footprint = new Footprint();
				FOOTPRINTS.put(command, footprint);
			}
		}
		final Project project = projectSpace.getProject();
		for (final AbstractOperation operation : operations) {
			for (final ModelElementId id : operation.getAllInvolvedModelElements()) {
				footprint.touched(projectSpace, id.getId(), project.getModelElement(id));
			}
		}
	}

	/**
	 * Collects the ids of all model elements the given operations involve.
	 *
	 * @param operations the operations
	 * @param ids where to add the ids
	 */
	public static void collectInvolvedIds(Iterable<AbstractOperation> operations, Set<String> ids) {
		for (final AbstractOperation operation : operations) {
			for (final ModelElementId id : operation.getAllInvolvedModelElements()) {
				ids.add(id.getId());
			}
		}
	}

	/**
	 * Collects the ids of the model elements, including contained ones, that the given operations create or delete.
	 * When an update takes local changes back and applies them again, these elements come back as new objects.
	 *
	 * @param operations the operations
	 * @param ids where to add the ids
	 */
	public static void collectCreatedOrDeletedIds(Iterable<AbstractOperation> operations, Set<String> ids) {
		for (final AbstractOperation operation : operations) {
			if (operation instanceof CompositeOperation) {
				collectCreatedOrDeletedIds(
					new ArrayList<AbstractOperation>(((CompositeOperation) operation).getSubOperations()), ids);
			} else if (operation instanceof CreateDeleteOperation) {
				final CreateDeleteOperation createDelete = (CreateDeleteOperation) operation;
				ids.add(createDelete.getModelElementId().getId());
				for (final ModelElementId id : createDelete.getEObjectToIdMap().values()) {
					ids.add(id.getId());
				}
			}
		}
	}

	/**
	 * Finds the newest command in the undo history whose undo is no longer safe in the given project after incoming
	 * changes: a command that touched an element whose id is in {@code changedIds}, or that holds an object which is
	 * no longer the project's live object for its id.
	 *
	 * @param stack the command stack
	 * @param projectSpace the project space the incoming changes were applied to
	 * @param changedIds ids of the elements the incoming changes involve, and of the elements that came back as new
	 *            objects
	 * @return the newest unsafe command, or {@code null} if the whole history stays usable
	 */
	public static Command findStale(CommandStack stack, ProjectSpace projectSpace, Set<String> changedIds) {
		if (!(stack instanceof EditableHistory)) {
			return null;
		}
		final List<Command> undoable = ((EditableHistory) stack).getUndoableCommands();
		final Project project = projectSpace.getProject();
		for (int i = undoable.size() - 1; i >= 0; i--) {
			final Command command = undoable.get(i);
			if (isStale(command, projectSpace, project, changedIds)) {
				return command;
			}
		}
		return null;
	}

	private static boolean isStale(Command command, ProjectSpace projectSpace, Project project,
		Set<String> changedIds) {
		for (final Footprint footprint : footprintsOf(command)) {
			if (footprint.isStale(projectSpace, project, changedIds)) {
				return true;
			}
		}
		return false;
	}

	private static List<Footprint> footprintsOf(Command command) {
		final List<Footprint> result = new ArrayList<Footprint>();
		for (final Command part : partsOf(command)) {
			final Footprint own = FOOTPRINTS.get(part);
			if (own != null) {
				result.add(own);
			}
		}
		return result;
	}

	/**
	 * Returns the outermost command that is running in this thread.
	 *
	 * @return the command, or {@code null}
	 */
	static Command getRunningCommand() {
		final List<Command> running = CURRENT_COMMAND.get();
		return running.isEmpty() ? null : running.get(0);
	}

	/**
	 * Returns a command and the commands it is made of.
	 *
	 * @param command a command
	 * @return the command first, then those in it
	 */
	static List<Command> partsOf(Command command) {
		final List<Command> result = new ArrayList<Command>();
		collectParts(command, result, Collections.newSetFromMap(new IdentityHashMap<Command, Boolean>()));
		return result;
	}

	private static void collectParts(Command command, List<Command> result, Set<Command> seen) {
		if (command == null || !seen.add(command)) {
			return;
		}
		result.add(command);
		// TED replaces a command with a compound of it and its triggers, and editors wrap commands
		if (command instanceof CompoundCommand) {
			for (final Command child : ((CompoundCommand) command).getCommandList()) {
				collectParts(child, result, seen);
			}
		} else if (command instanceof CommandWrapper) {
			collectParts(((CommandWrapper) command).getCommand(), result, seen);
		}
	}

	/**
	 * What one command touched, per project space: element ids, and the object each id stood for when the command
	 * last ran.
	 */
	private static final class Footprint {

		private final Map<ProjectSpace, Map<String, EObject>> touched = new WeakHashMap<ProjectSpace, Map<String, EObject>>();

		synchronized void touched(ProjectSpace projectSpace, String id, EObject element) {
			Map<String, EObject> elements = touched.get(projectSpace);
			if (elements == null) {
				elements = new HashMap<String, EObject>();
				touched.put(projectSpace, elements);
			}
			if (element != null || !elements.containsKey(id)) {
				elements.put(id, element);
			}
		}

		synchronized boolean isStale(ProjectSpace projectSpace, Project project, Set<String> changedIds) {
			final Map<String, EObject> elements = touched.get(projectSpace);
			if (elements == null) {
				return false;
			}
			for (final Map.Entry<String, EObject> entry : elements.entrySet()) {
				if (changedIds.contains(entry.getKey())) {
					return true;
				}
				final EObject element = entry.getValue();
				if (element != null && project.getModelElement(toId(entry.getKey())) != element) {
					return true;
				}
			}
			return false;
		}

		private static ModelElementId toId(String id) {
			return ModelUtil.createModelElementId(id);
		}
	}

	/**
	 * Finds a command in a history list by identity.
	 *
	 * @param commandList the list
	 * @param command the command
	 * @return its index, or -1
	 */
	public static int indexOf(List<Command> commandList, Command command) {
		for (int i = 0; i < commandList.size(); i++) {
			if (commandList.get(i) == command) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * Takes the commands that ran inside another one out of a history, if undoing that one also undoes them. They
	 * are in front of it: otherwise the next undo would revert them a second time.
	 *
	 * @param commandList the history, with the outer command at the end of its undoable part
	 * @param top the index of the outer command
	 * @param topBefore the index of the last undoable command when the outer command started, -1 for none
	 * @param isRecording whether the outer command is known to revert everything that happened while it ran
	 * @return the new index of the outer command
	 */
	public static int removeNested(List<Command> commandList, int top, int topBefore, boolean isRecording) {
		if (top <= topBefore + 1 || !isRecording && !(commandList.get(top) instanceof ChangeCommand)) {
			return top;
		}
		commandList.subList(topBefore + 1, top).clear();
		return topBefore + 1;
	}

	/**
	 * Moves a command stack's save index after the oldest commands were removed from its history.
	 *
	 * @param saveIndex the save index: the index of the command at the last save, -1 for none, -2 for unreachable
	 * @param removed the number of commands removed from the start of the history
	 * @return the new save index
	 */
	public static int shiftSaveIndex(int saveIndex, int removed) {
		if (saveIndex < 0) {
			return saveIndex == -1 ? -2 : saveIndex;
		}
		// the state saved after the last removed command is now the state of an empty history (-1)
		return saveIndex >= removed - 1 ? saveIndex - removed : -2;
	}
}
