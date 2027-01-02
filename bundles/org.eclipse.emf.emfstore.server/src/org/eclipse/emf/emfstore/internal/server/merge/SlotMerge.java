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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict.Side;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState.Element;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState.Place;

/**
 * Merges this client's changes and the server's, property by property.
 * <p>
 * A pure function: it compares three versions of a model, the base both sides started from, mine and theirs, and
 * returns a fourth. It changes none of them and knows nothing of EMF or of operations. The rules it follows are the
 * "Slot rules" of the fork's design document.
 * <p>
 * How it works:
 * <ol>
 * <li>List the slots each side changed. A reference that went away because the same side deleted its target does not
 * count as changed.
 * <li>Join changes that must be decided together: two different values for one slot, a deletion and the changes inside
 * what it deleted, and the slots of an atomic group. Every joined set that has a conflict is decided once.
 * <li>Put the result together. Where it would break the model's structure (two elements in a place for one, an element
 * inside itself, two holders of an exclusive reference), decide that as a conflict too, and repeat.
 * </ol>
 */
public final class SlotMerge {

	/** What to do when both sides changed the order of the same list. */
	public enum OrderMode {
		/** Their order, followed by members only mine added. No conflict. */
		THEIRS_FIRST,
		/** My order, followed by members only theirs added. No conflict. */
		MINE_FIRST,
		/** A conflict, decided like any other. */
		REPORT
	}

	/**
	 * The result of a merge.
	 *
	 * @param state the merged version
	 * @param conflicts the conflicts, with the side each was decided for
	 * @param movedToRoot the elements that are at the top level because the place they were meant for is gone or
	 *            taken, with that place
	 * @param removedReferences the references a side set that are left out because their target does not exist: value
	 *            and member slots
	 */
	public record Result(SlotState state, List<SlotConflict> conflicts, Map<String, Place> movedToRoot,
		Set<Slot> removedReferences) {
	}

	/** One side's change to a slot. */
	private record Change(Side side, Slot slot) {
	}

	private final SlotState base;
	private final SlotState mine;
	private final SlotState theirs;
	private final Function<SlotConflict, Side> resolver;
	private final OrderMode orderMode;

	/** Elements that are the same in all three versions. No change or conflict involves them directly. */
	private final Set<String> unchanged = new HashSet<String>();

	/** Every change, with the change that stands for the set it is joined to. */
	private final Map<Change, Change> joined = new LinkedHashMap<Change, Change>();
	/** The side each conflict was decided for, by the change that stands for the set. */
	private final Map<Change, Side> decisions = new HashMap<Change, Side>();
	private final Set<Change> grouped = new HashSet<Change>();

	/** Elements that lost their place to another one. */
	private final Map<String, Place> evicted = new LinkedHashMap<String, Place>();
	/** Exclusive references that lost their target to another element. */
	private final Set<Slot> cleared = new HashSet<Slot>();

	private SlotMerge(SlotState base, SlotState mine, SlotState theirs, Function<SlotConflict, Side> resolver,
		OrderMode orderMode) {
		this.base = base;
		this.mine = mine;
		this.theirs = theirs;
		this.resolver = resolver;
		this.orderMode = orderMode;
		for (final String id : base.elements()) {
			if (base.isSame(id, mine) && base.isSame(id, theirs)) {
				unchanged.add(id);
			}
		}
	}

	/**
	 * Merges two versions.
	 *
	 * @param base the version both sides started from
	 * @param mine this client's version
	 * @param theirs the server's version
	 * @param myGroups sets of slots this client changed that win or lose together
	 * @param theirGroups sets of slots the server's version changed that win or lose together
	 * @param resolver decides a conflict; asked once for each
	 * @param orderMode what to do when both sides changed the order of the same list
	 * @return the result
	 */
	public static Result merge(SlotState base, SlotState mine, SlotState theirs,
		Collection<? extends Set<Slot>> myGroups, Collection<? extends Set<Slot>> theirGroups,
		Function<SlotConflict, Side> resolver, OrderMode orderMode) {
		final SlotMerge merge = new SlotMerge(base, mine, theirs, resolver, orderMode);
		merge.listChanges(Side.MINE);
		merge.listChanges(Side.THEIRS);
		merge.joinGroups(Side.MINE, myGroups);
		merge.joinGroups(Side.THEIRS, theirGroups);
		merge.findConflicts();
		return merge.assemble();
	}

	private SlotState state(Side side) {
		return side == Side.MINE ? mine : theirs;
	}

	// ---- changes ----

