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
package org.eclipse.emf.emfstore.internal.client.test.torture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

import org.eclipse.emf.emfstore.internal.server.merge.Slot;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict.Side;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeature;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeature.Entry;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge.OrderMode;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge.Result;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMergeRounds;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMergeRounds.Question;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState.Place;
import org.junit.Test;

/**
 * Merges random changes to random models with {@link SlotMerge} and checks the results: that the model is sound, that
 * the rules hold, and that the {@link ReferenceModel} expects the same.
 * <p>
 * Each seed is a run of its own. {@code -Demfstore.merge.seeds=N} sets how many, {@code -Demfstore.merge.seed=S} the
 * first.
 */
@SuppressWarnings("nls")
public class SlotMergeRandomTest {

	private static final int SEEDS = Integer.getInteger("emfstore.merge.seeds", 5000);
	private static final long FIRST_SEED = Long.getLong("emfstore.merge.seed", 1);

	private static final SlotFeature DESCRIPTION = SlotFeature.attribute("description");
	private static final SlotFeature NAME = SlotFeature.attribute("name");
	private static final SlotFeature REFERENCE = SlotFeature.reference("reference");
	private static final SlotFeature N_TO_1 = SlotFeature.reference("nonContained_NTo1");
	private static final SlotFeature ONE_TO_N = SlotFeature.oppositeMany("nonContained_1ToN", "nonContained_NTo1");
	private static final SlotFeature PARTNER = SlotFeature.exclusiveReference("partner");
	private static final SlotFeature REFERENCES = SlotFeature.references("references");
	private static final SlotFeature REFERRERS = SlotFeature.oppositeMany("referrers", "references");
	private static final SlotFeature TAGS = SlotFeature.attributes("tags");
	private static final SlotFeature STRINGS = SlotFeature.list("strings");
	private static final SlotFeature MANY = SlotFeature.containsMany("containedElements");
	private static final SlotFeature ONE = SlotFeature.containsOne("containedElement");

	private static final SlotFeature MAP = SlotFeature.entries("map");
	private static final SlotFeature FIRST_KEY = SlotFeature.entry("firstKey", true, true, MAP);
	private static final SlotFeature SECOND_KEY = SlotFeature.entry("secondKey", true, true, MAP);
	private static final SlotFeature KEY_REFERENCE = SlotFeature.entry("keyReference", true, false, MAP);
	private static final SlotFeature TEXT = SlotFeature.entry("text", false, false, MAP);

	/** A model that can be changed at random and always is sound. */
	private static final class Sketch {
		private final Random random;
		private final Map<String, Place> places = new LinkedHashMap<String, Place>();
		private final Map<String, Map<SlotFeature, Object>> values = new LinkedHashMap<String, Map<SlotFeature, Object>>();
		private final Map<String, Map<SlotFeature, List<Object>>> lists = //
			new LinkedHashMap<String, Map<SlotFeature, List<Object>>>();
		private final List<Object> roots = new ArrayList<Object>();
		private int created;

		Sketch(Random random) {
			this.random = random;
		}

		Sketch(Sketch other) {
			this(other.random);
			places.putAll(other.places);
			roots.addAll(other.roots);
			for (final String id : places.keySet()) {
				values.put(id, new LinkedHashMap<SlotFeature, Object>(other.values.get(id)));
				final Map<SlotFeature, List<Object>> copy = new LinkedHashMap<SlotFeature, List<Object>>();
				for (final Map.Entry<SlotFeature, List<Object>> list : other.lists.get(id).entrySet()) {
					copy.put(list.getKey(), new ArrayList<Object>(list.getValue()));
				}
				lists.put(id, copy);
			}
		}

		SlotState state() {
			final SlotState.Builder builder = new SlotState.Builder();
			for (final Object root : roots) {
				add(builder, (String) root);
			}
			for (final String id : places.keySet()) {
				for (final Map.Entry<SlotFeature, Object> value : values.get(id).entrySet()) {
					builder.value(id, value.getKey(), value.getValue());
				}
				for (final Map.Entry<SlotFeature, List<Object>> list : lists.get(id).entrySet()) {
					builder.list(id, list.getKey(), list.getKey() == MAP ? numbered(list.getValue()) : list.getValue());
				}
			}
			return builder.build();
		}

