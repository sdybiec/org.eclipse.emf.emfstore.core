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
package org.eclipse.emf.emfstore.internal.server.web;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.merge.OperationSlots;
import org.eclipse.emf.emfstore.internal.server.merge.ProjectState;
import org.eclipse.emf.emfstore.internal.server.merge.RecordingWriter;
import org.eclipse.emf.emfstore.internal.server.merge.Slot;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeatures;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.util.ChangePackageUtil;
import org.eclipse.emf.emfstore.internal.server.web.WebVersion.InvalidEditException;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;

/**
 * The edits a web client commits. The server merges them with what others committed since, in the way a desktop client
 * does in an update, and in a conflict the edits win, as local changes do there.
 */
final class WebCommit {

	/**
	 * What came out of a merge.
	 *
	 * @param changes the changes to store, or <code>null</code> if none are left
	 * @param conflicts what both sides changed
	 */
	record Merged(AbstractChangePackage changes, List<SlotConflict> conflicts) {
		/** @return the ids of the elements where the edits took the place of what somebody else committed */
		Set<String> overwritten() {
			final Set<String> overwritten = new LinkedHashSet<String>();
			for (final SlotConflict conflict : conflicts) {
				overwritten.addAll(conflict.elements());
			}
			return overwritten;
		}
	}

	private static final String PREFIX = "web-"; //$NON-NLS-1$
	private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{16,64}"); //$NON-NLS-1$

	private final String id;
	private final int version;
	private final long checksum;
	private final String message;
	private final Collection<?> elements;
	private final Collection<?> deleted;
	private Collection<?> committedElements;
	private Collection<?> committedDeleted;
	/** A commit whose answer the client did not get, or <code>null</code>. */
	private final Map<?, ?> unanswered;
	private final Set<String> sentIds = new LinkedHashSet<String>();

	/**
	 * @param request what the client sent
	 * @throws InvalidEditException if a part is missing
	 */
	WebCommit(Map<String, Object> request) throws InvalidEditException {
		this(request, true);
	}