	private void listChanges(Side side) {
		final SlotState state = state(side);
		for (final String id : state.elements()) {
			if (unchanged.contains(id)) {
				continue;
			}
			if (isCreatedBy(side, id)) {
				// its values cannot conflict; only its place matters to the other side
				add(side, Slot.place(id));
			} else {
				listChanges(side, id);
			}
		}
		for (final String id : base.elements()) {
			if (!state.exists(id)) {
				add(side, Slot.existence(id));
			}
		}
		if (isReordered(base.roots(), state.roots())) {
			add(side, Slot.order(null, null));
		}
	}

	private void listChanges(Side side, String id) {
		final Element after = state(side).element(id);
		// both sides may have an element the base lacks: a commit whose answer was lost
		final Element before = base.exists(id) ? base.element(id) : new Element(null,
			Collections.<SlotFeature, Object> emptyMap(), Collections.<SlotFeature, List<Object>> emptyMap());
		if (!after.place().equals(before.place())) {
			add(side, Slot.place(id));
		}
		for (final SlotFeature feature : union(before.values().keySet(), after.values().keySet())) {
			final Object was = before.values().get(feature);
			final Object is = after.values().get(feature);
			if (!Objects.equals(was, is) && !(is == null && isDeletedTarget(side, feature, was))) {
				add(side, Slot.value(id, feature));
			}
		}
		for (final SlotFeature feature : union(before.lists().keySet(), after.lists().keySet())) {
			listChanges(side, id, feature, before.list(feature), after.list(feature));
		}
	}

	private void listChanges(Side side, String id, SlotFeature feature, List<Object> before, List<Object> after) {
		if (feature.kind() == SlotFeature.Kind.LIST) {
			if (!before.equals(after)) {
				add(side, Slot.value(id, feature));
			}
			return;
		}
		if (hasMembers(feature)) {
			final Set<Object> were = new LinkedHashSet<Object>(before);
			final Set<Object> are = new LinkedHashSet<Object>(after);
			for (final Object member : union(were, are)) {
				if (!isPlaced(member) && were.contains(member) != are.contains(member)
					&& !(were.contains(member) && isDeletedTarget(side, feature, member))) {
					add(side, Slot.member(id, feature, member));
				}
			}
		}
		if (isReordered(before, after)) {
			add(side, Slot.order(id, feature));
		}
	}

	private void add(Side side, Slot slot) {
		final Change change = new Change(side, slot);
		joined.put(change, change);
	}

	/** Whether a reference went away only because the same side deleted its target. */
	private boolean isDeletedTarget(Side side, SlotFeature feature, Object value) {
		final Object target = target(value);
		return isReference(feature, value) && base.exists(target) && !state(side).exists(target);
	}

	private static boolean hasMembers(SlotFeature feature) {
		return feature.kind() == SlotFeature.Kind.MEMBERS || feature.kind() == SlotFeature.Kind.ENTRIES;
	}

	/** Whether a member of a list is there because of the place of a contained element. */
	private static boolean isPlaced(Object member) {
		return member instanceof SlotFeature.Entry && ((SlotFeature.Entry) member).isContainment();
	}

	private static boolean isReference(SlotFeature feature, Object value) {
		return value instanceof SlotFeature.Entry ? ((SlotFeature.Entry) value).feature().reference()
			: feature.reference();
	}

	private static Object target(Object value) {
		return value instanceof SlotFeature.Entry ? ((SlotFeature.Entry) value).value() : value;
	}

	private boolean isCreatedBy(Side side, String id) {
		return !base.exists(id) && state(side).exists(id) && !state(side.other()).exists(id);
	}

	private boolean isDeletedBy(Side side, String id) {
		return base.exists(id) && !state(side).exists(id);
	}

	/** Whether the members two lists share are in a different order. */
	private static boolean isReordered(List<Object> before, List<Object> after) {
		if (before.equals(after)) {
			return false;
		}
		final List<Object> shared = new ArrayList<Object>(before);
		shared.retainAll(new HashSet<Object>(after));
		final List<Object> now = new ArrayList<Object>(after);
		now.retainAll(new HashSet<Object>(before));
		return !shared.equals(now);
	}

	private static <T> Set<T> union(Set<T> one, Set<T> other) {
		final Set<T> union = new LinkedHashSet<T>(one);
		union.addAll(other);
		return union;
	}

	// ---- conflicts ----