		private static List<Object> numbered(List<Object> entries) {
			final List<Object> result = new ArrayList<Object>();
			for (final Object entry : entries) {
				Entry numbered = (Entry) entry;
				while (result.contains(numbered)) {
					numbered = new Entry(numbered.feature(), numbered.value(), numbered.occurrence() + 1);
				}
				result.add(numbered);
			}
			return result;
		}

		private void add(SlotState.Builder builder, String id) {
			final Place place = places.get(id);
			if (place.container() == null) {
				builder.root(id);
			} else {
				builder.contained(id, place.container(), place.feature());
			}
			for (final Object child : list(id, MANY)) {
				add(builder, (String) child);
			}
			for (final String child : new ArrayList<String>(places.keySet())) {
				if (new Place(id, ONE).equals(places.get(child)) || new Place(id, FIRST_KEY).equals(places.get(child))
					|| new Place(id, SECOND_KEY).equals(places.get(child))) {
					add(builder, child);
				}
			}
		}

		private List<Object> list(String id, SlotFeature feature) {
			List<Object> list = lists.get(id).get(feature);
			if (list == null) {
				list = new ArrayList<Object>();
				lists.get(id).put(feature, list);
			}
			return list;
		}

		private String any() {
			return places.isEmpty() ? null : new ArrayList<String>(places.keySet()).get(random.nextInt(places.size()));
		}

		private boolean isInside(String id, String container) {
			for (String current = id; current != null; current = places.get(current).container()) {
				if (current.equals(container)) {
					return true;
				}
			}
			return false;
		}

		void change(String prefix) {
			final String id = any();
			final int kind = random.nextInt(17);
			if (id == null || kind < 2) {
				create(prefix + created++, id);
			} else if (kind == 2) {
				delete(id);
			} else if (kind < 5) {
				final String target = any();
				if (!isInside(target, id)) {
					put(id, target);
				}
			} else if (kind < 7) {
				values.get(id).put(random.nextBoolean() ? DESCRIPTION : NAME, prefix + random.nextInt(3));
			} else if (kind == 7) {
				values.get(id).put(REFERENCE, any());
			} else if (kind == 8) {
				setNTo1(id, random.nextInt(4) == 0 ? null : any());
			} else if (kind == 9) {
				final String target = any();
				for (final Map<SlotFeature, Object> other : values.values()) {
					if (target.equals(other.get(PARTNER))) {
						other.remove(PARTNER);
					}
				}
				values.get(id).put(PARTNER, target);
			} else if (kind == 10) {
				final String target = any();
				toggle(list(id, REFERENCES), target);
				if (!list(target, REFERRERS).remove(id)) {
					list(target, REFERRERS).add(id);
				}
			} else if (kind == 11) {
				toggle(list(id, TAGS), "t" + random.nextInt(4));
			} else if (kind == 12) {
				list(id, STRINGS).add("s" + random.nextInt(2));
			} else if (kind == 13) {
				toggle(list(id, MAP), new Entry(KEY_REFERENCE, any(), 0));
			} else if (kind == 14) {
				final Entry text = new Entry(TEXT, "x" + random.nextInt(2), 0);
				if (random.nextInt(3) == 0) {
					list(id, MAP).remove(text);
				} else {
					list(id, MAP).add(random.nextInt(list(id, MAP).size() + 1), text);
				}
			} else if (kind == 15) {
				Collections.shuffle(list(id, MAP), random);
			} else {
				Collections.shuffle(random.nextInt(3) == 0 ? roots : list(id, random.nextBoolean() ? MANY : REFERENCES),
					random);
			}
		}

		private void toggle(List<Object> list, Object member) {
			if (!list.remove(member)) {
				list.add(random.nextInt(list.size() + 1), member);
			}
		}

		private void create(String id, String container) {
			places.put(id, Place.ROOT);
			values.put(id, new LinkedHashMap<SlotFeature, Object>());
			lists.put(id, new LinkedHashMap<SlotFeature, List<Object>>());
			roots.add(id);
			if (container != null && random.nextInt(4) != 0) {
				put(id, container);
			}
		}

