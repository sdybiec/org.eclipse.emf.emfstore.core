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
package org.eclipse.emf.emfstore.server.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.emfstore.internal.server.merge.Slot;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict;
import org.eclipse.emf.emfstore.internal.server.merge.SlotConflict.Side;
import org.eclipse.emf.emfstore.internal.server.merge.SlotFeature;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge.OrderMode;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge.Result;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState.Builder;
import org.eclipse.emf.emfstore.internal.server.merge.SlotState.Place;
import org.junit.Test;

/**
 * The slot rules of the design document, one test for each.
 */
@SuppressWarnings("nls")
public class SlotMergeTest {

	private static final SlotFeature NAME = SlotFeature.attribute("name");
	private static final SlotFeature TEXT = SlotFeature.attribute("text");
	private static final SlotFeature PARTS = SlotFeature.containsMany("parts");
	private static final SlotFeature ONE = SlotFeature.containsOne("one");
	private static final SlotFeature REQUIRED = SlotFeature.containsRequired("required");
	private static final SlotFeature KEPT = SlotFeature.keepsMany("kept");
	private static final SlotFeature REF = SlotFeature.reference("ref");
	private static final SlotFeature REFS = SlotFeature.references("refs");
	private static final SlotFeature USERS = SlotFeature.oppositeMany("users", "ref");
	private static final SlotFeature REFERRERS = SlotFeature.oppositeMany("referrers", "refs");
	private static final SlotFeature PARTNER = SlotFeature.exclusiveReference("partner");
	private static final SlotFeature NUMBERS = SlotFeature.list("numbers");

	private Side winner = Side.MINE;
	private OrderMode orderMode = OrderMode.THEIRS_FIRST;
	private Collection<Set<Slot>> myGroups = Collections.emptyList();
	private Collection<Set<Slot>> theirGroups = Collections.emptyList();
	private final List<SlotConflict> asked = new ArrayList<SlotConflict>();

	private Result merge(Builder base, Builder mine, Builder theirs) {
		return SlotMerge.merge(base.build(), mine.build(), theirs.build(), myGroups, theirGroups, conflict -> {
			asked.add(conflict);
			return winner;
		}, orderMode);
	}

	private static Builder model() {
		return new Builder();
	}

	private static Set<String> set(String... ids) {
		return new HashSet<String>(Arrays.asList(ids));
	}

	private static void assertNoConflict(Result result) {
		assertEquals(Collections.emptyList(), result.conflicts());
	}

	private static void assertOneConflict(Result result, String... elements) {
		assertEquals(1, result.conflicts().size());
		assertEquals(set(elements), result.conflicts().get(0).elements());
	}

	// ---- one slot ----

	@Test
	public void differentPropertiesOfOneElementMerge() {
		final Result result = merge(model().root("a").value("a", NAME, "0").value("a", TEXT, "0"),
			model().root("a").value("a", NAME, "mine").value("a", TEXT, "0"),
			model().root("a").value("a", NAME, "0").value("a", TEXT, "theirs"));
		assertEquals("mine", result.state().value("a", NAME));
		assertEquals("theirs", result.state().value("a", TEXT));
		assertNoConflict(result);
	}

	@Test
	public void theSameChangeOnBothSidesIsNoConflict() {
		final Result result = merge(model().root("a"), model().root("a").value("a", NAME, "x"),
			model().root("a").value("a", NAME, "x"));
		assertEquals("x", result.state().value("a", NAME));
		assertNoConflict(result);
	}

	@Test
	public void differentValuesAreAConflict() {
		for (final Side side : Side.values()) {
			winner = side;
			final Result result = merge(model().root("a").value("a", NAME, "0"),
				model().root("a").value("a", NAME, "mine"), model().root("a"));
			assertEquals(side == Side.MINE ? "mine" : null, result.state().value("a", NAME));
			assertOneConflict(result, "a");
			assertEquals(side, result.conflicts().get(0).winner());
		}
		assertEquals("asked once for each merge", 2, asked.size());
	}

	@Test
	public void aListWithDuplicatesIsOneSlot() {
		final Result result = merge(model().root("a").list("a", NUMBERS, Arrays.asList(1, 1)),
			model().root("a").list("a", NUMBERS, Arrays.asList(1, 1, 2)),
			model().root("a").list("a", NUMBERS, Arrays.asList(1)));
		assertEquals(Arrays.<Object> asList(1, 1, 2), result.state().list("a", NUMBERS));
		assertOneConflict(result, "a");
	}