	private void joinGroups(Side side, Collection<? extends Set<Slot>> groups) {
		for (final Set<Slot> group : groups) {
			Change first = null;
			for (final Slot slot : group) {
				final Change change = new Change(side, slot);
				// an element the group created is kept when the group loses, so it is no part of the choice
				if (!joined.containsKey(change) || isCreatedBy(side, slot.element())) {
					continue;
				}
				grouped.add(change);
				if (first == null) {
					first = change;
				} else {
					join(first, change);
				}
			}
		}
	}

	private void findConflicts() {
		final Set<Change> conflicting = new LinkedHashSet<Change>();
		for (final Change change : new ArrayList<Change>(joined.keySet())) {
			if (change.slot().kind() == Slot.Kind.EXISTENCE) {
				// the changes inside a deleted element find its deletion, below
				continue;
			}
			final Change opposing = new Change(change.side().other(), change.slot());
			if (joined.containsKey(opposing) && differs(change.slot())) {
				join(change, opposing);
				conflicting.add(change);
			}
			if (joinDeletions(change)) {
				conflicting.add(change);
			}
		}
		final Map<Change, List<Change>> sets = sets();
		for (final Change change : conflicting) {
			final Change set = find(change);
			if (!decisions.containsKey(set)) {
				decisions.put(set, Objects.requireNonNull(resolver.apply(conflict(sets.get(set), null))));
			}
		}
	}

	/** Every set of joined changes, by the change that stands for it. */
	private Map<Change, List<Change>> sets() {
		final Map<Change, List<Change>> sets = new LinkedHashMap<Change, List<Change>>();
		for (final Change change : new ArrayList<Change>(joined.keySet())) {
			final Change set = find(change);
			List<Change> changes = sets.get(set);
			if (changes == null) {
				changes = new ArrayList<Change>();
				sets.put(set, changes);
			}
			changes.add(change);
		}
		return sets;
	}

	private boolean differs(Slot slot) {
		final String id = slot.element();
		switch (slot.kind()) {
		case PLACE:
			return !mine.place(id).equals(theirs.place(id));
		case VALUE:
			return slot.feature().kind() == SlotFeature.Kind.LIST
				? !mine.list(id, slot.feature()).equals(theirs.list(id, slot.feature()))
				: !Objects.equals(mine.value(id, slot.feature()), theirs.value(id, slot.feature()));
		case ORDER:
			return orderMode == OrderMode.REPORT && isReordered(order(mine, slot), order(theirs, slot));
		default:
			// a member both sides changed was added by both or removed by both
			return false;
		}
	}

	private static List<Object> order(SlotState state, Slot slot) {
		if (slot.element() == null) {
			return state.roots();
		}
		return state.exists(slot.element()) ? state.list(slot.element(), slot.feature())
			: Collections.<Object> emptyList();
	}

	/**
	 * Joins a change with the other side's deletions of the element it changes and of the containers above that: the
	 * change can only be kept if they are.
	 */
	private boolean joinDeletions(Change change) {
		if (change.slot().kind() == Slot.Kind.ORDER && change.slot().feature() != null
			&& change.slot().feature().kind() == SlotFeature.Kind.OPPOSITE_MANY) {
			// this order also changes when other elements' references do; that is no reason to keep the element
			return false;
		}
		final Side deleter = change.side().other();
		final SlotState state = state(change.side());
		String id = change.slot().element();
		if (id != null && !isDeletedBy(deleter, id)) {
			// an element put into a deleted container needs the container; any other change needs nothing
			id = change.slot().kind() == Slot.Kind.PLACE ? state.place(id).container() : null;
		}
		boolean found = false;
		while (id != null && isDeletedBy(deleter, id)) {
			join(change, new Change(deleter, Slot.existence(id)));
			found = true;
			id = state.place(id).container();
		}
		return found;
	}

	private Change find(Change change) {
		Change current = change;
		while (joined.get(current) != current) {
			current = joined.get(current);
		}
		joined.put(change, current);
		return current;
	}

	/** Joins two sets of changes, of which at most one is decided or both for the same side. */
	private void join(Change one, Change other) {
		final Change first = find(one);
		final Change second = find(other);
		if (first != second) {
			final Side decision = decisions.remove(second);
			joined.put(second, first);
			if (decision != null) {
				decisions.put(first, decision);
			}
		}
	}

	private Side decision(Change change) {
		return change == null ? null : decisions.get(find(change));
	}

	private Side decide(Change change) {
		final Change set = find(change);
		Side decision = decisions.get(set);
		if (decision == null) {
			decision = Objects.requireNonNull(resolver.apply(conflict(sets().get(set), null)));
			decisions.put(set, decision);
		}
		return decision;
	}