		private void put(String id, String container) {
			final Place old = places.get(id);
			(old.container() == null ? roots : siblings(old)).remove(member(id, old));
			final Place place = random.nextInt(8) == 0 ? Place.ROOT
				: new Place(container, Arrays.asList(ONE, ONE, MANY, MANY, MANY, FIRST_KEY, SECOND_KEY)
					.get(random.nextInt(7)));
			if (place.feature() == ONE) {
				for (final String other : new ArrayList<String>(places.keySet())) {
					if (places.get(other).equals(place) && !other.equals(id)) {
						places.put(other, Place.ROOT);
						roots.add(other);
					}
				}
			}
			places.put(id, place);
			if (place.feature() != ONE) {
				final List<Object> siblings = place.container() == null ? roots : siblings(place);
				siblings.add(random.nextInt(siblings.size() + 1), member(id, place));
			}
		}

		private List<Object> siblings(Place place) {
			return list(place.container(), place.feature().map() == null ? place.feature() : MAP);
		}

		private Object member(String id, Place place) {
			return place.feature() == null || place.feature().map() == null ? id : new Entry(place.feature(), id, 0);
		}

		private void setNTo1(String id, String target) {
			final Object old = values.get(id).remove(N_TO_1);
			if (old != null) {
				list((String) old, ONE_TO_N).remove(id);
			}
			if (target != null) {
				values.get(id).put(N_TO_1, target);
				list(target, ONE_TO_N).add(id);
			}
		}

		private void delete(String id) {
			final Set<Object> gone = new HashSet<Object>();
			for (final String other : places.keySet()) {
				if (isInside(other, id)) {
					gone.add(other);
				}
			}
			places.keySet().removeAll(gone);
			values.keySet().removeAll(gone);
			lists.keySet().removeAll(gone);
			roots.removeAll(gone);
			for (final String other : places.keySet()) {
				for (final SlotFeature feature : Arrays.asList(REFERENCE, N_TO_1, PARTNER)) {
					if (gone.contains(values.get(other).get(feature))) {
						values.get(other).remove(feature);
					}
				}
				for (final List<Object> list : lists.get(other).values()) {
					list.removeAll(gone);
					list.removeIf(member -> member instanceof Entry && gone.contains(((Entry) member).value()));
				}
			}
		}
	}

	private interface Check {
		void check(Random random, SlotState base, SlotState mine, SlotState theirs);
	}

	/** Runs a check on random models; a failure names its seed. */
	private static void forEachSeed(Check check) {
		for (long seed = FIRST_SEED; seed < FIRST_SEED + SEEDS; seed++) {
			final Random random = new Random(seed);
			final Sketch base = new Sketch(random);
			for (int i = random.nextInt(40); i >= 0; i--) {
				base.change("b");
			}
			final Sketch mine = new Sketch(base);
			for (int i = random.nextInt(10); i > 0; i--) {
				mine.change("m");
			}
			final Sketch theirs = new Sketch(base);
			for (int i = random.nextInt(10); i > 0; i--) {
				theirs.change("t");
			}
			final SlotState b = base.state();
			final SlotState m = mine.state();
			final SlotState t = theirs.state();
			try {
				check.check(random, b, m, t);
			} catch (final AssertionError | RuntimeException ex) {
				throw new AssertionError("seed " + seed + ": " + ex + "\nbase   " + b + "\nmine   " + m + "\ntheirs " + t,
					ex);
			}
		}
	}

	private static Result merge(SlotState base, SlotState mine, SlotState theirs, Side winner) {
		return SlotMerge.merge(base, mine, theirs, Collections.<Set<Slot>> emptyList(),
			Collections.<Set<Slot>> emptyList(), conflict -> winner, OrderMode.THEIRS_FIRST);
	}

	private static Set<String> all(SlotState... states) {
		final Set<String> all = new LinkedHashSet<String>();
		for (final SlotState state : states) {
			all.addAll(state.elements());
		}
		return all;
	}

