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
		ROLLBACK("rolling back a failed update"), //$NON-NLS-1$
		/** Any other part of the update, such as replaying the local operations. */
		UPDATE("updating the project"); //$NON-NLS-1$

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
		private final String thread;

		ForeignChange(String changedBy, String element, String feature, Step step, Throwable stack) {
			this(changedBy, element, feature, step, stack, null);
		}

		ForeignChange(String changedBy, String element, String feature, Step step, Throwable stack,
			String thread) {
			this.changedBy = changedBy;
			this.element = element;
			this.feature = feature;
			this.step = step;
			this.stack = stack;
			this.thread = thread;
		}

		/**
		 * @return the name of the thread that made the change if it is not the updating thread, otherwise
		 *         {@code null}
		 */
		public String getThread() {
			return thread;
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
	/*
	 * The frames where the update starts changing the project. A listener's change nests inside a
	 * notification that EMFStore caused above one of these, so the walk stops there instead of walking
	 * the caller's whole stack for every notification of an update. It also keeps an update that was
	 * itself started from a listener from counting EMFStore's own changes as foreign.
	 */
	private static final String UPDATE_CLASS = "org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase"; //$NON-NLS-1$
	private static final String APPLY_CHANGES = "applyChanges"; //$NON-NLS-1$
	private static final String ROLL_BACK = "rollBack"; //$NON-NLS-1$
	/*
	 * Where an operation starts changing the project. This is only some frames away, while the frames above grow with
	 * every composite operation, and an update can cause hundreds of thousands of notifications. An operation is always
	 * applied by the update itself: a listener that applies one would do so below the two above.
	 */
	private static final String OPERATIONS = "org.eclipse.emf.emfstore.internal.server.model.versioning.operations.impl."; //$NON-NLS-1$
	private static final String APPLY = "apply"; //$NON-NLS-1$

	private final ForeignChangeMode mode;
	private final List<ForeignChange> changes = new ArrayList<ForeignChange>();
	/** The thread applying the update: the guard is created on it. */
	private final Thread owner = Thread.currentThread();
	private volatile Step step;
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
	public synchronized List<ForeignChange> getChanges() {
		return Collections.unmodifiableList(new ArrayList<ForeignChange>(changes));
	}

	/**
	 * Fails if the mode asks to stop at this point: in strict mode as soon as anything was seen, in
	 * report mode only when {@code endOfIncoming} is set. Changes already reported are not reported
	 * again.
	 *
	 * @param endOfIncoming whether all incoming operations have been applied
	 * @throws ESForeignChangeException describing the first change not yet reported
	 */
	public synchronized void check(boolean endOfIncoming) throws ESForeignChangeException {
		if (changes.size() <= reported) {
			return;
		}
		final int otherThread = firstFromOtherThread(reported);
		if (otherThread >= 0) {
			// never tolerated, whatever the mode: the model may be damaged, not just out of step
			final ESForeignChangeException exception = toException(otherThread);
			reported = changes.size();
			throw exception;
		}
		if (mode == ForeignChangeMode.STRICT || mode == ForeignChangeMode.REPORT && endOfIncoming) {
			final ESForeignChangeException exception = toException(reported);
			reported = changes.size();
			throw exception;
		}
	}

	/**
	 * @return an exception describing the first change made by a thread other than the updating one, or
	 *         {@code null} if there was none
	 */
	public synchronized ESForeignChangeException firstFromOtherThreadAsException() {
		final int index = firstFromOtherThread(0);
		return index < 0 ? null : toException(index);
	}

	private int firstFromOtherThread(int from) {
		for (int i = from; i < changes.size(); i++) {
			if (changes.get(i).getThread() != null) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * @return an exception describing the first change seen, or {@code null} if there was none
	 */
	public synchronized ESForeignChangeException firstAsException() {
		return changes.isEmpty() ? null : toException(0);
	}

	private ESForeignChangeException toException(int index) {
		final ForeignChange first = changes.get(index);
		if (first.getThread() != null) {
			return otherThreadException(first);
		}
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

	private ESForeignChangeException otherThreadException(ForeignChange change) {
		final String what = change.getFeature() == null ? change.getElement()
			: change.getElement() + "." + change.getFeature(); //$NON-NLS-1$
		final String message = MessageFormat.format(
			"Update stopped: thread ''{0}'' changed {1} while thread ''{2}'' was {3}. Without a transactional " //$NON-NLS-1$
				+ "editing domain a workspace must be used from one thread at a time, so the update was rolled " //$NON-NLS-1$
				+ "back.", //$NON-NLS-1$
			change.getThread(), what, owner.getName(), change.getStep().getDescription());
		return new ESForeignChangeException(message, "thread " + change.getThread(), change.getElement(), //$NON-NLS-1$
			change.getFeature(), change.getStep().getDescription(), 1, change.getStack());
	}

	/**
	 * {@inheritDoc}
	 */
	public void notify(Notification notification, IdEObjectCollection collection, EObject modelElement) {
		final Thread current = Thread.currentThread();
		if (current != owner && !notification.isTouch()) {
			rejectOtherThread(current, notification, collection, modelElement);
		}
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
		add(new ForeignChange(
			changedBy.orElse(null),
			describe(collection, modelElement),
			feature instanceof EStructuralFeature ? ((EStructuralFeature) feature).getName() : null,
			step,
			new Throwable("Stack at the change")));
	}

	/**
	 * Records a change made by a thread other than the updating one and fails that thread at once. Such a
	 * change races with the update on objects that are not thread-safe; under a transactional editing
	 * domain it cannot happen, because the update holds the write transaction.
	 */
	private void rejectOtherThread(Thread current, Notification notification, IdEObjectCollection collection,
		EObject modelElement) {
		final Object feature = notification.getFeature();
		final Step during = step == null ? Step.UPDATE : step;
		final String featureName = feature instanceof EStructuralFeature
			? ((EStructuralFeature) feature).getName() : null;
		String element;
		try {
			element = describe(collection, modelElement);
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final RuntimeException e) {
			// END SUPRESS CATCH EXCEPTION
			// the id map may be in the middle of a change on the updating thread
			element = modelElement.eClass().getName();
		}
		final ForeignChange change = new ForeignChange(null, element, featureName, during,
			new Throwable("Stack at the change"), current.getName()); //$NON-NLS-1$
		add(change);
		throw new IllegalStateException(MessageFormat.format(
			"Thread ''{0}'' changed {1} while thread ''{2}'' was {3}. Without a transactional editing domain a " //$NON-NLS-1$
				+ "workspace must be used from one thread at a time; the update will be rolled back.", //$NON-NLS-1$
			current.getName(), featureName == null ? element : element + "." + featureName, //$NON-NLS-1$
			owner.getName(), during.getDescription()));
	}

	private synchronized void add(ForeignChange change) {
		changes.add(change);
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
			if ((APPLY_CHANGES.equals(method) || ROLL_BACK.equals(method))
				&& UPDATE_CLASS.equals(frame.getClassName())) {
				return null;
			}
			if (APPLY.equals(method) && frame.getClassName().startsWith(OPERATIONS)) {
				return null;
			}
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