	private static SlotConflict conflict(List<Change> changes, Side winner) {
		final Set<Slot> mySlots = new LinkedHashSet<Slot>();
		final Set<Slot> theirSlots = new LinkedHashSet<Slot>();
		for (final Change change : changes) {
			(change.side() == Side.MINE ? mySlots : theirSlots).add(change.slot());
		}
		return new SlotConflict(Collections.unmodifiableSet(mySlots), Collections.unmodifiableSet(theirSlots), winner);
	}

	/** Whether a side changed a slot and has not lost it. */
	private boolean holds(Side side, Slot slot) {
		final Change change = new Change(side, slot);
		return joined.containsKey(change) && decision(change) != side.other();
	}

	/** The side whose value a slot of an element that both sides have gets, or {@code null} for the base's. */
	private Side source(Slot slot) {
		if (holds(Side.MINE, slot)) {
			return Side.MINE;
		}
		// an element the base lacks has no base value
		return holds(Side.THEIRS, slot) || !base.exists(slot.element()) ? Side.THEIRS : null;
	}

	// ---- result ----

	private boolean exists(String id) {
		if (mine.exists(id) && theirs.exists(id)) {
			return true;
		}
		if (!mine.exists(id) && !theirs.exists(id)) {
			return false;
		}
		final Side deleter = mine.exists(id) ? Side.THEIRS : Side.MINE;
		return !base.exists(id) || !holds(deleter, Slot.existence(id)) || isPartOfKept(deleter, id);
	}

	/**
	 * Whether an element went away only because its container did, and the container is kept but would be incomplete
	 * without it, or keeps its contents because the other side changed or moved it. What is inside such an element stays
	 * as well.
	 */
	private boolean isPartOfKept(Side deleter, String id) {
		final SlotState state = state(deleter.other());
		String part = id;
		while (part != null) {
			final Place place = state.place(part);
			final String container = place.container();
			if (container == null || !isDeletedBy(deleter, container)) {
				return false;
			}
			if (place.feature().required() && exists(container)
				&& (place.feature().kind() == SlotFeature.Kind.CONTAINS_ONE || isChanged(deleter.other(), container))) {
				return true;
			}
			part = container;
		}
		return false;
	}

	/** Whether a side moved an element or changed its values, and has not lost that. New contents don't count. */
	private boolean isChanged(Side side, String id) {
		if (holds(side, Slot.place(id))) {
			return true;
		}
		for (final SlotFeature feature : state(side).element(id).values().keySet()) {
			if (holds(side, Slot.value(id, feature))) {
				return true;
			}
		}
		return false;
	}

	/** The side that alone has an element, or {@code null} if both do. */
	private Side onlySide(String id) {
		if (mine.exists(id) && theirs.exists(id)) {
			return null;
		}
		return mine.exists(id) ? Side.MINE : Side.THEIRS;
	}

	private Set<String> existing() {
		final Set<String> existing = new LinkedHashSet<String>();
		for (final String id : union(theirs.elements(), mine.elements())) {
			if (unchanged.contains(id) || exists(id)) {
				existing.add(id);
			}
		}
		return existing;
	}

	/** Where every element goes, and in {@code moved} those that go to the top level for want of a place. */
	private Map<String, Place> places(Set<String> existing, Map<String, Place> moved) {
		final Map<String, Place> places = new LinkedHashMap<String, Place>();
		for (final String id : existing) {
			Place place = evicted.get(id);
			if (place == null) {
				place = intendedPlace(id, existing);
				if (place.container() == null || existing.contains(place.container())) {
					places.put(id, place);
					continue;
				}
			}
			places.put(id, Place.ROOT);
			moved.put(id, place);
		}
		return places;
	}

	private Place intendedPlace(String id, Set<String> existing) {
		if (unchanged.contains(id)) {
			return base.place(id);
		}
		final Side only = onlySide(id);
		if (only != null) {
			return state(only).place(id);
		}
		final Slot slot = Slot.place(id);
		final Side source = source(slot);
		if (source != null) {
			return state(source).place(id);
		}
		for (final Side side : Side.values()) {
			// a move that lost because its target is deleted goes to the top level, not back
			final Change move = new Change(side, slot);
			if (joined.containsKey(move) && !grouped.contains(move)) {
				final Place target = state(side).place(id);
				if (target.container() != null && !existing.contains(target.container())) {
					return target;
				}
			}
		}
		return base.place(id);
	}

