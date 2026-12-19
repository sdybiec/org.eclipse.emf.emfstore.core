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
package org.eclipse.emf.emfstore.internal.client.model.changeTracking;

import java.lang.StackWalker.StackFrame;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.emfstore.client.exceptions.ESForeignChangeException;
import org.eclipse.emf.emfstore.internal.client.configuration.Behavior.ForeignChangeMode;
import org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.util.IdEObjectCollectionChangeObserver;

/**
 * Watches the project while an update applies operations with change recording stopped, and notes
 * every change that the operations did not make themselves.
 *
 * <p>
 * Applying an operation changes the model, and EMF delivers a notification for each change to every
 * adapter. When an adapter's {@code notifyChanged} changes the model in turn, that second change is
 * made while the first notification is still being delivered, so the stack holds two
 * {@code eNotify} frames. EMF's own follow-up changes (opposite references, container changes) are
 * made before delivery starts, so they never nest. A change with a nested {@code eNotify} on its
 * stack is therefore one an adapter made, and the frames between the two {@code eNotify} frames
 * name that adapter.
 * </p>
 *
 * <p>
 * The project runs its observers in safe runnables that log and swallow exceptions, so the guard
 * never throws from {@link #notify}; it records what it saw, and the update asks it with
 * {@link #check} when to stop.
 * </p>
 */
public class ForeignChangeGuard implements IdEObjectCollectionChangeObserver {

	/**
	 * The steps of an update during which recording is stopped and the guard watches.
	 */
	public enum Step {
		/** Undoing the local operations before incoming ones are applied. */
		REVERT_LOCAL("reverting local changes"), //$NON-NLS-1$
		/** Applying the operations fetched from the server. */
		APPLY_INCOMING("applying incoming changes"), //$NON-NLS-1$
		/** Restoring the project after a failed update. */
		ROLLBACK("rolling back a failed update"); //$NON-NLS-1$

		private final String description;

		Step(String description) {
			this.description = description;
		}

		/**
		 * @return a description for messages
		 */
		public String getDescription() {
			return description;
		}
	}

	/**
	 * One change the guard saw.
	 */
	public static final class ForeignChange {
		private final String changedBy;
		private final String element;
		private final String feature;
		private final Step step;
		private final Throwable stack;

		ForeignChange(String changedBy, String element, String feature, Step step, Throwable stack) {
			this.changedBy = changedBy;
			this.element = element;
			this.feature = feature;
			this.step = step;
			this.stack = stack;
		}

		/**
		 * @return the class that made the change, or {@code null} if not found on the stack
		 */
		public String getChangedBy() {
			return changedBy;
		}

		/**
		 * @return a description of the changed element
		 */
		public String getElement() {
			return element;
		}

		/**
		 * @return the name of the changed feature, or {@code null}
		 */
		public String getFeature() {
			return feature;
		}

		/**
		 * @return the step during which the change was made
		 */
		public Step getStep() {
			return step;
		}

		/**
		 * @return the stack at the change
		 */
		public Throwable getStack() {
			return stack;
		}
	}

	private static final String E_NOTIFY = "eNotify"; //$NON-NLS-1$
	private static final String NOTIFY_CHANGED = "notifyChanged"; //$NON-NLS-1$
	private static final StackWalker WALKER = StackWalker.getInstance();

	private final ForeignChangeMode mode;
	private final List<ForeignChange> changes = new ArrayList<ForeignChange>();
	private Step step;
	private int reported;

	/**
	 * @param mode what to do about the changes found; {@link ForeignChangeMode#OFF} watches nothing
	 */
	public ForeignChangeGuard(ForeignChangeMode mode) {
		this.mode = mode;
	}

	/**
	 * @return the mode
	 */
	public ForeignChangeMode getMode() {
		return mode;
	}

	/**
	 * Starts watching a step, or stops watching with {@code null}.
	 *
	 * @param newStep the step, or {@code null}
	 */
	public void watch(Step newStep) {
		step = newStep;
	}

	/**
	 * @return the changes seen so far, in the order they were made
	 */
	public List<ForeignChange> getChanges() {
		return Collections.unmodifiableList(changes);
	}

