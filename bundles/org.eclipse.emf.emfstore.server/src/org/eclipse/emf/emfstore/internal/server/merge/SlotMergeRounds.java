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
package org.eclipse.emf.emfstore.internal.server.merge;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict.Side;

/**
 * Merges two versions in rounds, for conflicts that are resolved together rather than one at a time: {@link #merge()}
 * returns the open conflicts, each is given a side with {@link #choose(Question, Side)}, and then it is time to merge
 * again. Usually one round is enough. Another follows only if a choice leads to a new conflict.
 */
public final class SlotMergeRounds {

	/**
	 * An open conflict.
	 *
	 * @param conflict the conflict as the merge found it
	 * @param affected the conflict with every change that choosing a side for it, or for the other open conflicts too,
	 *            would undo. For example, taking their move of an element into a place for one undoes my move of another
	 *            element into it.
	 */
	public record Question(SlotConflict conflict, SlotConflict affected) {
	}

	private final Collection<? extends Set<Slot>> myGroups;
	private final Collection<? extends Set<Slot>> theirGroups;
	private final SlotMerge.OrderMode orderMode;
	private final Map<SlotConflict, Side> choices = new HashMap<SlotConflict, Side>();
	private SlotState base;
	private SlotState mine;
	private SlotState theirs;
	private SlotMerge.Result result;

	/**
	 * @param base the version both sides started from
	 * @param mine this client's version
	 * @param theirs the server's version
	 * @param myGroups sets of slots this client changed that win or lose together
	 * @param theirGroups sets of slots the server's version changed that win or lose together
	 * @param orderMode what to do when both sides changed the order of the same list
	 */
	public SlotMergeRounds(SlotState base, SlotState mine, SlotState theirs, Collection<? extends Set<Slot>> myGroups,
		Collection<? extends Set<Slot>> theirGroups, SlotMerge.OrderMode orderMode) {
		this.base = base;
		this.mine = mine;
		this.theirs = theirs;
		this.myGroups = myGroups;
		this.theirGroups = theirGroups;
		this.orderMode = orderMode;
	}

	/**
	 * Merges with the choices made so far.
	 *
	 * @return the conflicts without a choice; empty if the merge is complete
	 */
	public List<Question> merge() {
		final List<SlotConflict> open = new ArrayList<SlotConflict>();
		result = merge(Side.MINE, open);
		if (open.isEmpty()) {
			return Collections.emptyList();
		}
		final List<SlotConflict> outcomes = new ArrayList<SlotConflict>(result.conflicts());
		outcomes.addAll(merge(Side.THEIRS, new ArrayList<SlotConflict>()).conflicts());
		final Map<Slot, List<SlotConflict>> byMine = new HashMap<Slot, List<SlotConflict>>();
		final Map<Slot, List<SlotConflict>> byTheirs = new HashMap<Slot, List<SlotConflict>>();
		for (final SlotConflict outcome : outcomes) {
			index(byMine, outcome.mine(), outcome);
			index(byTheirs, outcome.theirs(), outcome);
		}
		final List<Question> questions = new ArrayList<Question>();
		for (final SlotConflict conflict : open) {
			final Set<Slot> mySlots = new LinkedHashSet<Slot>(conflict.mine());
			final Set<Slot> theirSlots = new LinkedHashSet<Slot>(conflict.theirs());
			final Set<SlotConflict> affected = new LinkedHashSet<SlotConflict>();
			addOverlapping(affected, byMine, conflict.mine());
			addOverlapping(affected, byTheirs, conflict.theirs());
			for (final SlotConflict outcome : affected) {
				mySlots.addAll(outcome.mine());
				theirSlots.addAll(outcome.theirs());
			}
			questions.add(new Question(conflict, new SlotConflict(mySlots, theirSlots, null)));
		}
		return questions;
	}

	private static void index(Map<Slot, List<SlotConflict>> index, Set<Slot> slots, SlotConflict conflict) {
		for (final Slot slot : slots) {
			List<SlotConflict> conflicts = index.get(slot);
			if (conflicts == null) {
				conflicts = new ArrayList<SlotConflict>();
				index.put(slot, conflicts);
			}
			conflicts.add(conflict);
		}
	}

	private static void addOverlapping(Set<SlotConflict> found, Map<Slot, List<SlotConflict>> index, Set<Slot> slots) {
		for (final Slot slot : slots) {
			if (index.containsKey(slot)) {
				found.addAll(index.get(slot));
			}
		}
	}

	private SlotMerge.Result merge(final Side otherwise, final List<SlotConflict> open) {
		return SlotMerge.merge(base, mine, theirs, myGroups, theirGroups, new Function<SlotConflict, Side>() {
			public Side apply(SlotConflict conflict) {
				final Side side = choices.get(conflict);
				if (side == null) {
					open.add(conflict);
					return otherwise;
				}
				return side;
			}
		}, orderMode);
	}

	/**
	 * Chooses a side, for the next merge.
	 *
	 * @param question an open conflict
	 * @param side the side that wins it
	 */
	public void choose(Question question, Side side) {
		choices.put(question.conflict(), side);
	}

	/**
	 * Merges again with other versions and the choices made. My side wins a conflict that only these versions have.
	 *
	 * @param otherBase the version both sides started from
	 * @param otherMine this client's version
	 * @param otherTheirs the server's version
	 */
	public void replace(SlotState otherBase, SlotState otherMine, SlotState otherTheirs) {
		base = otherBase;
		mine = otherMine;
		theirs = otherTheirs;
		result = merge(Side.MINE, new ArrayList<SlotConflict>());
	}

	/** @return the result of the last merge */
	public SlotMerge.Result getResult() {
		return result;
	}
}