	@Test
	public void membersMergeOneByOne() {
		final Result result = merge(model().root("a").root("b").root("c").root("d").list("a", REFS, set("b")),
			model().root("a").root("b").root("c").root("d").list("a", REFS, Arrays.asList("b", "c")),
			model().root("a").root("b").root("c").root("d").list("a", REFS, Arrays.asList("d")));
		assertEquals(set("c", "d"), new HashSet<Object>(result.state().list("a", REFS)));
		assertNoConflict(result);
	}

	// ---- existence ----

	private static Builder chapter() {
		return model().root("chapter").contained("section", "chapter", PARTS).value("section", NAME, "s")
			.contained("p1", "section", PARTS).contained("p2", "section", PARTS);
	}

	@Test
	public void anUnchangedElementTheyDeletedIsDeleted() {
		final Result result = merge(chapter(), chapter().value("chapter", NAME, "mine"), model().root("chapter"));
		assertEquals(set("chapter"), result.state().elements());
		assertEquals("mine", result.state().value("chapter", NAME));
		assertNoConflict(result);
	}

	@Test
	public void aChangedElementKeepsItsContainersAndNothingElse() {
		final Result result = merge(chapter(), chapter().value("p1", NAME, "mine"), model());
		assertEquals(set("chapter", "section", "p1"), result.state().elements());
		assertEquals(new Place("section", PARTS), result.state().place("p1"));
		assertEquals(new Place("chapter", PARTS), result.state().place("section"));
		assertEquals("s", result.state().value("section", NAME));
		assertEquals(Arrays.<Object> asList("p1"), result.state().list("section", PARTS));
		assertOneConflict(result, "chapter", "section", "p1");
	}

	@Test
	public void aChangedElementIsKeptWithoutTheContentsIDidNotChange() {
		final Result result = merge(chapter(), chapter().value("section", NAME, "mine"), model().root("chapter"));
		assertEquals(set("chapter", "section"), result.state().elements());
		assertOneConflict(result, "section");
	}

	/** A folder with an entry, whose document has a paragraph. */
	private static Builder folder() {
		return model().root("folder").root("other").contained("entry", "folder", PARTS)
			.contained("document", "entry", REQUIRED).contained("paragraph", "document", PARTS);
	}

	@Test
	public void aKeptElementKeepsItsRequiredContents() {
		final Builder moved = model().root("folder").root("other").contained("entry", "other", PARTS)
			.contained("document", "entry", REQUIRED).contained("paragraph", "document", PARTS);
		final Builder deleted = model().root("other");
		for (final boolean moveIsMine : new boolean[] { true, false }) {
			winner = moveIsMine ? Side.MINE : Side.THEIRS;
			final Result result = merge(folder(), moveIsMine ? moved : deleted, moveIsMine ? deleted : moved);
			assertEquals(set("other", "entry", "document", "paragraph"), result.state().elements());
			assertEquals(new Place("other", PARTS), result.state().place("entry"));
			assertEquals(new Place("entry", REQUIRED), result.state().place("document"));
			assertEquals(new Place("document", PARTS), result.state().place("paragraph"));
			assertOneConflict(result, "entry");
		}
	}

	/** A folder in a folder, both with an entry. */
	private static Builder tree(String placeOfInner) {
		return model().root("outer").root("other").contained("inner", placeOfInner, KEPT).contained("sub", "inner", KEPT)
			.contained("entry", "sub", KEPT).contained("document", "entry", REQUIRED).contained("sibling", "outer", KEPT);
	}

	@Test
	public void aMovedElementKeepsTheContentsItsFeatureKeeps() {
		for (final boolean moveIsMine : new boolean[] { true, false }) {
			winner = moveIsMine ? Side.MINE : Side.THEIRS;
			final Builder deleted = model().root("other");
			final Result result = merge(tree("outer"), moveIsMine ? tree("other") : deleted,
				moveIsMine ? deleted : tree("other"));
			assertEquals(set("other", "inner", "sub", "entry", "document"), result.state().elements());
			assertEquals(new Place("other", KEPT), result.state().place("inner"));
			assertEquals(new Place("sub", KEPT), result.state().place("entry"));
			assertOneConflict(result, "inner");
		}
	}

