package org.eclipse.emf.emfstore.internal.client.model.impl;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Stack;

import org.apache.commons.lang.StringUtils;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.edit.command.AbstractOverrideableCommand;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver;
import org.eclipse.emf.emfstore.client.handler.ESOperationModifier;
import org.eclipse.emf.emfstore.client.observer.ESCommitObserver;
import org.eclipse.emf.emfstore.client.observer.ESUpdateObserver;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.IProjectSpaceProvider;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.common.ESDisposable;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * Synchronizes the state of EMF's command stack and EMFStore's project change package stack. This enables undo/redo to
 * work properly.
 *
 * By default EMFStore treats an undo command like any other ---- capturing and converting it into one or more
 * operations that are recorded. EMFStore provides some support for undo
 *
 * Design principle: The state of the EMF command stack is the system of record for the state of the model, while the
 * EMFStore operations are a derived transformation of those commands. Undo/redo changes to the model should be
 * controlled by the command stack, not EMFStore. --- except in the case of update when changes are reversed using
 * operations.
 *
 * EMF controls the state of the models in the project in the period of time after a commit and the next update, while
 * EMFStore ensures the state
 * changes get propagated to and from the server during updates and commits.
 *
 * EMFStore makes changes to the model while it is capturing operations --- inserting additional operations that nullify
 * and/or remove incoming and outgoing references when a remove or delete command occurs. This is required, so EMFStore
 * can effectively serialize the operations bound for the server. However, this breaks the command stack's undo
 * function. When redo is called, it restores the object stripped of it references.
 *
 * The ESCommandObserver records all commands and replays them on the server, whether they are executing a command for
 * the first time or undoing/redoing that command. ESCommandObserver was updated to
 * treat undo commands differently than standard commands.
 *
 * As EMF's EditingDomain executes commands, EMFStore listens and records model change notifications, transforming each
 * into EMFStore operations and storing each operation in a list in the ProjectSpace. This class listens on events
 * coming from both the EMF command stack and the EMFStore operation modifier 1) to build and maintain a stack of
 * CommandOperations and 2) remove operations from the project's ChangePackage stack when commands are undone.
 *
 * @author Owner
 *
 */
