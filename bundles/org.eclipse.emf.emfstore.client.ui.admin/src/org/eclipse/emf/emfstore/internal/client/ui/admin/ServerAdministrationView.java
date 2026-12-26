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
package org.eclipse.emf.emfstore.internal.client.ui.admin;

import java.io.IOException;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.emf.emfstore.internal.admin.AdminClient;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.TabFolder;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.plugin.AbstractUIPlugin;

/**
 * Shows what a server holds and does, and lets administrators and operators run it. It uses the same interface as the
 * command line, so everything is checked and recorded by the server. All calls run in the background.
 */
public class ServerAdministrationView extends ViewPart {

	/** The id of the view. */
	public static final String ID = "org.eclipse.emf.emfstore.client.ui.admin.ServerAdministrationView"; //$NON-NLS-1$

	private static final String BUNDLE = "org.eclipse.emf.emfstore.client.ui.admin"; //$NON-NLS-1$

	private static final String STORAGE = "storage"; //$NON-NLS-1$
	private static final String TRASH = "trash"; //$NON-NLS-1$
	private static final String GROUPS = "groups"; //$NON-NLS-1$
	private static final String DEFAULT_DAYS = "90"; //$NON-NLS-1$

	private final Map<String, Section> sections = new LinkedHashMap<String, Section>();
	private Display display;
	private Label title;
	private Label message;
	private Section overview;
	private IAction refresh;
	private IAction backup;
	private IAction maintenance;
	private IAction changeAddress;

	private ServerInfo server;
	private Connection connection;
	private boolean acceptsChanges;
	private Job running;

	/** Asks the server something. */
	private interface Call {
		/**
		 * Runs in the background.
		 *
		 * @param client the client
		 * @return what to tell the user, or null
		 * @throws IOException if the server refuses the call or can't be reached
		 */
		String run(AdminClient client) throws IOException;
	}

	@Override
	public void createPartControl(Composite parent) {
		display = parent.getDisplay();
		GridLayoutFactory.fillDefaults().margins(5, 5).applyTo(parent);
		title = new Label(parent, SWT.NONE);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(title);
		message = new Label(parent, SWT.WRAP);
		message.setText(Messages.View_ChooseServer);
		GridDataFactory.fillDefaults().grab(true, false).hint(200, SWT.DEFAULT).applyTo(message);
		final TabFolder folder = new TabFolder(parent, SWT.NONE);
		GridDataFactory.fillDefaults().grab(true, true).applyTo(folder);
		createSections(folder);
		createActions(getViewSite().getActionBars().getToolBarManager());
		enableActions();
	}