	@Test
	public void aRenamedElementKeepsTheContentsItsFeatureKeeps() {
		final Result result = merge(tree("outer"), tree("outer").value("inner", NAME, "mine"), model().root("other"));
		// its container is needed, but was not changed itself
		assertEquals(set("other", "outer", "inner", "sub", "entry", "document"), result.state().elements());
	}

	@Test
	public void aMovedElementLosesWhatTheOtherSideDeletedInIt() {
		final Builder deleted = model().root("outer").root("other").contained("inner", "outer", KEPT)
			.contained("sub", "inner", KEPT).contained("sibling", "outer", KEPT);
		final Result result = merge(tree("outer"), tree("other"), deleted);
		assertEquals(set("outer", "other", "inner", "sub", "sibling"), result.state().elements());
		assertNoConflict(result);
	}

	@Test
	public void newContentsDontBringBackTheOthers() {
		final Result result = merge(tree("outer"), tree("outer").contained("new", "inner", KEPT), model().root("other"));
		assertEquals(set("other", "outer", "inner", "new"), result.state().elements());
	}

	@Test
	public void aLostMoveKeepsNothing() {
		winner = Side.THEIRS;
		final Result result = merge(tree("outer"), tree("other"), model().root("other"));
		assertEquals(set("other"), result.state().elements());
	}

	@Test
	public void requiredContentsGoWithTheirContainer() {
		final Result unchanged = merge(folder(), folder().value("other", NAME, "mine"), model().root("other"));
		assertEquals(set("other"), unchanged.state().elements());
		assertNoConflict(unchanged);

		winner = Side.THEIRS;
		final Result lost = merge(folder(), folder().value("entry", NAME, "mine"), model().root("other"));
		assertEquals(set("other"), lost.state().elements());
	}

	@Test
	public void theirsWinsDeletesEverythingTheyDeleted() {
		winner = Side.THEIRS;
		final Result result = merge(chapter(), chapter().value("p1", NAME, "mine"), model());
		assertEquals(set(), result.state().elements());
		assertOneConflict(result, "chapter", "section", "p1");
	}

	@Test
	public void changesInOneDeletedContainerAreDecidedTogether() {
		final Result result = merge(chapter(), chapter().value("p1", NAME, "mine").value("p2", NAME, "mine"),
			model().root("chapter"));
		assertEquals(set("chapter", "section", "p1", "p2"), result.state().elements());
		assertOneConflict(result, "section", "p1", "p2");
		assertEquals(1, asked.size());
	}

	@Test
	public void anElementICreatedKeepsTheContainerTheyDeleted() {
		final Result result = merge(chapter(), chapter().contained("new", "section", PARTS), model().root("chapter"));
		assertEquals(set("chapter", "section", "new"), result.state().elements());
		assertEquals(new Place("section", PARTS), result.state().place("new"));
		assertOneConflict(result, "section", "new");
	}

	@Test
	public void anElementIMovedThereKeepsTheContainerTheyDeleted() {
		final Result result = merge(chapter().root("x"), chapter().contained("x", "section", PARTS),
			model().root("chapter").root("x"));
		assertEquals(set("chapter", "section", "x"), result.state().elements());
		assertEquals(new Place("section", PARTS), result.state().place("x"));
		assertOneConflict(result, "section", "x");
	}

	@Test
	public void myDeletionStandsAndTheirNewElementGoesToTheRoot() {
		final Result result = merge(chapter(), model().root("chapter"), chapter().contained("new", "section", PARTS));
		assertEquals(set("chapter", "new"), result.state().elements());
		assertEquals(Place.ROOT, result.state().place("new"));
		assertEquals(Collections.singletonMap("new", new Place("section", PARTS)), result.movedToRoot());
	}

	@Test
	public void anElementTheyMovedIntoWhatIDeletedGoesToTheRoot() {
		final Result result = merge(chapter().contained("x", "chapter", PARTS),
			model().root("chapter").contained("x", "chapter", PARTS), chapter().contained("x", "section", PARTS));
		assertEquals(set("chapter", "x"), result.state().elements());
		assertEquals(Collections.singletonMap("x", new Place("section", PARTS)), result.movedToRoot());
	}