public class CommandOperationTracker
	implements ESOperationModifier, ESDisposable, ESCommandObserver, ESCommitObserver,
	ESUpdateObserver, IProjectSpaceProvider {

	private ProjectSpace projectSpace;
	// private ESLocalProject localProject;
	private Command currentCommand;
	private Command undoCommand;
	private final Stack<CommandOperation> commandOperationStack = new Stack<CommandOperation>();

	boolean updating;
	boolean undoing;

	public class CommandOperation {
		Command command;
		AbstractOperation operation;

		/**
		 * @param command
		 * @param operation
		 */
		public CommandOperation(Command command, AbstractOperation operation) {
			super();
			this.command = command;
			this.operation = operation;
		}

		/**
		 * @return the command
		 */
		public Command getCommand() {
			return command;
		}

		/**
		 * @return the operation
		 */
		public AbstractOperation getOperation() {
			return operation;
		}

	}

	public CommandOperationTracker() {
		super();
	}

	private void setup() {
		// final OperationRecorderConfig config = getProjectSpace().getOperationManager().getRecorderConfig();
		// config.setCutOffIncomingCrossReferences(false);
		// config.setProhibitCutOffIncomingAndOutgoingCrossReferences(true);
		// config.setOperationModifier(this);
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver#commandStarted(org.eclipse.emf.common.command.Command)
	 */
	public void commandStarted(Command command) {
		// if (isUndoCommandForProject(command)) {
		// checkRecording("CommandStarted", command);
		if (currentCommand == null) {
			currentCommand = command;
		} else {
			ModelUtil.logWarning("Starting another command while another command is running.");
		}
		// }
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver#commandCompleted(org.eclipse.emf.common.command.Command)
	 */
	public void commandCompleted(Command command) {
		if (currentCommand == command) {
			// checkRecording("CommandCompleted", command);
			if (!commandOperationStack.empty()) {
				final CommandOperation topCommandOperation = commandOperationStack.peek();
				final Command topCommand = topCommandOperation.command;
				if (command == topCommand) {
					ModelUtil
						.logInfo("Command is top of the CommandOperation stack after commmandCompleted " + command);
				} else {
					ModelUtil
						.logError(
							"Command is not the top of the CommandOperation stack after CommandCompleted " + command);
				}
			}
			currentCommand = null;
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver#commandFailed(org.eclipse.emf.common.command.Command,
	 *      java.lang.Exception)
	 */
	public void commandFailed(Command command, Exception exception) {
		if (currentCommand == command) {
			// checkRecording("CommandFailed", command);
			currentCommand = null;
			ModelUtil.logException("commandFailed", exception);
		}
	}

	/*
	 * Anytime a command is running, EMFStore operation recording should be turned on. Recording is turned off during
	 * an update, so any changes to the model during the update will cause checksum errors. These issues can be tough to
	 * track down, so this code was added to surface these problems. For example, when an EMFStore update is taking
	 * place, recording is turned off. If EMF notifications driven by these model updates were to call listeners who run
	 * commands that change the state of the model, then checksums will result.
	 */
	@SuppressWarnings("nls")
	private void checkRecording(String step, Command command) {
		if (!isRecording()) {
			if (!isHandlingUndo() || isUpdating()) {
				ModelUtil.logWarning(
					"Command '" + command.getDescription() + "' at '" + step
						+ "', but recording is turned off. This will likely result in a checksum error.");
			} else {
				//
			}
		} else {

		}
	}

	private boolean isHandlingUndo() {
		boolean handlingUndo = false;
		if (undoCommand != null) {
			if (Configuration.getClientBehavior().isSynchronizeCommandStackAndChangePackageStackActive()) {
				handlingUndo = true;
			}
		}
		return handlingUndo;
	}

	public boolean isRecording() {
		return getProjectSpace().getOperationManager().isRecording();
	}

	/**
	 * Make sure the CommandOperation stack is consistent with the project's change package and EMF command stack before
	 * we start the undo process.
	 *
	 *
	 * @see org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver#commandUndoStarted(org.eclipse.emf.common.command.Command)
	 */
	public void commandUndoStarted(Command undoCommand) {

		/*
		 * The command could be applied to any project, so make sure it is for this trackers project.
		 */
		if (isUndoCommandForProject(undoCommand)) {
			validateStartUndoState();
			this.undoCommand = undoCommand;
			// Don't record the undo operation
			getProjectSpace().getOperationManager().stopChangeRecording();
		}
	}

	private boolean isUndoCommandForProject(Command command) {
		boolean isUndoCommandForProject;
		if (!commandOperationStack.empty()) {
			final CommandOperation co = commandOperationStack.peek();

			/*
			 * The top element of the CommandOperation stack should pair the command being undone with the most
			 * recent operation captured in the change package
			 */

			// Should be undoing the most recent command on the command stack
			if (co.getCommand() == command) {
				if (co.getCommand() == getMostRecentCommand()) {
					final AbstractOperation operation = co.getOperation();

					if (co.getOperation() == getMostRecentChangePackageOperation()) {
						final ModelElementId elementId = operation.getModelElementId();
						final EObject element = getProjectSpace().getProject().getModelElement(elementId);
						if (element != null) {
							isUndoCommandForProject = true;
						} else {
							isUndoCommandForProject = false;
						}
					} else {
						isUndoCommandForProject = false;
						ModelUtil.logError(
							"Expected the most recent operation in the project's change package ("
								+ getMostRecentChangePackageOperation()
								+ ") to be the same as the most recent operation in the CommandOperation stack ("
								+ co.getOperation() + ")");
					}

				} else {
					isUndoCommandForProject = false;
					ModelUtil.logError(
						"Expected the most recent command in the project's command stack (" +
							getMostRecentCommand()
							+ ")  to be the same as the most recent command in the CommandOperation stack ("
							+ co.getCommand() + ")");
				}
			} else {
				// command applied to another EMFStore project, so ignore
				isUndoCommandForProject = false;
			}
		} else {
			isUndoCommandForProject = false;
		}
		return isUndoCommandForProject;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.changetracking.ESCommandObserver#commandUndoFailed(org.eclipse.emf.common.command.Command,
	 *      java.lang.Exception)
	 */
	public void commandUndoFailed(Command undoCommand, Exception exception) {
		if (undoCommand == this.undoCommand) {
			this.undoCommand = null;
			getProjectSpace().getOperationManager().startChangeRecording();
			ModelUtil.logException("commandUndoFailed", exception);
		}
	}

	/*
	 * * 1. The top element of the CommandOperation stack should pair the command being undone with the most recent
	 * operation captured in the change package
	 * 2. The size of the CommandOperation stack equals the number of operations in the project's change package
	 */
	@SuppressWarnings("nls")
	private void validateStartUndoState() {
		if (!(getMostRecentChangePackageOperation() instanceof CompositeOperation)) {
			// throw new IllegalStateException(
			ModelUtil.logError(
				"Expected a CompositeOperation on the change package list. Is the oeration modifier enabled?");
		}

		if (!isEqualStackSizes()) {
			// throw new IllegalStateException(
			ModelUtil.logError(
				"Expected command count (" + commandOperationStack.size()
					+ ") to equal change package operation count ("
					+ getChangePackageOperationCount() + ") at the start of an undo.");
		}

		if (getProjectSpace().getOperationManager().isCommandRunning()) {
			ModelUtil.logError("Undo cannot be part of a nested command");
			// throw new IllegalStateException("Undo cannot be part of a nested command");
		}

	}

	/*
	 * The EditingDomain successfully executed the undo command on the model, so remove the most recent operation from
	 * the local change package and pop the top CommandOperation off the stack. If redo is initiated, the operation and
	 * CommandOperation will be will be recreated.
	 * .
	 */
	@SuppressWarnings("nls")
	public void commandUndoCompleted(Command undoCommand) {
		// validateCompleteUndoState(undoCommand);
		if (undoCommand == this.undoCommand) {
			// if (isUndoCommandForProject(undoCommand)) {
			commandOperationStack.pop();
			final List<AbstractOperation> removedOperations = getLocalChangePackage().removeAtEnd(1);
			if (removedOperations.size() != 1) {
				throw new IllegalStateException("Expected only one operation at the top of the change package list");
			}

			final AbstractOperation removedOperation = removedOperations.get(0);

			if (!(removedOperation instanceof CompositeOperation)) {
				throw new IllegalStateException(
					"Expected a CompositeOperation on the change package list. "
						+ "Is the 'AutoOperationWrapper' operation modifier enabled?");
			}
			ModelUtil.logInfo("Removed operation " + removedOperation + " from local change package");
			getProjectSpace().getOperationManager().startChangeRecording();
			this.undoCommand = null;
		}
	}

	/*
	 * Sanity checks:
	 * 1. The undo command passed in should be the same one that is on the top of the Editing Domain's command stack
	 * 2. The EMFStore operation generated during the execution of the undo command (captured in the cmd2OperationMap)
	 * should match the last operation in the local project's change package.
	 * 3. The number of operations in the change package should equal the number of commands in the command stack. Since
	 * the command stack doesn't have a method the provide the size of the command stack, the number of keys in the
	 * cmd2OpertionMap is used as a proxy.
	 */
	@SuppressWarnings("nls")
	private void validateCompleteUndoState(Command undoCommand) {

		if (undoCommand != this.undoCommand) {
			ModelUtil.logWarning(
				"Expected undo command " + undoCommand + " to be the same as the tracked command " + this.undoCommand);
			// throw new IllegalStateException("Cannot nest undo commands");
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.ESDisposable#dispose()
	 */
	public void dispose() {
		projectSpace = null;
		commandOperationStack.clear();
	}

	private boolean isUndoing() {
		return undoCommand != null;
	}

	private boolean isUpdating() {
		return updating;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESUpdateObserver#inspectChanges(org.eclipse.emf.emfstore.client.ESLocalProject,
	 *      java.util.List, org.eclipse.core.runtime.IProgressMonitor)
	 */
	@SuppressWarnings("nls")
	public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changePackages,
		IProgressMonitor monitor) {
		if (getLocalProject() == project) {
			updating = true;
			int changeCount = 0;
			for (final ESChangePackage esChangePackage : changePackages) {
				changeCount += esChangePackage.size();
			}
			if (changeCount > 0) {
				ModelUtil.logInfo("Updating with " + changeCount + " changes from the server");
			}
		}
		// allow update to proceed
		return true;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESCommitObserver#inspectChanges(org.eclipse.emf.emfstore.client.ESLocalProject,
	 *      org.eclipse.emf.emfstore.server.model.ESChangePackage, org.eclipse.core.runtime.IProgressMonitor)
	 */
	@SuppressWarnings("nls")
	public boolean inspectChanges(ESLocalProject project, ESChangePackage changePackage, IProgressMonitor monitor) {
		if (getLocalProject() == project) {
			updating = true;
			ModelUtil.logInfo("Change package size before update = " + getChangePackageOperationCount());
			if (changePackage.size() > 0) {
				ModelUtil.logInfo(
					"Inspecting " + changePackage.size() + " changes from the server for updating local project");
			}
		} else {
			// Updating another project in the EMFStore workspace
		}
		// allow update to proceed
		return true;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESUpdateObserver#updateCompleted(org.eclipse.emf.emfstore.client.ESLocalProject,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void updateCompleted(ESLocalProject project, IProgressMonitor monitor) {
		if (getLocalProject() == project) {
			updating = false;
			// What effect does update have on the change package stack?
			// commandOperationStack.clear();
			// assert isChangePackageEmpty();
			ModelUtil.logInfo("Change package size after update = " + getChangePackageOperationCount());
		} else {
			ModelUtil.logInfo("Project being updated '" + project.getProjectName()
				+ " does not match this CommandOperationTracker project '"
				+ projectSpace.getProjectName());
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.client.observer.ESCommitObserver#commitCompleted(org.eclipse.emf.emfstore.client.ESLocalProject,
	 *      org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec,
	 *      org.eclipse.core.runtime.IProgressMonitor)
	 */
	public void commitCompleted(ESLocalProject project, ESPrimaryVersionSpec newRevision, IProgressMonitor monitor) {
		if (getLocalProject() == project) {
			/*
			 * The command stack is flushed after commit, so clear out the CommandOperation stack, too.
			 */
			commandOperationStack.clear();
			ModelUtil.logInfo("Change package size after commit = " + getChangePackageOperationCount());
			assert isChangePackageEmpty();
		} else {
			// Updating another project in the EMFStore workspace
		}
	}

	private boolean isEqualStackSizes() {
		final int changePackageOperationCount = getChangePackageOperationCount();
		final int commandOperationStackCount = commandOperationStack.size();
		return changePackageOperationCount == commandOperationStackCount;
	}

	private AbstractOperation getMostRecentChangePackageOperation() {
		AbstractOperation operation;
		final AbstractChangePackage changePackage = getLocalChangePackage();
		if (changePackage != null && !changePackage.isEmpty()) {
			operation = changePackage.get(changePackage.size() - 1);
		} else {
			operation = null;
		}
		return operation;
	}

	private Command getMostRecentCommand() {
		final Command mostRecentCommand = ESWorkspaceProviderImpl.getInstance().getEditingDomain()
			.getCommandStack()
			.getMostRecentCommand();
		return mostRecentCommand;
	}

	private AbstractChangePackage getLocalChangePackage() {
		return getProjectSpace().getLocalChangePackage();
	}

	private int getChangePackageOperationCount() {
		return getLocalChangePackage().size();
	}

	private boolean isChangePackageEmpty() {
		return getChangePackageOperationCount() == 0;
	}

	public ProjectSpace getProjectSpace() {
		return projectSpace;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.client.model.IProjectSpaceProvider#setProjectSpace(org.eclipse.emf.emfstore.internal.client.model.ProjectSpace)
	 */
	public void setProjectSpace(ProjectSpace projectSpace) {
		this.projectSpace = projectSpace;
	}

	private ESLocalProject getLocalProject() {
		return ProjectSpace.class.cast(projectSpace).toAPI();
	}

	/**
	 * Merge all operations into one CompositeOperation
	 *
	 * @see org.eclipse.emf.emfstore.client.handler.ESOperationModifier#modify(java.util.List,
	 *      org.eclipse.emf.common.command.Command)
	 */
	public List<AbstractOperation> modify(List<AbstractOperation> operations, Command command) {

		if (operations.size() < 1) {
			return operations;
		} else if (operations.size() == 1 && command instanceof AbstractOverrideableCommand) {
			return operations;
		} else if (operations.size() == 1 && operations.get(0) instanceof CompositeOperation) {
			final CompositeOperation compositeOperation = (CompositeOperation) operations.get(0);
			if (compositeOperation.getMainOperation() == null) {
				return operations;
			}
		}

		final CompositeOperation compositeOperation = OperationsFactory.eINSTANCE.createCompositeOperation();
		compositeOperation.setClientDate(new Date());
		compositeOperation.setCompositeName(command == null ? "Composite Operation" : getText(command.getLabel())); //$NON-NLS-1$
		compositeOperation.setCompositeDescription(command == null ? StringUtils.EMPTY
			: getText(command
				.getDescription()));
		compositeOperation.setModelElementId(ModelUtil.clone(operations.get(0).getModelElementId()));
		compositeOperation.getSubOperations().addAll(operations);

		/**
		 * Push the current command and its corresponding operation on the CommandOperationStack
		 *
		 */
		ModelUtil.logInfo("Paired command " + command + " with operation " + compositeOperation);
		final CommandOperation co = new CommandOperation(command, compositeOperation);
		commandOperationStack.push(co);

		final ArrayList<AbstractOperation> result = new ArrayList<AbstractOperation>();
		result.add(compositeOperation);
		return result;
	}

	private String getText(String str) {
		return str == null ? StringUtils.EMPTY : str;
	}

}