	private Object value(String id, SlotFeature feature) {
		final Side only = onlySide(id);
		final Slot slot = Slot.value(id, feature);
		final Side source = only != null ? only : source(slot);
		return (source == null ? base : state(source)).value(id, feature);
	}

	private Result assemble() {
		Set<String> existing;
		Map<String, Place> places;
		Map<String, Place> moved;
		do {
			existing = existing();
			moved = new LinkedHashMap<String, Place>();
			places = places(existing, moved);
		} while (settlePlaces(places) || settleCycle(places) || settleExclusive(existing));

		final Set<Slot> removed = new LinkedHashSet<Slot>();
		final SlotState state = new Assembly(existing, places, removed).build();
		final List<SlotConflict> conflicts = new ArrayList<SlotConflict>();
		final Map<Change, List<Change>> sets = sets();
		for (final Change change : joined.keySet()) {
			if (sets.containsKey(change) && decisions.containsKey(change)) {
				conflicts.add(conflict(sets.get(change), decisions.get(change)));
			}
		}
		return new Result(state, Collections.unmodifiableList(conflicts), Collections.unmodifiableMap(moved),
			Collections.unmodifiableSet(removed));
	}

	/** Finds two elements in a place for one, and makes one of them leave. */
	private boolean settlePlaces(Map<String, Place> places) {
		final Map<Place, String> taken = new HashMap<Place, String>();
		for (final Map.Entry<String, Place> entry : places.entrySet()) {
			final Place place = entry.getValue();
			if (place.container() == null || place.feature().kind() != SlotFeature.Kind.CONTAINS_ONE) {
				continue;
			}
			final String other = taken.put(place, entry.getKey());
			if (other != null) {
				final String loser = settle(other, entry.getKey(), placing(other), placing(entry.getKey()));
				if (loser != null) {
					evicted.put(loser, place);
				}
				return true;
			}
		}
		return false;
	}

	/** The change that put an element where it is: its own, or the lost deletion it survived. */
	private Change placing(String id) {
		for (final Side side : Side.values()) {
			if (holds(side, Slot.place(id))) {
				return new Change(side, Slot.place(id));
			}
		}
		return surviving(id);
	}

	private Change surviving(String id) {
		for (final Side side : Side.values()) {
			final Change deletion = new Change(side, Slot.existence(id));
			if (joined.containsKey(deletion)) {
				return deletion;
			}
		}
		return null;
	}

	/** Finds two elements that hold the same target of an exclusive reference, and clears one of the references. */
	private boolean settleExclusive(Set<String> existing) {
		final Map<List<Object>, String> held = new HashMap<List<Object>, String>();
		for (final String id : existing) {
			for (final SlotFeature feature : features(id, false)) {
				if (!feature.exclusive()) {
					continue;
				}
				final Object target = cleared.contains(Slot.value(id, feature)) ? null : value(id, feature);
				if (target == null) {
					continue;
				}
				final List<Object> key = new ArrayList<Object>();
				key.add(feature);
				key.add(target);
				final String other = held.put(key, id);
				if (other != null) {
					final String loser = settle(other, id, holding(other, feature), holding(id, feature));
					if (loser != null) {
						cleared.add(Slot.value(loser, feature));
					}
					return true;
				}
			}
		}
		return false;
	}

	private Change holding(String id, SlotFeature feature) {
		for (final Side side : Side.values()) {
			if (holds(side, Slot.value(id, feature))) {
				return new Change(side, Slot.value(id, feature));
			}
			if (isCreatedBy(side, id)) {
				return new Change(side, Slot.place(id));
			}
		}
		return surviving(id);
	}

	/**
	 * Decides which of two elements gives way.
	 *
	 * @param one an element
	 * @param other another element
	 * @param first the change that led to the clash for the first element, or {@code null}
	 * @param second the change that led to the clash for the second element, or {@code null}
	 * @return the element to take away, or {@code null} if undoing the losing changes is enough
	 */
	private String settle(String one, String other, Change first, Change second) {
		if (first == null || second == null) {
			// one was there before: the other gives way
			return second == null && first != null ? one : other;
		}
		final Side firstSide = wantedBy(first);
		final Side secondSide = wantedBy(second);
		if (firstSide == secondSide) {
			return other;
		}
		final Side winner = decideTogether(first, second);
		final Change loser = winner == firstSide ? second : first;
		if (grouped.contains(loser) && decision(loser) == wantedBy(loser).other()) {
			return null;
		}
		return winner == firstSide ? other : one;
	}