	// BEGIN COMPLEX CODE
	private void createSections(TabFolder folder) {
		overview = new Section(folder, Messages.View_Overview)
			.column(Messages.View_Name, "name", 1) //$NON-NLS-1$
			.column(Messages.View_Value, "value", 3); //$NON-NLS-1$
		sections.put("projects", new Section(folder, Messages.View_Projects) //$NON-NLS-1$
			.column(Messages.View_Name, "name", 3) //$NON-NLS-1$
			.column(Messages.View_Version, "version", 1) //$NON-NLS-1$
			.column(Messages.View_Branches, "branches", 1) //$NON-NLS-1$
			.column(Messages.View_Changed, "changed", 2) //$NON-NLS-1$
			.column(Messages.View_ChangedBy, "by", 1) //$NON-NLS-1$
			.column(Messages.View_Id, "id", 3)); //$NON-NLS-1$
		sections.put("users", new Section(folder, Messages.View_Users) //$NON-NLS-1$
			.column(Messages.View_Name, "name", 1) //$NON-NLS-1$
			.column(Messages.View_Roles, "roles", 3) //$NON-NLS-1$
			.column(Messages.View_Groups, "groups", 2) //$NON-NLS-1$
			.column(Messages.View_Disabled, "disabled", 1) //$NON-NLS-1$
			.button(Messages.View_DisableUser, this::toggleUser));
		sections.put(GROUPS, new Section(folder, Messages.View_Groups)
			.column(Messages.View_Name, "name", 1) //$NON-NLS-1$
			.column(Messages.View_Roles, "roles", 3) //$NON-NLS-1$
			.column(Messages.View_Members, "members", 3)); //$NON-NLS-1$
		sections.put("sessions", new Section(folder, Messages.View_Sessions) //$NON-NLS-1$
			.column(Messages.View_User, "user", 1) //$NON-NLS-1$
			.column(Messages.View_LastActive, "lastActive", 1) //$NON-NLS-1$
			.column(Messages.View_Session, "session", 1) //$NON-NLS-1$
			.button(Messages.View_EndSession, this::endSession));
		sections.put("leases", new Section(folder, Messages.View_Leases) //$NON-NLS-1$
			.column(Messages.View_Project, "name", 2) //$NON-NLS-1$
			.column(Messages.View_User, "user", 1) //$NON-NLS-1$
			.column(Messages.View_EndsIn, "endsInMs", 1) //$NON-NLS-1$
			.column(Messages.View_Waiting, "waiting", 1) //$NON-NLS-1$
			.column(Messages.View_ProjectId, "project", 2) //$NON-NLS-1$
			.button(Messages.View_ReleaseLease, this::releaseLease));
		sections.put(STORAGE, new Section(folder, Messages.View_Storage)
			.column(Messages.View_Project, "name", 2) //$NON-NLS-1$
			.column(Messages.View_Bytes, "bytes", 1) //$NON-NLS-1$
			.column(Messages.View_StatesBytes, "statesBytes", 1) //$NON-NLS-1$
			.column(Messages.View_ChangesBytes, "changesBytes", 1) //$NON-NLS-1$
			.column(Messages.View_AttachmentsBytes, "attachmentsBytes", 1) //$NON-NLS-1$
			.column(Messages.View_Version, "latest", 1) //$NON-NLS-1$
			.column(Messages.View_CompleteFrom, "completeFrom", 1) //$NON-NLS-1$
			.button(Messages.View_TrimHistory, this::trimHistory));
		sections.put("backups", new Section(folder, Messages.View_Backups) //$NON-NLS-1$
			.column(Messages.View_Created, "created", 1) //$NON-NLS-1$
			.column(Messages.View_Bytes, "bytes", 1) //$NON-NLS-1$
			.column(Messages.View_File, "file", 3)); //$NON-NLS-1$
		sections.put(TRASH, new Section(folder, Messages.View_Trash)
			.column(Messages.View_Project, "name", 2) //$NON-NLS-1$
			.column(Messages.View_Deleted, "deleted", 1) //$NON-NLS-1$
			.column(Messages.View_KeptUntil, "until", 1) //$NON-NLS-1$
			.column(Messages.View_Bytes, "bytes", 1) //$NON-NLS-1$
			.button(Messages.View_RestoreProject, this::restoreProject));
		sections.put("audit", new Section(folder, Messages.View_Audit) //$NON-NLS-1$
			.column(Messages.View_Time, "time", 2) //$NON-NLS-1$
			.column(Messages.View_User, "user", 1) //$NON-NLS-1$
			.column(Messages.View_Action, "action", 2) //$NON-NLS-1$
			.column(Messages.View_Target, "target", 3) //$NON-NLS-1$
			.column(Messages.View_Result, "result", 2)); //$NON-NLS-1$
	}
	// END COMPLEX CODE

	private void createActions(IToolBarManager toolBar) {
		refresh = action(Messages.View_Refresh, "refresh", this::refresh); //$NON-NLS-1$
		backup = action(Messages.View_Backup, "database_save", this::backUp); //$NON-NLS-1$
		maintenance = action(Messages.View_StartMaintenance, "lock", this::toggleMaintenance); //$NON-NLS-1$
		changeAddress = action(Messages.View_ChangeAddress, "serverEdit", this::changeAddress); //$NON-NLS-1$
		for (final IAction action : new IAction[] { backup, maintenance, changeAddress, refresh }) {
			final ActionContributionItem item = new ActionContributionItem(action);
			if (action != refresh) {
				item.setMode(ActionContributionItem.MODE_FORCE_TEXT);
			}
			toolBar.add(item);
		}
	}

	private static IAction action(String text, String icon, final Runnable run) {
		final Action action = new Action(text) {
			@Override
			public void run() {
				run.run();
			}
		};
		action.setToolTipText(text);
		action.setImageDescriptor(AbstractUIPlugin.imageDescriptorFromPlugin(BUNDLE, "icons/" + icon + ".png")); //$NON-NLS-1$ //$NON-NLS-2$
		return action;
	}