	private WebCommit(Map<String, Object> request, boolean isStored) throws InvalidEditException {
		if (isStored && !(request.get("id") instanceof String && ID.matcher((String) request.get("id")).matches())) { //$NON-NLS-1$ //$NON-NLS-2$
			throw new InvalidEditException("Give the commit an id of 16 to 64 letters and digits."); //$NON-NLS-1$
		}
		if (!(request.get("version") instanceof Number) || !(request.get("checksum") instanceof String)) { //$NON-NLS-1$ //$NON-NLS-2$
			throw new InvalidEditException("Send the version and checksum of the copy."); //$NON-NLS-1$
		}
		id = PREFIX + request.get("id"); //$NON-NLS-1$
		version = ((Number) request.get("version")).intValue(); //$NON-NLS-1$
		try {
			checksum = Long.parseLong((String) request.get("checksum")); //$NON-NLS-1$
		} catch (final NumberFormatException ex) {
			throw new InvalidEditException("The checksum is no number."); //$NON-NLS-1$
		}
		message = request.get("message") instanceof String ? (String) request.get("message") : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		elements = members(request.get("elements")); //$NON-NLS-1$
		deleted = members(request.get("deleted")); //$NON-NLS-1$
		final Map<?, ?> committed = request.get("committed") instanceof Map<?, ?> //$NON-NLS-1$
			? (Map<?, ?>) request.get("committed") : null; //$NON-NLS-1$
		committedElements = committed == null ? List.of() : members(committed.get("elements")); //$NON-NLS-1$
		committedDeleted = committed == null ? List.of() : members(committed.get("deleted")); //$NON-NLS-1$
		unanswered = request.get("unanswered") instanceof Map<?, ?> ? (Map<?, ?>) request.get("unanswered") : null; //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * Finds out whether the commit whose answer the client did not get was stored. Its edits are no changes then.
	 *
	 * @param changes the changes since the version the client has
	 * @throws InvalidEditException if a part is missing
	 */
	void noteUnanswered(List<AbstractChangePackage> changes) throws InvalidEditException {
		if (unanswered != null && isIn(PREFIX + unanswered.get("id"), changes)) { //$NON-NLS-1$
			committedElements = members(unanswered.get("elements")); //$NON-NLS-1$
			committedDeleted = members(unanswered.get("deleted")); //$NON-NLS-1$
		}
	}

	/**
	 * Reads edits that are only merged, and not stored.
	 *
	 * @param request what the client sent
	 * @return the edits
	 * @throws InvalidEditException if a part is missing
	 */
	static WebCommit forMerge(Map<String, Object> request) throws InvalidEditException {
		return new WebCommit(request, false);
	}

	private static Collection<?> members(Object value) throws InvalidEditException {
		if (!(value instanceof Collection<?>)) {
			throw new InvalidEditException("Send elements and deleted."); //$NON-NLS-1$
		}
		return (Collection<?>) value;
	}

	int getVersion() {
		return version;
	}

	long getChecksum() {
		return checksum;
	}

	String getMessage() {
		return message;
	}

	/** @return the ids of the elements the client named, which its copy has to be corrected for */
	Set<String> getSentIds() {
		if (sentIds.isEmpty()) {
			for (final Collection<?> named : List.of(elements, committedElements)) {
				for (final Object element : named) {
					if (element instanceof Map<?, ?> && ((Map<?, ?>) element).get("id") instanceof String) { //$NON-NLS-1$
						sentIds.add((String) ((Map<?, ?>) element).get("id")); //$NON-NLS-1$
					}
				}
			}
			for (final Collection<?> named : List.of(deleted, committedDeleted)) {
				for (final Object each : named) {
					if (each instanceof String) {
						sentIds.add((String) each);
					}
				}
			}
		}
		return sentIds;
	}

	/**
	 * Whether the edits are stored already, because the client did not get the answer the first time.
	 *
	 * @param changes the changes since the version the client has
	 * @return whether one of them is this commit
	 */
	boolean isIn(List<AbstractChangePackage> changes) {
		return isIn(id, changes);
	}

	private static boolean isIn(String id, List<AbstractChangePackage> changes) {
		for (final AbstractChangePackage each : changes) {
			final ESCloseableIterable<AbstractOperation> operations = each.operations();
			try {
				for (final AbstractOperation operation : operations.iterable()) {
					// the first operation has the id
					if (id.equals(operation.getIdentifier())) {
						return true;
					}
					break;
				}
			} finally {
				operations.close();
			}
		}
		return false;
	}

	/**
	 * Merges the edits into the newest version.
	 *
	 * @param base the version the client has
	 * @param head a copy of the newest version, which gets the edits
	 * @param incoming what others changed between the two
	 * @param decision which side wins a conflict
	 * @return the changes that lead from the newest version to the merged one
	 * @throws InvalidEditException if the edits do not fit the model
	 */
	Merged merge(Project base, Project head, List<AbstractChangePackage> incoming,
		Function<SlotConflict, SlotConflict.Side> decision) throws InvalidEditException {
		final SlotFeatures features = new SlotFeatures();
		final Map<String, EClass> classes = new HashMap<String, EClass>();
		final SlotState theirs = read(head, features, classes);
		SlotState original;
		if (incoming.isEmpty()) {
			original = theirs;
		} else {
			synchronized (base) {
				original = read(base, features, classes);
			}
		}
		final SlotState mine = new WebVersion(original, features, classes).read(elements, deleted);
		if (!committedElements.isEmpty() || !committedDeleted.isEmpty()) {
			// the client still has the old version with edits that it committed before, which are no changes any more
			original = new WebVersion(original, features, classes).read(committedElements, committedDeleted);
		}
		final List<Set<Slot>> groups = new ArrayList<Set<Slot>>();
		final OperationSlots slots = new OperationSlots(features, classes);
		for (final AbstractChangePackage each : incoming) {
			final ESCloseableIterable<AbstractOperation> operations = each.operations();
			try {
				groups.addAll(slots.groups(operations.iterable()));
			} finally {
				operations.close();
			}
		}
		final SlotMerge.Result merged = SlotMerge.merge(original, mine, theirs, List.of(), groups,
			decision, getOrderMode());
		final List<AbstractOperation> operations = new RecordingWriter(head, features, classes, theirs, merged.state())
			.record();
		if (operations.isEmpty()) {
			return new Merged(null, merged.conflicts());
		}
		final String difference = ProjectState.of(head, features).state().differenceTo(merged.state());
		if (difference != null) {
			// what is stored is a sound version all the same, and the client gets it as it is
			ModelUtil.logWarning("Merging a web client's edits went differently than expected: " + difference); //$NON-NLS-1$
		}
		operations.get(0).setIdentifier(id);
		final AbstractChangePackage changes = ChangePackageUtil
			.createChangePackage(!ServerConfiguration.useFileBasedChangePackageOnServer());
		changes.addAll(operations);
		return new Merged(changes, merged.conflicts());
	}

	private static SlotState read(Project project, SlotFeatures features, Map<String, EClass> classes)
		throws InvalidEditException {
		final ProjectState state = ProjectState.of(project, features);
		if (state.unsupported() != null) {
			throw new InvalidEditException("Web clients can't edit this project: changes to " + state.unsupported() //$NON-NLS-1$
				+ " can't be merged."); //$NON-NLS-1$
		}
		for (final Map.Entry<String, EObject> element : state.objects().entrySet()) {
			classes.put(element.getKey(), element.getValue().eClass());
		}
		return state.state();
	}

	private static SlotMerge.OrderMode getOrderMode() {
		final String value = ServerConfiguration.getAdminSetting(ServerConfiguration.WEB_MERGE_ORDER, "theirs-first") //$NON-NLS-1$
			.trim();
		for (final SlotMerge.OrderMode mode : SlotMerge.OrderMode.values()) {
			if (mode.name().replace('_', '-').equalsIgnoreCase(value)) {
				return mode;
			}
		}
		ModelUtil.logWarning(ServerConfiguration.WEB_MERGE_ORDER + " can't be " + value + ", so it is theirs-first."); //$NON-NLS-1$ //$NON-NLS-2$
		return SlotMerge.OrderMode.THEIRS_FIRST;
	}
}