	/** Fails unless a state is a sound model: a tree, with one element in a place for one and no broken reference. */
	private static void assertSound(SlotState state) {
		final Map<Place, Set<Object>> contents = new LinkedHashMap<Place, Set<Object>>();
		final Map<String, Set<Object>> pointingTo = new LinkedHashMap<String, Set<Object>>();
		final Map<String, Set<Object>> referrers = new LinkedHashMap<String, Set<Object>>();
		final Set<Object> partners = new HashSet<Object>();
		for (final String id : state.elements()) {
			final Set<String> above = new HashSet<String>();
			for (String current = id; current != null; current = state.place(current).container()) {
				assertTrue(id + " is inside itself", above.add(current));
				assertTrue(current + " is missing", state.exists(current));
			}
			add(contents, state.place(id), id);
			for (final SlotFeature feature : Arrays.asList(REFERENCE, N_TO_1, PARTNER)) {
				final Object target = state.value(id, feature);
				assertTrue(id + " points to missing " + target, target == null || state.exists(target));
			}
			for (final Object target : state.list(id, REFERENCES)) {
				assertTrue(id + " points to missing " + target, state.exists(target));
				add(referrers, (String) target, id);
			}
			final Object partner = state.value(id, PARTNER);
			assertTrue(partner + " has two partners", partner == null || partners.add(partner));
			if (state.value(id, N_TO_1) != null) {
				add(pointingTo, (String) state.value(id, N_TO_1), id);
			}
		}
		assertSameMembers("top level", contents.remove(Place.ROOT), state.roots());
		for (final String id : state.elements()) {
			final Set<Object> entries = new HashSet<Object>();
			for (final Object member : state.list(id, MAP)) {
				final Entry entry = (Entry) member;
				assertTrue(id + " has " + entry + " twice", entries.add(entry));
				assertTrue(id + " has " + entry + " but none before it", entry.occurrence() == 0
					|| entries.contains(new Entry(entry.feature(), entry.value(), entry.occurrence() - 1)));
				assertTrue(id + " points to missing " + entry,
					entry.feature() == TEXT || state.exists(entry.value()));
				if (entry.isContainment()) {
					final Set<Object> contained = contents.get(new Place(id, entry.feature()));
					assertTrue(entry + " is elsewhere", contained != null && contained.remove(entry.value()));
					if (contained.isEmpty()) {
						contents.remove(new Place(id, entry.feature()));
					}
				}
			}
			assertSameMembers(id + " contains", contents.remove(new Place(id, MANY)), state.list(id, MANY));
			final Set<Object> one = contents.remove(new Place(id, ONE));
			assertTrue(id + " has two elements in a place for one: " + one, one == null || one.size() == 1);
			assertSameMembers(id + " opposite", pointingTo.get(id), state.list(id, ONE_TO_N));
			assertSameMembers(id + " referrers", referrers.get(id), state.list(id, REFERRERS));
			for (final SlotFeature feature : Arrays.asList(REFERENCES, TAGS)) {
				final List<Object> list = state.list(id, feature);
				assertEquals("duplicates in " + feature.name(), new HashSet<Object>(list).size(), list.size());
			}
		}
		assertTrue("unknown places " + contents, contents.isEmpty());
	}

	private static <K> void add(Map<K, Set<Object>> sets, K key, Object member) {
		Set<Object> set = sets.get(key);
		if (set == null) {
			set = new HashSet<Object>();
			sets.put(key, set);
		}
		set.add(member);
	}

	private static void assertSameMembers(String message, Set<Object> expected, List<Object> actual) {
		assertEquals(message, expected == null ? Collections.emptySet() : expected, new HashSet<Object>(actual));
		assertEquals(message + ", duplicates", expected == null ? 0 : expected.size(), actual.size());
	}

	@Test
	public void changesOfOneSideAreTakenAsTheyAre() {
		forEachSeed((random, base, mine, theirs) -> {
			for (final Side side : Side.values()) {
				for (final Result result : Arrays.asList(merge(base, mine, base, side), merge(base, base, mine, side),
					merge(base, mine, mine, side))) {
					assertEquals(mine, result.state());
					assertEquals(Collections.emptyList(), result.conflicts());
					assertTrue(result.movedToRoot().isEmpty());
					assertTrue(result.removedReferences().isEmpty());
				}
			}
		});
	}