	/** The side that wants what a change led to: its own side, or for a lost deletion the other one. */
	private static Side wantedBy(Change change) {
		return change.slot().kind() == Slot.Kind.EXISTENCE ? change.side().other() : change.side();
	}

	/** Decides two changes as one conflict, keeping a decision already taken. */
	private Side decideTogether(Change first, Change second) {
		final Side one = decision(first);
		final Side other = decision(second);
		if (one != null && other != null && one != other) {
			// separate conflicts, each already decided for its own side
			return Side.MINE;
		}
		join(first, second);
		return decide(first);
	}

	/** Finds an element inside itself, and undoes a move that led to it. */
	private boolean settleCycle(Map<String, Place> places) {
		final List<String> cycle = cycle(places);
		if (cycle.isEmpty()) {
			return false;
		}
		final Change myMove = moveIn(cycle, places, Side.MINE, true);
		final Change theirMove = moveIn(cycle, places, Side.THEIRS, true);
		// a side whose own moves have no part in the cycle may still have led to it by winning another conflict
		final Change mineBlamed = myMove != null ? myMove : moveIn(cycle, places, Side.MINE, false);
		final Change theirsBlamed = theirMove != null ? theirMove : moveIn(cycle, places, Side.THEIRS, false);
		if (mineBlamed != null && theirsBlamed != null
			&& (decision(mineBlamed) == null || decision(theirsBlamed) == null)) {
			decideTogether(mineBlamed, theirsBlamed);
			return true;
		}
		// no single choice breaks the cycle
		final Change move = theirMove != null ? theirMove : myMove;
		final String out = move != null ? move.slot().element() : Collections.min(cycle);
		evicted.put(out, places.get(out));
		return true;
	}

	/**
	 * Finds the move of an element of a cycle that only one side made, in a fixed order, so that the result does not
	 * depend on the order of the elements.
	 *
	 * @param toOtherContainer whether to leave out moves within the same container, which have no part in the cycle
	 */
	private Change moveIn(List<String> cycle, Map<String, Place> places, Side side, boolean toOtherContainer) {
		for (final String id : new TreeSet<String>(cycle)) {
			final Slot slot = Slot.place(id);
			if (base.exists(id) && holds(side, slot) && !holds(side.other(), slot) && !(toOtherContainer
				&& Objects.equals(base.place(id).container(), places.get(id).container()))) {
				return new Change(side, slot);
			}
		}
		return null;
	}

	private List<String> cycle(Map<String, Place> places) {
		// no version has a cycle, so one always has an element that a side changed
		final Set<String> changed = new HashSet<String>(places.keySet());
		changed.removeAll(unchanged);
		return cycle(places, changed).isEmpty() ? Collections.<String> emptyList()
			: cycle(places, new TreeSet<String>(places.keySet()));
	}

	/** Finds the first cycle that one of the given elements leads to. */
	private static List<String> cycle(Map<String, Place> places, Set<String> starts) {
		final Set<String> done = new HashSet<String>();
		for (final String start : starts) {
			final List<String> path = new ArrayList<String>();
			final Set<String> onPath = new HashSet<String>();
			String current = start;
			while (current != null && !done.contains(current) && onPath.add(current)) {
				path.add(current);
				current = places.get(current).container();
			}
			if (current != null && onPath.contains(current)) {
				return path.subList(path.indexOf(current), path.size());
			}
			done.addAll(path);
		}
		return Collections.emptyList();
	}

	/** The features any version has a value for, single or multiple. */
	private Set<SlotFeature> features(String id, boolean many) {
		if (unchanged.contains(id)) {
			return many ? base.element(id).lists().keySet() : base.element(id).values().keySet();
		}
		final Set<SlotFeature> features = new LinkedHashSet<SlotFeature>();
		for (final SlotState state : new SlotState[] { theirs, mine, base }) {
			if (state.exists(id)) {
				features.addAll(many ? state.element(id).lists().keySet() : state.element(id).values().keySet());
			}
		}
		return features;
	}

	/** Puts the merged version together, once every element has its place. */
	private final class Assembly {

		private final Set<String> existing;
		private final Map<String, Place> places;
		private final Set<Slot> removed;
		private final SlotState.Builder result = new SlotState.Builder();
		/** Members of the lists that follow from other slots: contained elements and opposites. */
		private final Map<String, Map<SlotFeature, Set<Object>>> followers = //
			new LinkedHashMap<String, Map<SlotFeature, Set<Object>>>();
		private final Map<String, SlotFeature> opposites = new HashMap<String, SlotFeature>();
		/** Elements that are the same in the result as in every version. */
		private final Set<String> reused = new HashSet<String>();