	private void enableActions() {
		final boolean idle = running == null;
		refresh.setEnabled(server != null && idle);
		changeAddress.setEnabled(server != null && idle);
		backup.setEnabled(connection != null && idle);
		maintenance.setEnabled(connection != null && idle);
		maintenance.setText(acceptsChanges ? Messages.View_StartMaintenance : Messages.View_EndMaintenance);
		maintenance.setToolTipText(maintenance.getText());
		getViewSite().getActionBars().getToolBarManager().update(true);
	}

	@Override
	public void setFocus() {
		title.getParent().setFocus();
	}

	@Override
	public void dispose() {
		if (running != null) {
			running.cancel();
		}
		super.dispose();
	}

	// ---- asking the server

	/**
	 * Shows a server.
	 *
	 * @param newServer the server
	 */
	public void administer(ServerInfo newServer) {
		if (running != null) {
			// its answer is about another server
			running.cancel();
			running = null;
		}
		server = newServer;
		clear();
		refresh();
	}

	private void clear() {
		connection = null;
		acceptsChanges = true;
		title.setText(server.getName());
		overview.show(Collections.emptyList());
		for (final Section section : sections.values()) {
			section.show(Collections.emptyList());
		}
	}

	private void refresh() {
		call(Messages.View_Loading, client -> null);
	}