	@Test
	public void myNewElementIsKeptWhenTheirDeletionWins() {
		winner = Side.THEIRS;
		final Result result = merge(chapter(), chapter().contained("new", "section", PARTS), model().root("chapter"));
		assertEquals(set("chapter", "new"), result.state().elements());
		assertEquals(set("new"), result.movedToRoot().keySet());
	}

	@Test
	public void anElementBothDeletedStaysDeleted() {
		// they deleted the section, I only p1 in it: that is no reason to keep the section
		final Builder mine = model().root("chapter").contained("section", "chapter", PARTS).value("section", NAME, "s")
			.contained("p2", "section", PARTS);
		final Result result = merge(chapter(), mine, model().root("chapter"));
		assertEquals(set("chapter"), result.state().elements());
		assertNoConflict(result);
	}

	@Test
	public void deletingAReferencesTargetIsNoChangeToItsSource() {
		// I deleted x, which cleared a's reference; they deleted a
		final Builder base = model().root("a").root("x").value("a", REF, "x");
		final Result result = merge(base, model().root("a"), model().root("x"));
		assertEquals(set(), result.state().elements());
		assertNoConflict(result);
	}

	@Test
	public void aNewElementGoesWhereItsCreatorPutIt() {
		final Result result = merge(chapter(), chapter().value("p1", NAME, "mine").value("section", NAME, "mine"),
			chapter().contained("new", "p1", ONE).value("new", NAME, "theirs"));
		assertEquals(new Place("p1", ONE), result.state().place("new"));
		assertEquals("theirs", result.state().value("new", NAME));
		assertNoConflict(result);
	}

	@Test
	public void anElementBothSidesHaveButTheBaseLacksIsNoConflict() {
		// a commit whose answer was lost: the server has my new element, and I have changed nothing since
		final Builder both = model().root("a").root("new").value("new", NAME, "n");
		final Result result = merge(model().root("a"), both,
			model().root("a").root("new").value("new", NAME, "n").value("a", NAME, "theirs"));
		assertEquals(set("a", "new"), result.state().elements());
		assertEquals("theirs", result.state().value("a", NAME));
		assertNoConflict(result);
	}

	// ---- container ----

	@Test
	public void movesToDifferentContainersAreAConflict() {
		final Result result = merge(model().root("a").root("b").root("x"),
			model().root("a").root("b").contained("x", "a", PARTS),
			model().root("a").root("b").contained("x", "b", PARTS));
		assertEquals(new Place("a", PARTS), result.state().place("x"));
		assertOneConflict(result, "x");
	}

	@Test
	public void aPlaceForOneGoesToTheWinnerAndTheOtherGoesToTheRoot() {
		for (final Side side : Side.values()) {
			winner = side;
			final Result result = merge(model().root("a"), model().root("a").contained("x", "a", ONE),
				model().root("a").contained("y", "a", ONE));
			final String loser = side == Side.MINE ? "y" : "x";
			assertEquals(set("a", "x", "y"), result.state().elements());
			assertEquals(Collections.singletonMap(loser, new Place("a", ONE)), result.movedToRoot());
			assertOneConflict(result, "x", "y");
		}
	}

	@Test
	public void aKeptElementKeepsItsPlaceForOne() {
		// they replaced x, which I changed, by y
		final Result result = merge(model().root("a").contained("x", "a", ONE),
			model().root("a").contained("x", "a", ONE).value("x", NAME, "mine"),
			model().root("a").contained("y", "a", ONE));
		assertEquals(new Place("a", ONE), result.state().place("x"));
		assertEquals(Collections.singletonMap("y", new Place("a", ONE)), result.movedToRoot());
	}

	@Test
	public void movesThatCloseACycleAreAConflict() {
		for (final Side side : Side.values()) {
			winner = side;
			final Result result = merge(model().root("a").root("b"), model().root("a").contained("b", "a", PARTS),
				model().root("b").contained("a", "b", PARTS));
			assertEquals(side == Side.MINE ? Place.ROOT : new Place("b", PARTS), result.state().place("a"));
			assertEquals(side == Side.MINE ? new Place("a", PARTS) : Place.ROOT, result.state().place("b"));
			assertOneConflict(result, "a", "b");
			assertTrue("the losing move is undone, not moved to the root", result.movedToRoot().isEmpty());
		}
	}