	/**
	 * Fails if the mode asks to stop at this point: in strict mode as soon as anything was seen, in
	 * report mode only when {@code endOfIncoming} is set. Changes already reported are not reported
	 * again.
	 *
	 * @param endOfIncoming whether all incoming operations have been applied
	 * @throws ESForeignChangeException describing the first change not yet reported
	 */
	public void check(boolean endOfIncoming) throws ESForeignChangeException {
		if (changes.size() <= reported) {
			return;
		}
		if (mode == ForeignChangeMode.STRICT || mode == ForeignChangeMode.REPORT && endOfIncoming) {
			final ESForeignChangeException exception = toException(reported);
			reported = changes.size();
			throw exception;
		}
	}

	/**
	 * @return an exception describing the first change seen, or {@code null} if there was none
	 */
	public ESForeignChangeException firstAsException() {
		return changes.isEmpty() ? null : toException(0);
	}

	private ESForeignChangeException toException(int index) {
		final ForeignChange first = changes.get(index);
		final String by = first.getChangedBy() == null ? "Code other than EMFStore" : first.getChangedBy(); //$NON-NLS-1$
		final String what = first.getFeature() == null ? first.getElement()
			: first.getElement() + "." + first.getFeature(); //$NON-NLS-1$
		final int count = changes.size() - index;
		final String message = MessageFormat.format(
			"Update stopped: {0} changed {1} while EMFStore was {2}{3}. The change would have been neither " //$NON-NLS-1$
				+ "recorded nor sent, so the update was rolled back.", //$NON-NLS-1$
			by, what, first.getStep().getDescription(),
			count > 1 ? MessageFormat.format(" ({0} changes in all)", count) : ""); //$NON-NLS-1$ //$NON-NLS-2$
		return new ESForeignChangeException(message, first.getChangedBy(), first.getElement(), first.getFeature(),
			first.getStep().getDescription(), count, first.getStack());
	}

	/**
	 * {@inheritDoc}
	 */
	public void notify(Notification notification, IdEObjectCollection collection, EObject modelElement) {
		if (step == null || mode == ForeignChangeMode.OFF || notification.isTouch()) {
			return;
		}
		final Object feature = notification.getFeature();
		if (feature instanceof EStructuralFeature && ((EStructuralFeature) feature).isTransient()) {
			// not saved, not in the checksum and not synced, so a listener may keep caches here
			return;
		}
		final Optional<String> changedBy = findNestingAdapter();
		if (changedBy == null) {
			return;
		}
		changes.add(new ForeignChange(
			changedBy.orElse(null),
			describe(collection, modelElement),
			feature instanceof EStructuralFeature ? ((EStructuralFeature) feature).getName() : null,
			step,
			new Throwable("Stack at the change")));
	}

	/**
	 * Looks for a change made while another notification is delivered.
	 *
	 * @return {@code null} if the change is not nested; otherwise the class of the frame closest to the
	 *         outer {@code eNotify}, preferring a {@code notifyChanged} method, or empty if none
	 */
	private static Optional<String> findNestingAdapter() {
		return WALKER.walk(ForeignChangeGuard::scan);
	}

	private static Optional<String> scan(Stream<StackFrame> frames) {
		int eNotifyFrames = 0;
		String adapter = null;
		String nearest = null;
		for (final StackFrame frame : (Iterable<StackFrame>) frames::iterator) {
			final String method = frame.getMethodName();
			if (E_NOTIFY.equals(method)) {
				eNotifyFrames++;
				if (eNotifyFrames == 2) {
					return Optional.ofNullable(adapter != null ? adapter : nearest);
				}
				continue;
			}
			if (eNotifyFrames == 1) {
				if (NOTIFY_CHANGED.equals(method)) {
					adapter = frame.getClassName();
				}
				nearest = frame.getClassName();
			}
		}
		return null;
	}

	private static String describe(IdEObjectCollection collection, EObject element) {
		final ModelElementId id = collection.getModelElementId(element);
		final String type = element.eClass().getName();
		return id == null ? type : type + " " + id.getId(); //$NON-NLS-1$
	}

	/**
	 * {@inheritDoc}
	 */
	public void modelElementAdded(IdEObjectCollection collection, EObject eObject) {
		// every addition also arrives as a notification
	}

	/**
	 * {@inheritDoc}
	 */
	public void modelElementRemoved(IdEObjectCollection collection, EObject eObject) {
		// every removal also arrives as a notification
	}

	/**
	 * {@inheritDoc}
	 */
	public void collectionDeleted(IdEObjectCollection collection) {
		// nothing to watch any more
	}
}