	@Test
	public void anyDecisionsGiveASoundModel() {
		forEachSeed((random, base, mine, theirs) -> {
			final Function<SlotConflict, Side> resolver = conflict -> random.nextBoolean() ? Side.MINE : Side.THEIRS;
			final Result result = SlotMerge.merge(base, mine, theirs, groups(random, base, mine),
				groups(random, base, theirs), resolver, OrderMode.values()[random.nextInt(3)]);
			assertSound(result.state());
			for (final String id : result.state().elements()) {
				assertTrue(id + " comes back from neither side", mine.exists(id) || theirs.exists(id));
			}
			for (final String id : all(mine, theirs)) {
				assertTrue(id + " was created and is lost", base.exists(id) || result.state().exists(id));
			}
			final Set<Slot> decided = new HashSet<Slot>();
			for (final SlotConflict conflict : result.conflicts()) {
				for (final Slot slot : conflict.mine()) {
					assertTrue(slot + " is in two conflicts", decided.add(slot));
				}
			}
		});
	}

	/**
	 * Conflicts resolved in rounds give the same result as resolved one at a time, and a change is only undone if a
	 * conflict that was shown mentions it.
	 */
	@Test
	public void roundsShowEveryChangeAChoiceUndoes() {
		final int[] count = new int[3];
		forEachSeed((random, base, mine, theirs) -> {
			final Collection<Set<Slot>> myGroups = groups(random, base, mine);
			final Collection<Set<Slot>> theirGroups = groups(random, base, theirs);
			final OrderMode orderMode = OrderMode.values()[random.nextInt(3)];
			final int choice = random.nextInt(3);
			final Function<SlotConflict, Side> resolver = conflict -> choice == 0
				|| choice == 1 && conflict.hashCode() % 2 == 0 ? Side.MINE : Side.THEIRS;
			final SlotMergeRounds rounds = new SlotMergeRounds(base, mine, theirs, myGroups, theirGroups, orderMode);
			final Set<Slot> shown = new HashSet<Slot>();
			int number = 0;
			for (List<Question> open = rounds.merge(); !open.isEmpty(); open = rounds.merge()) {
				number++;
				for (final Question question : open) {
					shown.addAll(question.affected().mine());
					shown.addAll(question.affected().theirs());
					rounds.choose(question, resolver.apply(question.conflict()));
				}
			}
			count[0]++;
			count[1] += number > 0 ? 1 : 0;
			count[2] += number > 1 ? 1 : 0;
			final Result result = SlotMerge.merge(base, mine, theirs, myGroups, theirGroups, resolver, orderMode);
			assertEquals(result, rounds.getResult());
			for (final SlotConflict conflict : result.conflicts()) {
				assertTrue("not shown: " + conflict, shown.containsAll(conflict.mine())
					&& shown.containsAll(conflict.theirs()));
			}
		});
		System.out.println(Arrays.toString(count));
	}

	/** Random sets of slots that may have changed; slots that did not are ignored by the merge. */
	private static Collection<Set<Slot>> groups(Random random, SlotState base, SlotState state) {
		final List<Set<Slot>> groups = new ArrayList<Set<Slot>>();
		for (int i = random.nextInt(3); i > 0; i--) {
			final Set<Slot> group = new LinkedHashSet<Slot>();
			for (final String id : all(base, state)) {
				if (random.nextInt(3) == 0) {
					group.addAll(Arrays.asList(Slot.existence(id), Slot.place(id), Slot.value(id, NAME),
						Slot.value(id, REFERENCE), Slot.value(id, PARTNER), Slot.order(id, MANY), Slot.order(id, MAP),
						Slot.member(id, MAP, new Entry(TEXT, "x0", 0))));
				}
			}
			groups.add(group);
		}
		return groups;
	}

	@Test
	public void theSidesAreTreatedAlike() {
		forEachSeed((random, base, mine, theirs) -> {
			final SlotState one = merge(base, mine, theirs, Side.MINE).state();
			final SlotState other = merge(base, theirs, mine, Side.THEIRS).state();
			assertEquals(one.elements(), other.elements());
			for (final String id : one.elements()) {
				assertEquals(id, one.place(id), other.place(id));
				for (final SlotFeature feature : Arrays.asList(DESCRIPTION, NAME, REFERENCE, N_TO_1, PARTNER)) {
					assertEquals(id + "." + feature.name(), one.value(id, feature), other.value(id, feature));
				}
				for (final SlotFeature feature : Arrays.asList(REFERENCES, TAGS, MAP)) {
					assertEquals(id + "." + feature.name(), new HashSet<Object>(one.list(id, feature)),
						new HashSet<Object>(other.list(id, feature)));
				}
				assertEquals(id, one.list(id, STRINGS), other.list(id, STRINGS));
			}
		});
	}