		Assembly(Set<String> existing, Map<String, Place> places, Set<Slot> removed) {
			this.existing = existing;
			this.places = places;
			this.removed = removed;
		}

		SlotState build() {
			for (final String id : existing) {
				if (unchanged.contains(id)) {
					reused.add(id);
				}
			}
			for (final Slot slot : cleared) {
				reused.remove(slot.element());
			}
			for (final String id : evicted.keySet()) {
				// the lists of the container it leaves change with it
				reused.remove(id);
				reused.remove(evicted.get(id).container());
				if (unchanged.contains(id)) {
					reused.remove(base.place(id).container());
				}
			}
			for (final String id : existing) {
				if (reused.contains(id)) {
					result.element(id, base.element(id));
				} else {
					result.place(id, places.get(id));
				}
				for (final SlotFeature feature : features(id, true)) {
					if (feature.kind() == SlotFeature.Kind.OPPOSITE_MANY) {
						opposites.put(feature.opposite(), feature);
					}
				}
			}
			final Set<Object> roots = new LinkedHashSet<Object>();
			for (final String id : existing) {
				final Place place = places.get(id);
				if (place.container() == null) {
					roots.add(id);
				} else if (place.feature().kind() == SlotFeature.Kind.CONTAINS_MANY) {
					final SlotFeature map = place.feature().map();
					follow(place.container(), map == null ? place.feature() : map,
						map == null ? id : new SlotFeature.Entry(place.feature(), id, 0));
				}
				if (reused.contains(id)) {
					followOpposites(id);
				} else {
					addValues(id);
				}
			}
			for (final Map.Entry<String, Map<SlotFeature, Set<Object>>> entry : followers.entrySet()) {
				for (final Map.Entry<SlotFeature, Set<Object>> list : entry.getValue().entrySet()) {
					final List<Object> ordered = ordered(Slot.order(entry.getKey(), list.getKey()), list.getValue());
					result.list(entry.getKey(), list.getKey(),
						list.getKey().kind() == SlotFeature.Kind.ENTRIES ? numbered(ordered) : ordered);
				}
			}
			return result.roots(ordered(Slot.order(null, null), roots)).build();
		}

		/** Numbers equal entries by their position again: an earlier one may have gone, or their order changed. */
		private List<Object> numbered(List<Object> entries) {
			final List<Object> result = new ArrayList<Object>();
			final Map<SlotFeature.Entry, Integer> numbers = new HashMap<SlotFeature.Entry, Integer>();
			for (final Object member : entries) {
				final SlotFeature.Entry entry = (SlotFeature.Entry) member;
				final SlotFeature.Entry first = new SlotFeature.Entry(entry.feature(), entry.value(), 0);
				final int number = numbers.containsKey(first) ? numbers.get(first).intValue() + 1 : 0;
				numbers.put(first, Integer.valueOf(number));
				result.add(new SlotFeature.Entry(entry.feature(), entry.value(), number));
			}
			return result;
		}

		private void followOpposites(String id) {
			for (final Map.Entry<SlotFeature, Object> value : base.element(id).values().entrySet()) {
				final SlotFeature opposite = opposites.get(value.getKey().name());
				if (opposite != null && value.getKey().reference() && value.getValue() instanceof String) {
					follow((String) value.getValue(), opposite, id);
				}
			}
			for (final Map.Entry<SlotFeature, List<Object>> list : base.element(id).lists().entrySet()) {
				final SlotFeature opposite = opposites.get(list.getKey().name());
				if (opposite != null && list.getKey().kind() == SlotFeature.Kind.MEMBERS && list.getKey().reference()) {
					for (final Object member : list.getValue()) {
						if (member instanceof String) {
							follow((String) member, opposite, id);
						}
					}
				}
			}
		}

		private void follow(String holder, SlotFeature feature, Object follower) {
			if (reused.contains(holder) || !existing.contains(holder)) {
				// its lists do not change; if it is not in the state, neither side changed it
				return;
			}
			Map<SlotFeature, Set<Object>> lists = followers.get(holder);
			if (lists == null) {
				lists = new LinkedHashMap<SlotFeature, Set<Object>>();
				followers.put(holder, lists);
			}
			Set<Object> list = lists.get(feature);
			if (list == null) {
				list = new LinkedHashSet<Object>();
				lists.put(feature, list);
			}
			list.add(follower);
		}

