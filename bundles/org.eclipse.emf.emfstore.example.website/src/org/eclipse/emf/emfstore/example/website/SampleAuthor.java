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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.emfstore.bowling.BowlingFactory;
import org.eclipse.emf.emfstore.bowling.Fan;
import org.eclipse.emf.emfstore.bowling.League;
import org.eclipse.emf.emfstore.bowling.Player;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * Plays the author at the main site: shares a project with leagues, players and fans, and then lets players win.
 */
@SuppressWarnings("nls")
public final class SampleAuthor {

	private static final int PLAYERS_PER_LEAGUE = 50;
	private static final int BEST = 10;
	private static final int MOST_VICTORIES = 100;
	private static final String[] FIRST = { "Ada", "Bela", "Carla", "Dan", "Edda", "Finn", "Gina", "Hugo", "Ines", "Jan" };
	private static final String[] LAST = { "Adler", "Berg", "Costa", "Diaz", "Engel", "Fox", "Gross", "Horn", "Ivanov",
		"Jansen" };

	private final Random random = new Random(1);
	private final List<Player> players = new ArrayList<Player>();
	private final List<Fan> fans = new ArrayList<Fan>();
	private final ESLocalProject project;

	/**
	 * Shares a new project.
	 *
	 * @param session an account that may share projects
	 * @param playerCount how many players it has, and as many fans
	 * @param monitor shows the progress
	 * @throws ESException if the server refuses it
	 */
	public SampleAuthor(ESUsersession session, int playerCount, IProgressMonitor monitor) throws ESException {
		project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("Bowling sample");
		final List<League> leagues = new ArrayList<League>();
		for (int i = 0; i < playerCount; i++) {
			if (i % PLAYERS_PER_LEAGUE == 0) {
				final League league = BowlingFactory.eINSTANCE.createLeague();
				league.setName("League " + (leagues.size() + 1));
				leagues.add(league);
			}
			final Player player = BowlingFactory.eINSTANCE.createPlayer();
			player.setName(FIRST[random.nextInt(FIRST.length)] + ' ' + LAST[random.nextInt(LAST.length)] + ' ' + (i + 1));
			player.setNumberOfVictories(random.nextInt(MOST_VICTORIES));
			leagues.get(leagues.size() - 1).getPlayers().add(player);
			players.add(player);
		}
		for (int i = 0; i < playerCount; i++) {
			final Fan fan = BowlingFactory.eINSTANCE.createFan();
			fan.setName("Fan " + (i + 1));
			fan.setFavouritePlayer(any(players));
			fans.add(fan);
		}
		RunESCommand.run(() -> {
			project.getModelElements().addAll(leagues);
			project.getModelElements().addAll(fans);
			return null;
		});
		project.shareProject(session, monitor);
	}

	/**
	 * @return the project of the author
	 */
	public ESLocalProject getProject() {
		return project;
	}

	/**
	 * @return all players
	 */
	public List<Player> getPlayers() {
		return players;
	}

	/**
	 * Lets some players win. The change must be committed afterwards.
	 *
	 * @param count how many
	 */
	public void win(int count) {
		RunESCommand.run(() -> {
			for (int i = 0; i < count; i++) {
				final Player winner = any(players);
				winner.setNumberOfVictories(winner.getNumberOfVictories() + 1);
			}
			return null;
		});
	}

	/**
	 * Lets one of the best players win several times, so that the home page changes. The change must be committed
	 * afterwards.
	 */
	public void winAtTheTop() {
		RunESCommand.run(() -> {
			final List<Player> best = players.stream()
				.sorted(Comparator.comparingInt(Player::getNumberOfVictories).reversed()).limit(BEST).toList();
			final Player winner = any(best);
			winner.setNumberOfVictories(winner.getNumberOfVictories() + 1 + random.nextInt(BEST));
			return null;
		});
	}

	/**
	 * Lets some fans choose another player. Only the pages of players show that.
	 *
	 * @param count how many
	 */
	public void changeFans(int count) {
		RunESCommand.run(() -> {
			for (int i = 0; i < count; i++) {
				any(fans).setFavouritePlayer(any(players));
			}
			return null;
		});
	}

	private <T> T any(List<T> list) {
		return list.get(random.nextInt(list.size()));
	}
}