	/* does something and then shows the new state */
	private void call(String what, final Call call) {
		final Connection used;
		try {
			// a new login has a new session
			used = Connection.to(server);
		} catch (final IOException ex) {
			clear();
			say(ex.getMessage());
			enableActions();
			return;
		}
		say(what);
		running = new Job(MessageFormat.format(Messages.View_Working, what, used.server())) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				String answer = null;
				Map<String, Object> state = null;
				try {
					final AdminClient client = used.open();
					try {
						answer = call.run(client);
					} catch (final AdminClient.Refused ex) {
						answer = ex.getMessage();
					}
					state = load(client);
				} catch (final IOException ex) {
					answer = ex.getMessage();
				}
				if (!monitor.isCanceled() && !display.isDisposed()) {
					final String text = answer;
					final Map<String, Object> loaded = state;
					display.asyncExec(() -> finished(this, used, loaded, text));
				}
				return Status.OK_STATUS;
			}
		};
		enableActions();
		running.schedule();
	}

	private Map<String, Object> load(AdminClient client) throws IOException {
		final Map<String, Object> state = new LinkedHashMap<String, Object>();
		state.put("status", client.get("/admin/status")); //$NON-NLS-1$ //$NON-NLS-2$
		for (final String section : sections.keySet()) {
			state.put(section, STORAGE.equals(section) ? loadStorage(client)
				: TRASH.equals(section) || GROUPS.equals(section) ? loadIfKnown(client, section) : client.get("/admin/" + section)); //$NON-NLS-1$
		}
		return state;
	}

	private static Object loadStorage(AdminClient client) throws IOException {
		try {
			return ((Map<?, ?>) client.get("/admin/storage")).get("projects"); //$NON-NLS-1$ //$NON-NLS-2$
		} catch (final AdminClient.Refused ex) {
			// an older server
			return Collections.emptyList();
		}
	}

	private static Object loadIfKnown(AdminClient client, String section) throws IOException {
		try {
			return client.get("/admin/" + section); //$NON-NLS-1$
		} catch (final AdminClient.Refused ex) {
			// an older server
			return Collections.emptyList();
		}
	}

	private void finished(Job job, Connection used, Map<String, Object> state, String text) {
		if (title.isDisposed() || job != running) {
			return;
		}
		running = null;
		if (state == null) {
			clear();
		} else {
			connection = used;
			title.setText(MessageFormat.format(Messages.View_Connected, used.server(), used.user()));
			final Map<?, ?> status = (Map<?, ?>) state.get("status"); //$NON-NLS-1$
			acceptsChanges = Boolean.TRUE.equals(status.get("acceptsChanges")); //$NON-NLS-1$
			overview.show(getOverview(status));
			for (final Map.Entry<String, Section> section : sections.entrySet()) {
				section.getValue().show((List<?>) state.get(section.getKey()));
			}
		}
		say(text == null ? "" : text); //$NON-NLS-1$
		enableActions();
	}

	private static List<Object> getOverview(Map<?, ?> status) {
		final List<Object> rows = new ArrayList<Object>();
		for (final Map.Entry<?, ?> entry : status.entrySet()) {
			final String name = (String) entry.getKey();
			if (entry.getValue() != null) {
				rows.add(Json.object("name", getLabel(name), "value", Values.format(name, entry.getValue()))); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return rows;
	}

	private static String getLabel(String name) {
		try {
			return (String) Messages.class.getField("Status_" + name).get(null); //$NON-NLS-1$
		} catch (final ReflectiveOperationException ex) {
			// a newer server may tell more
			return name;
		}
	}

	private void say(String text) {
		message.setText(text);
		// the view is often low, so an empty line would be a waste
		message.setVisible(!text.isEmpty());
		((GridData) message.getLayoutData()).exclude = text.isEmpty();
		message.getParent().layout();
	}

	// ---- what administrators do

	private void backUp() {
		call(Messages.View_Backup, client -> {
			final Map<?, ?> answer = (Map<?, ?>) client.post("/admin/backups", Json.object()); //$NON-NLS-1$
			final String done = MessageFormat.format(Messages.View_BackupDone, answer.get("backup"), //$NON-NLS-1$
				Values.format("bytes", answer.get("bytes"))); //$NON-NLS-1$ //$NON-NLS-2$
			return answer.get("warning") == null ? done : done + ' ' + answer.get("warning"); //$NON-NLS-1$ //$NON-NLS-2$
		});
	}

	private void toggleMaintenance() {
		if (!acceptsChanges) {
			call(Messages.View_EndMaintenance, client -> {
				client.post("/admin/maintenance", Json.object("on", false)); //$NON-NLS-1$ //$NON-NLS-2$
				return Messages.View_MaintenanceEnded;
			});
			return;
		}
		final InputDialog dialog = new InputDialog(getSite().getShell(), Messages.View_Title,
			Messages.View_MaintenanceStart_Message, Messages.View_MaintenanceDefault,
			text -> text.isBlank() ? "" : null); //$NON-NLS-1$
		if (dialog.open() != Window.OK) {
			return;
		}
		final String text = dialog.getValue();
		call(Messages.View_StartMaintenance, client -> {
			final Map<?, ?> answer = (Map<?, ?>) client.post("/admin/maintenance", //$NON-NLS-1$
				Json.object("on", true, "message", text)); //$NON-NLS-1$ //$NON-NLS-2$
			return Boolean.TRUE.equals(answer.get("quiet")) ? Messages.View_MaintenanceStarted //$NON-NLS-1$
				: MessageFormat.format(Messages.View_MaintenanceStartedNotQuiet, answer.get("changesRunning")); //$NON-NLS-1$
		});
	}

	private void endSession(Map<?, ?> row) {
		final Object session = row.get("session"); //$NON-NLS-1$
		final Object user = row.get("user"); //$NON-NLS-1$
		String question = MessageFormat.format(Messages.View_EndSession_Message, session, user);
		if (connection.handle().equals(session)) {
			question += ' ' + Messages.View_EndOwnSession_Message;
		}
		if (MessageDialog.openConfirm(getSite().getShell(), Messages.View_Title, question)) {
			call(Messages.View_EndSession, client -> {
				client.post("/admin/sessions/end", Json.object("session", session)); //$NON-NLS-1$ //$NON-NLS-2$
				return MessageFormat.format(Messages.View_SessionEnded, user);
			});
		}
	}

	private void toggleUser(Map<?, ?> row) {
		final Object user = row.get("name"); //$NON-NLS-1$
		final boolean disable = !Boolean.TRUE.equals(row.get("disabled")); //$NON-NLS-1$
		if (MessageDialog.openConfirm(getSite().getShell(), Messages.View_Title, MessageFormat
			.format(disable ? Messages.View_DisableUser_Message : Messages.View_EnableUser_Message, user))) {
			call(Messages.View_DisableUser, client -> {
				client.post(disable ? "/admin/users/disable" : "/admin/users/enable", Json.object("name", user)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				return MessageFormat.format(disable ? Messages.View_UserDisabled : Messages.View_UserEnabled, user);
			});
		}
	}

	private void releaseLease(Map<?, ?> row) {
		final Object project = row.get("project"); //$NON-NLS-1$
		final Object name = row.get("name") == null ? project : row.get("name"); //$NON-NLS-1$ //$NON-NLS-2$
		if (MessageDialog.openConfirm(getSite().getShell(), Messages.View_Title,
			MessageFormat.format(Messages.View_ReleaseLease_Message, name, row.get("user")))) { //$NON-NLS-1$
			call(Messages.View_ReleaseLease, client -> {
				client.post("/admin/leases/release", Json.object("project", project)); //$NON-NLS-1$ //$NON-NLS-2$
				return MessageFormat.format(Messages.View_Released, name);
			});
		}
	}

	private void restoreProject(Map<?, ?> row) {
		final Object name = row.get("name"); //$NON-NLS-1$
		if (MessageDialog.openConfirm(getSite().getShell(), Messages.View_Title,
			MessageFormat.format(Messages.View_RestoreProject_Message, name))) {
			call(Messages.View_RestoreProject, client -> {
				client.post("/admin/trash/restore", Json.object("entry", row.get("entry"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				return MessageFormat.format(Messages.View_ProjectRestored, name);
			});
		}
	}

	private void trimHistory(Map<?, ?> row) {
		final Object name = row.get("name"); //$NON-NLS-1$
		final InputDialog dialog = new InputDialog(getSite().getShell(), Messages.View_Title,
			MessageFormat.format(Messages.View_TrimHistory_Message, name), DEFAULT_DAYS,
			text -> text.matches("\\d{1,5}") ? null : Messages.View_TrimHistory_Days); //$NON-NLS-1$
		if (dialog.open() != Window.OK) {
			return;
		}
		final Map<String, Object> body = Json.object("project", row.get("id"), //$NON-NLS-1$ //$NON-NLS-2$
			"keepDays", Long.valueOf(dialog.getValue())); //$NON-NLS-1$
		call(Messages.View_TrimHistory, client -> {
			final Map<?, ?> planned = trim(client, body);
			final String heldBack = ((List<?>) planned.get("heldBackBy")).isEmpty() ? "" //$NON-NLS-1$ //$NON-NLS-2$
				: ' ' + MessageFormat.format(Messages.View_HeldBack,
					Values.format("heldBackBy", planned.get("heldBackBy"))); //$NON-NLS-1$ //$NON-NLS-2$
			final String bytes = Values.format("bytes", planned.get("bytes")); //$NON-NLS-1$ //$NON-NLS-2$
			if (Long.valueOf(0).equals(planned.get("bytes"))) { //$NON-NLS-1$
				return Messages.View_NothingToTrim + heldBack;
			}
			final String question = MessageFormat.format(Messages.View_TrimHistory_Confirm, name,
				String.valueOf(planned.get("completeFrom")), bytes) + heldBack; //$NON-NLS-1$
			final boolean[] confirmed = new boolean[1];
			display.syncExec(() -> confirmed[0] = !title.isDisposed()
				&& MessageDialog.openConfirm(getSite().getShell(), Messages.View_Title, question));
			if (!confirmed[0]) {
				return null;
			}
			body.put("run", true); //$NON-NLS-1$
			final Map<?, ?> done = trim(client, body);
			return MessageFormat.format(Messages.View_Trimmed, name, Values.format("bytes", done.get("bytes"))); //$NON-NLS-1$ //$NON-NLS-2$
		});
	}

	private static Map<?, ?> trim(AdminClient client, Map<String, Object> body) throws IOException {
		return (Map<?, ?>) ((List<?>) ((Map<?, ?>) client.post("/admin/history/trim", body)) //$NON-NLS-1$
			.get("projects")).get(0); //$NON-NLS-1$
	}

	private void changeAddress() {
		final String current;
		try {
			current = Connection.to(server).address();
		} catch (final IOException ex) {
			say(ex.getMessage());
			return;
		}
		final InputDialog dialog = new InputDialog(getSite().getShell(), Messages.View_Address_Title,
			Messages.View_Address_Message, current,
			text -> text.matches("https://[^/\\s]+:\\d+/?") ? null : "https://server:8090"); //$NON-NLS-1$ //$NON-NLS-2$
		if (dialog.open() == Window.OK) {
			Connection.setAddress(server, dialog.getValue());
			refresh();
		}
	}
}