		private void addValues(String id) {
			for (final SlotFeature feature : features(id, false)) {
				final Slot slot = Slot.value(id, feature);
				final Object value = cleared.contains(slot) ? null : value(id, feature);
				if (value != null && isKept(slot, feature, value, onlySide(id) != null || source(slot) != null)) {
					result.value(id, feature, value);
				}
			}
			for (final SlotFeature feature : features(id, true)) {
				if (feature.kind() == SlotFeature.Kind.LIST) {
					final Side only = onlySide(id);
					final Side source = only != null ? only : source(Slot.value(id, feature));
					result.list(id, feature, (source == null ? base : state(source)).list(id, feature));
				} else if (feature.kind() == SlotFeature.Kind.MEMBERS) {
					result.list(id, feature, ordered(Slot.order(id, feature), members(id, feature)));
				} else if (feature.kind() == SlotFeature.Kind.ENTRIES) {
					// the contained elements join them
					for (final Object entry : members(id, feature)) {
						follow(id, feature, entry);
					}
				}
			}
		}

		/**
		 * Whether a value stays: not if it is a reference to an element that does not exist. That is news only if a
		 * side's own value is lost; the base's value went away with the deletion of its target.
		 */
		private boolean isKept(Slot slot, SlotFeature feature, Object member, boolean isNews) {
			final Object value = target(member);
			// a reference to something outside the project is not an id, and nothing here can delete its target
			if (isReference(feature, member) && value instanceof String) {
				if (!existing.contains(value)) {
					if (isNews) {
						removed.add(slot);
					}
					return false;
				}
				final SlotFeature opposite = opposites.get(feature.name());
				if (opposite != null) {
					follow((String) value, opposite, slot.element());
				}
			}
			return true;
		}

		private Set<Object> members(String id, SlotFeature feature) {
			final Side only = onlySide(id);
			final Set<Object> members = new LinkedHashSet<Object>();
			for (final SlotState candidates : new SlotState[] { theirs, mine, base }) {
				if (!candidates.exists(id) || only != null && candidates != state(only)) {
					continue;
				}
				for (final Object member : candidates.list(id, feature)) {
					final Slot slot = Slot.member(id, feature, member);
					final Side source = only != null ? only : source(slot);
					final SlotState decided = source == null ? base : state(source);
					if (!members.contains(member) && !isPlaced(member) && decided.list(id, feature).contains(member)
						&& isKept(slot, feature, member, source != null)) {
						members.add(member);
					}
				}
			}
			return members;
		}

		private List<Object> ordered(Slot slot, Set<Object> members) {
			final boolean mineReordered = holds(Side.MINE, slot);
			final boolean theirsReordered = holds(Side.THEIRS, slot);
			final boolean both = mineReordered && theirsReordered;
			final Side first = both && orderMode == OrderMode.MINE_FIRST || mineReordered && !theirsReordered
				? Side.MINE : Side.THEIRS;

			final Set<Object> order = new LinkedHashSet<Object>(order(state(first), slot));
			order.retainAll(members);
			final List<Object> second = order(state(first.other()), slot);
			if (both && orderMode != OrderMode.REPORT) {
				for (final Object member : second) {
					if (members.contains(member)) {
						order.add(member);
					}
				}
			} else {
				insert(order, second, members);
			}
			insert(order, order(base, slot), members);
			// moved here by the merge: in no version's list
			final Set<Object> rest = new TreeSet<Object>(Comparator.comparing(Object::toString));
			for (final Object member : members) {
				if (!order.contains(member)) {
					rest.add(member);
				}
			}
			order.addAll(rest);
			return new ArrayList<Object>(order);
		}

		/** Adds the members an order lacks, each after its nearest preceding neighbour from another list. */
		private void insert(Set<Object> order, List<Object> from, Set<Object> members) {
			// the members to add after each one; null stands for the start
			final Map<Object, List<Object>> added = new HashMap<Object, List<Object>>();
			Object neighbour = null;
			for (final Object member : from) {
				if (order.contains(member)) {
					neighbour = member;
				} else if (members.contains(member)) {
					List<Object> after = added.get(neighbour);
					if (after == null) {
						after = new ArrayList<Object>();
						added.put(neighbour, after);
					}
					after.add(member);
				}
			}
			if (added.isEmpty()) {
				return;
			}
			final List<Object> before = new ArrayList<Object>(order);
			order.clear();
			if (added.containsKey(null)) {
				order.addAll(added.get(null));
			}
			for (final Object member : before) {
				order.add(member);
				if (added.containsKey(member)) {
					order.addAll(added.get(member));
				}
			}
		}
	}
}