	@Test
	public void breakingACycleLeavesOtherMovesAlone() {
		// they also moved b within z, which has no part in the cycle
		final Result result = merge(model().root("z").contained("b", "z", ONE).contained("c", "b", PARTS).root("d"),
			model().root("z").contained("b", "z", ONE).contained("c", "b", PARTS).contained("d", "c", PARTS),
			model().root("d").contained("z", "d", PARTS).contained("b", "z", PARTS).contained("c", "b", PARTS));
		assertEquals(Place.ROOT, result.state().place("z"));
		assertEquals(new Place("z", PARTS), result.state().place("b"));
		assertEquals(new Place("c", PARTS), result.state().place("d"));
		assertOneConflict(result, "z", "d");
	}

	// ---- references ----

	@Test
	public void aReferenceToADeletedElementIsRemoved() {
		final Result result = merge(model().root("a").root("x"),
			model().root("a").root("x").value("a", REF, "x").list("a", REFS, set("x")), model().root("a"));
		assertNull(result.state().value("a", REF));
		assertEquals(Collections.emptyList(), result.state().list("a", REFS));
		assertEquals(new HashSet<Slot>(Arrays.asList(Slot.value("a", REF), Slot.member("a", REFS, "x"))),
			result.removedReferences());
		assertNoConflict(result);
	}

	@Test
	public void aReferenceToAKeptElementComesBack() {
		final Result result = merge(model().root("a").root("x").value("a", REF, "x"),
			model().root("a").root("x").value("a", REF, "x").value("x", NAME, "mine"), model().root("a"));
		assertEquals("x", result.state().value("a", REF));
	}

	@Test
	public void theirNewReferenceWinsOverMyDeletionOfTheOldTarget() {
		final Result result = merge(model().root("a").root("x").root("y").value("a", REF, "x"),
			model().root("a").root("y"), model().root("a").root("x").root("y").value("a", REF, "y"));
		assertEquals("y", result.state().value("a", REF));
		assertNoConflict(result);
	}

	@Test
	public void theOtherEndOfAReferenceFollows() {
		final Result result = merge(
			model().root("a").root("b").root("x").root("y").value("a", REF, "x").list("x", USERS, set("a")),
			model().root("a").root("b").root("x").root("y").value("a", REF, "y").list("y", USERS, set("a")),
			model().root("a").root("b").root("x").root("y").value("a", REF, "x").value("b", REF, "x")
				.list("x", USERS, Arrays.asList("a", "b")));
		assertEquals(Arrays.<Object> asList("b"), result.state().list("x", USERS));
		assertEquals(Arrays.<Object> asList("a"), result.state().list("y", USERS));
		assertNoConflict(result);
	}

	@Test
	public void theOtherEndOfAListHeldByAnUnchangedElementStays() {
		final Result result = merge(
			model().root("a").root("x").list("a", REFS, set("x")).list("x", REFERRERS, set("a")),
			model().root("a").root("x").list("a", REFS, set("x")).list("x", REFERRERS, set("a")).value("x", NAME, "x"),
			model().root("a").root("x").root("b").list("a", REFS, set("x")).list("x", REFERRERS, set("a")));
		assertEquals(Arrays.<Object> asList("a"), result.state().list("x", REFERRERS));
		assertNoConflict(result);
	}

	@Test
	public void theOrderAtTheOtherEndDoesNotKeepADeletedElement() {
		final Result result = merge(
			model().root("a").root("b").root("x").value("a", REF, "x").value("b", REF, "x")
				.list("x", USERS, Arrays.asList("a", "b")),
			model().root("a").root("b").root("x").value("a", REF, "x").value("b", REF, "x")
				.list("x", USERS, Arrays.asList("b", "a")),
			model().root("a").root("b"));
		assertEquals(set("a", "b"), result.state().elements());
		assertNoConflict(result);
	}

	@Test
	public void anExclusiveReferenceHasOneHolder() {
		for (final Side side : Side.values()) {
			winner = side;
			final Result result = merge(model().root("a").root("b").root("x"),
				model().root("a").root("b").root("x").value("a", PARTNER, "x"),
				model().root("a").root("b").root("x").value("b", PARTNER, "x"));
			assertEquals(side == Side.MINE ? "x" : null, result.state().value("a", PARTNER));
			assertEquals(side == Side.MINE ? null : "x", result.state().value("b", PARTNER));
			assertOneConflict(result, "a", "b");
		}
	}