	@Test
	public void mineWinsKeepsMyChangesAndDeletionsStand() {
		forEachSeed((random, base, mine, theirs) -> {
			final Result result = merge(base, mine, theirs, Side.MINE);
			final Map<String, Set<String>> changed = changed(base, mine);
			final Set<String> needed = new HashSet<String>();
			for (final String id : mine.elements()) {
				if (!changed.containsKey(id)) {
					continue;
				}
				assertTrue(id + ", which I changed, is gone", result.state().exists(id));
				if (theirs.exists(id) && !changed.get(id).contains(ReferenceModel.CONTAINER)
					&& !changed.get(id).contains(ReferenceModel.EXISTS)) {
					continue;
				}
				for (String current = id; current != null; current = mine.place(current).container()) {
					needed.add(current);
				}
			}
			for (final String id : base.elements()) {
				if (!mine.exists(id)) {
					assertTrue(id + ", which I deleted, is back", !result.state().exists(id));
				} else if (!theirs.exists(id) && !needed.contains(id)) {
					assertTrue(id + ", which they deleted, is back", !result.state().exists(id));
				}
			}
			for (final String id : mine.elements()) {
				if (changed.containsKey(id) && changed.get(id).contains(ReferenceModel.DESCRIPTION)) {
					assertEquals(mine.value(id, DESCRIPTION), result.state().value(id, DESCRIPTION));
				}
			}
			// nothing is moved to the top level without a word
			for (final String id : result.state().elements()) {
				if (result.state().place(id).equals(Place.ROOT) && !result.movedToRoot().containsKey(id)) {
					assertTrue(id + " is at the top level", isAtRoot(base, id) || isAtRoot(mine, id)
						|| isAtRoot(theirs, id));
				}
			}
		});
	}

	private static boolean isAtRoot(SlotState state, String id) {
		return state.exists(id) && state.place(id).equals(Place.ROOT);
	}

	/**
	 * The reference model puts my values over the server's version, and leaves out the elements for which that gives no
	 * answer. For all others the merge must give exactly that.
	 */
	@Test
	public void theReferenceModelExpectsTheSame() {
		final int[] compared = new int[2];
		forEachSeed((random, base, mine, theirs) -> {
			final ReferenceModel local = reference(mine);
			final Set<String> unclear = new TreeSet<String>();
			final ReferenceModel expected = reference(theirs).withLocalChanges(local, changed(base, mine), unclear);
			final ReferenceModel actual = reference(merge(base, mine, theirs, Side.MINE).state());
			for (final String id : base.elements()) {
				// their deletion of its target cleared this reference; if I keep the target, the reference comes back
				if (theirs.exists(id) && !Objects.equals(left(base, theirs, id, REFERENCE), base.value(id, REFERENCE))) {
					unclear.add(id);
				}
			}
			for (final String id : new ArrayList<String>(unclear)) {
				// an undecided element of mine may still take the place for one that theirs put another element into
				final Place place = mine.exists(id) ? mine.place(id) : Place.ROOT;
				for (final String other : theirs.elements()) {
					if (place.feature() == ONE && theirs.place(other).equals(place)) {
						unclear.add(other);
					}
				}
			}
			final Set<String> skipped = new HashSet<String>(unclear);
			skipped.addAll(expected.inside(unclear));
			skipped.addAll(actual.inside(unclear));
			final Set<String> ids = new TreeSet<String>(expected.elements().keySet());
			ids.addAll(actual.elements().keySet());
			for (final String id : ids) {
				compared[0]++;
				if (!skipped.contains(id)) {
					compared[1]++;
					assertEquals(id, expected.elements().get(id), actual.elements().get(id));
				}
			}
		});
		if (compared[1] * 2 < compared[0]) {
			fail("only " + compared[1] + " of " + compared[0] + " elements were compared");
		}
	}

