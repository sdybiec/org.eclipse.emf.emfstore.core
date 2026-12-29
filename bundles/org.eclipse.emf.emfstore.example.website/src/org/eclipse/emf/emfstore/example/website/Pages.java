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
package org.eclipse.emf.emfstore.example.website;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.bowling.Fan;
import org.eclipse.emf.emfstore.bowling.League;
import org.eclipse.emf.emfstore.bowling.Player;
import org.eclipse.emf.emfstore.client.ESReplicaIndex;
import org.eclipse.emf.emfstore.client.ESReplicaModel;
import org.eclipse.emf.emfstore.client.ESReplicaView;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdFactory;

/**
 * The pages of the site. Each is a function of the model and one parameter, and names all classes that it reads. A page
 * is <code>null</code> if the element it is about doesn't exist.
 */
@SuppressWarnings("nls")
public final class Pages {

	/** Finds the fans of a player. */
	static final ESReplicaIndex<Player, Fan> FANS = ESReplicaIndex.of(Fan.class, Fan::getFavouritePlayer);

	/** All leagues, and the best players. */
	public static final ESReplicaView<Void, Page> HOME = page("home", (model, nothing) -> home(model),
		League.class, Player.class);
	/** A league, by its id. */
	public static final ESReplicaView<String, Page> LEAGUE = page("league", Pages::league,
		League.class, Player.class);
	/** A player, by the id. */
	public static final ESReplicaView<String, Page> PLAYER = page("player", Pages::player,
		League.class, Player.class, Fan.class);
	/** Players by a part of their name, in lower case. */
	public static final ESReplicaView<String, Page> SEARCH = page("search", Pages::search,
		Player.class);

	private static final int LONGEST_LIST = 100;
	private static final int BEST = 10;
	private static final Comparator<Player> BY_VICTORIES = Comparator.comparingInt(Player::getNumberOfVictories)
		.reversed().thenComparing(Pages::name);

	private Pages() {
	}

	@SafeVarargs
	private static <P> ESReplicaView<P, Page> page(String name, ESReplicaView.Renderer<P, Page> renderer,
		Class<? extends EObject>... classes) {
		return ESReplicaView.of(name, renderer).dependingOn(classes)
			.withSize(page -> page.body().length + 2L * page.tag().length());
	}

	private static Page home(ESReplicaModel model) {
		final Collection<Player> players = model.getAllModelElementsByClass(Player.class);
		final String leagues = model.getAllModelElementsByClass(League.class).stream()
			.sorted(Comparator.comparing(Pages::name))
			.map(league -> row(link(model, "/leagues/", league, name(league)), league.getPlayers().size()))
			.collect(Collectors.joining());
		return document("Bowling", "<h1>Bowling</h1><h2>Best players</h2>"
			+ table("Player", "Victories", victories(model, players, BEST))
			+ "<h2>Leagues</h2>" + table("League", "Players", leagues));
	}

	private static Page league(ESReplicaModel model, String id) {
		if (!(find(model, id) instanceof final League league)) {
			return null;
		}
		return document(name(league), "<h1>" + escape(name(league)) + "</h1>"
			+ table("Player", "Victories", victories(model, league.getPlayers(), LONGEST_LIST)));
	}

	private static Page player(ESReplicaModel model, String id) {
		if (!(find(model, id) instanceof final Player player)) {
			return null;
		}
		final StringBuilder facts = new StringBuilder(row("Victories", player.getNumberOfVictories()));
		if (player.eContainer() instanceof final League league) {
			facts.append(row("League", link(model, "/leagues/", league, name(league))));
		}
		final List<Fan> fans = model.find(FANS, player);
		facts.append(row("Fans", fans.size()));
		return document(name(player), "<h1>" + escape(name(player)) + "</h1><table>" + facts + "</table>"
			+ (fans.isEmpty() ? "" : "<h2>Fans</h2><p>" + fans.stream().map(fan -> text(fan.getName())).sorted()
				.limit(LONGEST_LIST).map(Pages::escape).collect(Collectors.joining(", ")) + "</p>"));
	}

	private static Page search(ESReplicaModel model, String part) {
		final List<Player> found = model.getAllModelElementsByClass(Player.class).stream()
			.filter(player -> name(player).toLowerCase(Locale.ROOT).contains(part)).toList();
		return document("Search", "<h1>" + found.size() + " players with \"" + escape(part) + "\"</h1>"
			+ table("Player", "Victories", victories(model, found, LONGEST_LIST)));
	}

	/**
	 * @param title what was looked for
	 * @return a page that says that it isn't there
	 */
	static Page notFound(String title) {
		return document(title, "<h1>" + escape(title) + "</h1><p>This page doesn't exist, or what it showed was deleted.</p>");
	}

	private static EObject find(ESReplicaModel model, String id) {
		return model.getModelElement(ESModelElementIdFactory.fromString(id));
	}

	private static String victories(ESReplicaModel model, Collection<Player> players, int limit) {
		return players.stream().sorted(BY_VICTORIES).limit(limit)
			.map(player -> row(link(model, "/players/", player, name(player)), player.getNumberOfVictories()))
			.collect(Collectors.joining());
	}

	private static String table(String first, String second, String rows) {
		return "<table><tr><th>" + first + "</th><th class=\"number\">" + second + "</th></tr>" + rows + "</table>";
	}

	private static String row(String html, int number) {
		return "<tr><td>" + html + "</td><td class=\"number\">" + number + "</td></tr>";
	}

	private static String row(String html, String second) {
		return "<tr><td>" + html + "</td><td class=\"number\">" + second + "</td></tr>";
	}

	private static String link(ESReplicaModel model, String path, EObject element, String text) {
		return "<a href=\"" + path + escape(model.getModelElementId(element).getId()) + "\">" + escape(text) + "</a>";
	}

	private static String name(Player player) {
		return text(player.getName());
	}

	private static String name(League league) {
		return text(league.getName());
	}

	private static String text(String value) {
		return value == null || value.isBlank() ? "(no name)" : value;
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
			.replace("'", "&#39;");
	}

	private static Page document(String title, String main) {
		return Page.of("""
			<!DOCTYPE html>
			<html lang="en">
			<head>
			<meta charset="utf-8">
			<meta name="viewport" content="width=device-width, initial-scale=1">
			<title>%s</title>
			<link rel="stylesheet" href="/site.css">
			<script src="/site.js" defer></script>
			</head>
			<body>
			<header>
			<a href="/">Bowling</a>
			<form action="/search"><input type="search" name="q" maxlength="50" placeholder="Find a player" aria-label="Find a player"></form>
			</header>
			<p id="state" role="status"></p>
			<main>%s</main>
			</body>
			</html>
			""".formatted(escape(title), main));
	}
}