	// ---- order ----

	private List<Object> mergedOrder(String base, String mine, String theirs) {
		final Result result = merge(ordered(base), ordered(mine), ordered(theirs));
		if (orderMode != OrderMode.REPORT) {
			assertNoConflict(result);
		}
		return result.state().list("a", PARTS);
	}

	private static Builder ordered(String members) {
		final Builder builder = model().root("a");
		for (final String member : members.split("")) {
			builder.contained(member, "a", PARTS);
		}
		return builder;
	}

	private static List<Object> letters(String letters) {
		return Arrays.<Object> asList((Object[]) letters.split(""));
	}

	@Test
	public void newMembersFollowTheirNeighbour() {
		assertEquals(letters("bxcyd"), mergedOrder("bcd", "bxcd", "bcyd"));
	}

	@Test
	public void theOrderOfTheSideThatChangedItIsUsed() {
		assertEquals(letters("dcxb"), mergedOrder("bcd", "dcb", "bcxd"));
		assertEquals(letters("dcxb"), mergedOrder("bcd", "bcxd", "dcb"));
	}

	@Test
	public void bothOrdersChanged() {
		assertEquals(letters("dbcyx"), mergedOrder("bcd", "xcbd", "dbcy"));
		orderMode = OrderMode.MINE_FIRST;
		assertEquals(letters("xcbdy"), mergedOrder("bcd", "xcbd", "dbcy"));
	}

	@Test
	public void bothOrdersChangedCanBeReported() {
		orderMode = OrderMode.REPORT;
		assertEquals(letters("cbd"), mergedOrder("bcd", "cbd", "dbc"));
		winner = Side.THEIRS;
		assertEquals(letters("dbc"), mergedOrder("bcd", "cbd", "dbc"));
		assertEquals(2, asked.size());
	}

	@Test
	public void topLevelElementsHaveAnOrderToo() {
		final Result result = merge(model().root("a").root("b"), model().root("b").root("a"),
			model().root("a").root("x").root("b"));
		assertEquals(letters("bax"), result.state().roots());
	}

	// ---- groups ----

	@Test
	public void aGroupLosesAsAWhole() {
		winner = Side.THEIRS;
		myGroups = Collections.singletonList(
			(Set<Slot>) new HashSet<Slot>(Arrays.asList(Slot.value("a", NAME), Slot.value("b", NAME))));
		final Result result = merge(model().root("a").root("b"),
			model().root("a").value("a", NAME, "mine").root("b").value("b", NAME, "mine").value("b", TEXT, "mine"),
			model().root("a").value("a", NAME, "theirs").root("b"));
		assertEquals("theirs", result.state().value("a", NAME));
		assertNull("changed nowhere else, but in the group that lost", result.state().value("b", NAME));
		assertEquals("not in the group", "mine", result.state().value("b", TEXT));
		assertOneConflict(result, "a", "b");
	}

	@Test
	public void aGroupWithoutAConflictIsKept() {
		winner = Side.THEIRS;
		myGroups = Collections.singletonList(
			(Set<Slot>) new HashSet<Slot>(Arrays.asList(Slot.value("a", NAME), Slot.value("b", NAME))));
		final Result result = merge(model().root("a").root("b"),
			model().root("a").value("a", NAME, "mine").root("b").value("b", NAME, "mine"),
			model().root("a").root("b").value("b", TEXT, "theirs"));
		assertEquals("mine", result.state().value("a", NAME));
		assertNoConflict(result);
	}

	@Test
	public void aLosingGroupsNewElementIsKept() {
		theirGroups = Collections.singletonList((Set<Slot>) new HashSet<Slot>(
			Arrays.asList(Slot.existence("new"), Slot.place("new"), Slot.value("a", NAME), Slot.value("b", REF))));
		final Result result = merge(model().root("a").root("b"), model().root("a").value("a", NAME, "mine").root("b"),
			model().root("a").value("a", NAME, "theirs").root("b").contained("new", "a", PARTS).value("b", REF, "new"));
		assertEquals("mine", result.state().value("a", NAME));
		assertNull(result.state().value("b", REF));
		assertEquals(new Place("a", PARTS), result.state().place("new"));
		assertFalse(result.conflicts().get(0).elements().contains("new"));
	}
}