	private static ReferenceModel reference(SlotState state) {
		final Map<String, Map<String, String>> elements = new TreeMap<String, Map<String, String>>();
		final Map<String, Set<String>> links = new TreeMap<String, Set<String>>();
		for (final String id : state.elements()) {
			final Map<String, String> properties = new TreeMap<String, String>();
			final Place place = state.place(id);
			properties.put(ReferenceModel.CONTAINER, place.container() == null ? ReferenceModel.ROOT
				: place.container() + "." + place.feature().name());
			properties.put(ReferenceModel.DESCRIPTION, String.valueOf(state.value(id, DESCRIPTION)));
			properties.put(ReferenceModel.REFERENCE, String.valueOf(state.value(id, REFERENCE)));
			elements.put(id, properties);
			final Set<String> targets = new TreeSet<String>();
			for (final SlotFeature feature : Arrays.asList(REFERENCE, N_TO_1, PARTNER)) {
				if (state.value(id, feature) != null) {
					targets.add((String) state.value(id, feature));
				}
			}
			for (final Object target : state.list(id, REFERENCES)) {
				targets.add((String) target);
			}
			for (final Object entry : state.list(id, MAP)) {
				if (((Entry) entry).feature() == KEY_REFERENCE) {
					targets.add((String) ((Entry) entry).value());
				}
			}
			links.put(id, targets);
		}
		return new ReferenceModel(elements, links);
	}

	/** The properties a side changed, found without the merge's own code; what a deletion cleared does not count. */
	private static Map<String, Set<String>> changed(SlotState base, SlotState state) {
		final Map<String, Set<String>> changed = new TreeMap<String, Set<String>>();
		for (final String id : all(base, state)) {
			final Set<String> properties = new TreeSet<String>();
			if (!base.exists(id) || !state.exists(id)) {
				properties.addAll(Arrays.asList(ReferenceModel.EXISTS, ReferenceModel.CONTAINER));
				changed.put(id, properties);
				continue;
			}
			if (!base.place(id).equals(state.place(id))) {
				properties.add(ReferenceModel.CONTAINER);
			}
			if (!Objects.equals(base.value(id, DESCRIPTION), state.value(id, DESCRIPTION))) {
				properties.add(ReferenceModel.DESCRIPTION);
			}
			if (!Objects.equals(left(base, state, id, REFERENCE), state.value(id, REFERENCE))) {
				properties.add(ReferenceModel.REFERENCE);
			}
			final List<Object> references = new ArrayList<Object>(base.list(id, REFERENCES));
			references.removeIf(target -> !state.exists(target));
			final List<Object> children = new ArrayList<Object>(base.list(id, MANY));
			children.retainAll(state.list(id, MANY));
			// contained entries that come or go are changes to the elements, but a new order is a change here
			final List<Object> entries = new ArrayList<Object>(base.list(id, MAP));
			entries.removeIf(entry -> ((Entry) entry).isContainment() && !state.list(id, MAP).contains(entry)
				|| ((Entry) entry).feature() == KEY_REFERENCE && !state.exists(((Entry) entry).value()));
			final List<Object> entriesNow = new ArrayList<Object>(state.list(id, MAP));
			entriesNow.removeIf(entry -> ((Entry) entry).isContainment() && !base.list(id, MAP).contains(entry));
			final List<Object> childrenNow = new ArrayList<Object>(state.list(id, MANY));
			childrenNow.retainAll(base.list(id, MANY));
			if (!Objects.equals(base.value(id, NAME), state.value(id, NAME))
				|| !Objects.equals(left(base, state, id, N_TO_1), state.value(id, N_TO_1))
				|| !Objects.equals(left(base, state, id, PARTNER), state.value(id, PARTNER))
				|| !references.equals(state.list(id, REFERENCES)) || !children.equals(childrenNow)
				|| !entries.equals(entriesNow)
				|| !base.list(id, TAGS).equals(state.list(id, TAGS))
				|| !base.list(id, STRINGS).equals(state.list(id, STRINGS))) {
				properties.add(ReferenceModel.OTHER);
			}
			if (!properties.isEmpty()) {
				changed.put(id, properties);
			}
		}
		return changed;
	}

	/** The base's value of a reference, if its target is still there. */
	private static Object left(SlotState base, SlotState state, String id, SlotFeature feature) {
		final Object target = base.value(id, feature);
		return target == null || state.exists(target) ? target : null;
	}
}
