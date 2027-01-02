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
package org.eclipse.emf.emfstore.performance.test.scenario;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESCompositeOperationHandle;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.dsl.Delete;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.Test;

/**
 * The busiest day of a regatta: results come in race by race, and are sent in large batches, minutes apart, to users who
 * all work on one project. {@link ScenarioPerformanceTest} measures single steps with many small changes of one kind
 * instead.
 * <p>
 * All data is made up. What follows real use is only the shape: a commit has from ten to some thousand recorded changes,
 * typically a few hundred, in a handful of groups. About a third of them change attributes, half change references, and
 * the others create or delete elements.
 * </p>
 * <ul>
 * <li>The <b>timing</b> client captures the results of a number of races, or captures them again, and syncs.</li>
 * <li>The <b>desk</b> corrects some entries after every fourth batch. It doesn't update in between, so its sync merges
 * its own changes with up to four batches.</li>
 * <li>The <b>announcer</b> changes nothing and updates after every commit.</li>
 * <li>A <b>late</b> client is offline all day and updates once in the evening.</li>
 * </ul>
 * <p>
 * In the evening somebody checks the project out, and somebody opens it as it was in the middle of the day. All copies
 * must be equal then. The users take turns, so the times are those of a server that does one thing at a time.
 * </p>
 * <p>
 * Like {@link ScenarioPerformanceTest}, this runs unchanged on EMFStore 1.9.0 and takes its settings. Besides,
 * {@code emfstore.perf.batches} is the number of batches (12), and {@code emfstore.perf.elements} the approximate number
 * of elements in the morning (3,000).
 * </p>
 */
public class RegattaDayTest extends AbstractScenarioTest {

	/** Shares of a day's batches, and the number of changes that this share of them doesn't exceed. */
	private static final double[][] BATCH_SIZES = { { 0, 10 }, { 0.25, 80 }, { 0.5, 600 }, { 0.75, 1150 }, { 0.95, 2600 },
		{ 1, 4000 } };
	/** Recorded changes for each captured result, see {@link #capture(Copy, int)}. */
	private static final int CHANGES_PER_RESULT = 8;
	private static final int GROUPS_PER_BATCH = 5;
	private static final int ENTRIES_PER_RACE = 6;
	private static final int RACES_PER_EVENT = 8;
	private static final int CREWS_PER_CLUB = 40;
	private static final int BATCHES_PER_CORRECTION = 4;
	private static final int CORRECTIONS = 20;

	private final List<Measurement> day = new ArrayList<Measurement>();
	private Random random;
	private int clock;
	private int nextEntry;

	@Test
	public void day() throws Exception {
		final int elements = intSetting("elements", 3000); //$NON-NLS-1$
		final int batches = intSetting("batches", 12); //$NON-NLS-1$
		final int repetitions = intSetting("repetitions", 1); //$NON-NLS-1$
		final ESUsersession session = ESServer.FACTORY.createServer(ServerUtil.localhost(), proxy.getPort(),
			"emfstore test certificate (do not use in production!)") //$NON-NLS-1$
			.login(ServerUtil.superUser(), ServerUtil.superUserPassword());
		Delete.allRemoteProjects(session.getServer(), session);

		runDay(session, elements, BATCHES_PER_CORRECTION, false);
		long serverBytes = 0;
		for (int i = 0; i < repetitions; i++) {
			serverBytes = runDay(session, elements, batches, true);
		}

		final Map<String, Long> settings = new LinkedHashMap<String, Long>();
		settings.put("elements", (long) elements); //$NON-NLS-1$
		settings.put("batches", (long) batches); //$NON-NLS-1$
		settings.put("repetitions", (long) repetitions); //$NON-NLS-1$
		settings.put("serverBytes", serverBytes); //$NON-NLS-1$
		final Map<String, Summary> summaries = summarize();
		report(settings, summaries);
		checkLimits(summaries);
	}

	/** Runs one day and returns the size of the project's files on the server. */
	private long runDay(final ESUsersession session, int elements, int batches, boolean record) throws Exception {
		random = new Random(4711);
		clock = 0;
		nextEntry = 0;
		day.clear();
		final ESLocalProject original = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("regatta"); //$NON-NLS-1$
		populate(original, elements);
		final ESRemoteProject remote = original.shareProject(session, new NullProgressMonitor());
		final Copy timing = new Copy(original);
		final Copy desk = new Copy(checkout("morning-checkout", record, remote, session)); //$NON-NLS-1$
		final ESLocalProject announcer = remote.checkout("announcer", session, new NullProgressMonitor()); //$NON-NLS-1$
		final ESLocalProject late = remote.checkout("late", session, new NullProgressMonitor()); //$NON-NLS-1$

		final List<Integer> sizes = batchSizes(batches);
		for (int i = 0; i < batches; i++) {
			final int changes = sizes.get(i);
			measure("capture", record, new Callable<Void>() { //$NON-NLS-1$
				public Void call() throws Exception {
					capture(timing, changes);
					return null;
				}
			});
			final boolean correction = i % BATCHES_PER_CORRECTION == BATCHES_PER_CORRECTION - 1;
			if (correction) {
				correct(desk);
			}
			final String size = changes <= 150 ? "small" : changes <= 1500 ? "medium" : "large"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			measureTurn("sync-" + size, record, sync(timing.project)); //$NON-NLS-1$
			measureTurn("follow-" + size, record, update(announcer)); //$NON-NLS-1$
			if (correction) {
				measureTurn("desk-sync", record, sync(desk.project)); //$NON-NLS-1$
				measureTurn("follow-desk", record, update(announcer)); //$NON-NLS-1$
			}
		}
		if (record) {
			recordTotal("whole-day", day); //$NON-NLS-1$
		}

		measure("late-update", record, update(late)); //$NON-NLS-1$
		final ESLocalProject evening = checkout("evening-checkout", record, remote, session); //$NON-NLS-1$
		final int middle = evening.getBaseVersion().getIdentifier() / 2;
		measure("open-midday", record, new Callable<Void>() { //$NON-NLS-1$
			public Void call() throws Exception {
				final ESLocalProject past = remote.checkout("midday", session, //$NON-NLS-1$
					ESVersionSpec.FACTORY.createPRIMARY(middle), new NullProgressMonitor());
				assertEquals(middle, past.getBaseVersion().getIdentifier());
				return null;
			}
		});

		timing.project.update(new NullProgressMonitor());
		desk.project.update(new NullProgressMonitor());
		final String expected = contents(evening);
		assertEquals("timing", expected, contents(timing.project)); //$NON-NLS-1$
		assertEquals("desk", expected, contents(desk.project)); //$NON-NLS-1$
		assertEquals("announcer", expected, contents(announcer)); //$NON-NLS-1$
		assertEquals("late", expected, contents(late)); //$NON-NLS-1$

		final long serverBytes = size(new File(ServerConfiguration.getServerHome(),
			"project-" + original.getGlobalProjectId().getId())); //$NON-NLS-1$
		remote.delete(session, new NullProgressMonitor());
		Delete.allLocalProjects();
		return serverBytes;
	}

	private ESLocalProject checkout(final String name, boolean record, final ESRemoteProject remote,
		final ESUsersession session) throws Exception {
		final ESLocalProject[] copy = new ESLocalProject[1];
		measure(name, record, new Callable<Void>() {
			public Void call() throws Exception {
				copy[0] = remote.checkout(name, session, new NullProgressMonitor());
				return null;
			}
		});
		return copy[0];
	}

	/** Measures a step that recurs during the day, and adds it to the day's total. */
	private void measureTurn(String scenario, boolean record, Callable<Void> work) throws Exception {
		measure(scenario, record, work);
		if (record) {
			day.add(last(scenario));
		}
	}

	/** The sizes of a day's batches, spread evenly over their distribution, in a fixed random order. */
	private List<Integer> batchSizes(int batches) {
		final List<Integer> sizes = new ArrayList<Integer>();
		for (int i = 0; i < batches; i++) {
			final double share = (i + 0.5) / batches;
			int k = 1;
			while (share > BATCH_SIZES[k][0]) {
				k++;
			}
			final double[] from = BATCH_SIZES[k - 1];
			final double[] to = BATCH_SIZES[k];
			sizes.add((int) (from[1] + (to[1] - from[1]) * (share - from[0]) / (to[0] - from[0])));
		}
		Collections.shuffle(sizes, random);
		return sizes;
	}

	/** Events with races with entries under one root, and clubs with crews under the other. Every entry has a crew. */
	private static void populate(final ESLocalProject project, int elements) {
		final int entries = elements / 2;
		final TestElement events = element("events", "regatta"); //$NON-NLS-1$ //$NON-NLS-2$
		final TestElement clubs = element("clubs", "regatta"); //$NON-NLS-1$ //$NON-NLS-2$
		TestElement event = null;
		TestElement race = null;
		TestElement club = null;
		for (int i = 0; i < entries; i++) {
			if (i % (ENTRIES_PER_RACE * RACES_PER_EVENT) == 0) {
				event = element("event", "Event " + events.getContainedElements().size()); //$NON-NLS-1$ //$NON-NLS-2$
				events.getContainedElements().add(event);
			}
			if (i % ENTRIES_PER_RACE == 0) {
				race = element("race", "Race " + i / ENTRIES_PER_RACE); //$NON-NLS-1$ //$NON-NLS-2$
				race.setDescription("scheduled"); //$NON-NLS-1$
				event.getContainedElements().add(race);
			}
			if (i % CREWS_PER_CLUB == 0) {
				club = element("club", "Club " + i / CREWS_PER_CLUB); //$NON-NLS-1$ //$NON-NLS-2$
				clubs.getContainedElements().add(club);
			}
			final TestElement crew = element("crew", "Crew " + i); //$NON-NLS-1$ //$NON-NLS-2$
			for (int seat = 1; seat <= 8; seat++) {
				crew.getStrings().add("Rower " + i + '-' + seat); //$NON-NLS-1$
			}
			club.getContainedElements().add(crew);
			final TestElement entry = element("entry", String.valueOf(i)); //$NON-NLS-1$
			entry.setDescription("Bow " + i + ", lane " + (i % ENTRIES_PER_RACE + 1)); //$NON-NLS-1$ //$NON-NLS-2$
			entry.setReference(crew);
			race.getContainedElements().add(entry);
		}
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				project.getModelElements().add(events);
				project.getModelElements().add(clubs);
				return null;
			}
		});
	}

	private static TestElement element(String kind, String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.getStrings().add(kind);
		element.setName(name);
		return element;
	}

	/**
	 * Captures the results of the next entries, in a few groups, as a user does who reads in the results of some races. An
	 * entry that already has a result gets a new one instead.
	 */
	private void capture(final Copy copy, int changes) throws Exception {
		final int results = Math.max(1, changes / CHANGES_PER_RESULT);
		final int perGroup = Math.max(1, (results + GROUPS_PER_BATCH - 1) / GROUPS_PER_BATCH);
		for (int done = 0; done < results; done += perGroup) {
			final int count = Math.min(perGroup, results - done);
			group(copy.project, copy.entries.get(nextEntry), new Runnable() {
				public void run() {
					for (int i = 0; i < count; i++) {
						capture(copy.entries.get(nextEntry), 1 + i % ENTRIES_PER_RACE);
						nextEntry = (nextEntry + 1) % copy.entries.size();
					}
				}
			});
		}
	}

	private void capture(TestElement entry, int place) {
		// not EcoreUtil.delete, which searches the whole model for references each time
		entry.setOtherReference(null);
		entry.getContainedElements().clear();
		final TestElement result = TestmodelFactory.eINSTANCE.createTestElement();
		entry.getContainedElements().add(result);
		result.getStrings().add("result"); //$NON-NLS-1$
		result.setName("Place " + place); //$NON-NLS-1$
		result.setDescription(time());
		result.setReference(entry.getReference());
		result.setOtherReference((TestElement) entry.eContainer());
		entry.setOtherReference(result);
		entry.setName(time());
	}

	/** Corrects some entries, each in a way that doesn't conflict with capturing its result. */
	private void correct(final Copy copy) throws Exception {
		group(copy.project, copy.entries.get(0), new Runnable() {
			public void run() {
				for (int i = 0; i < CORRECTIONS; i++) {
					final TestElement entry = copy.entries.get(random.nextInt(copy.entries.size()));
					entry.setDescription("Bow " + random.nextInt(1000) + ", corrected " + time()); //$NON-NLS-1$ //$NON-NLS-2$
				}
			}
		});
	}

	/** Makes changes in one command, recorded as one composite operation. */
	private static void group(ESLocalProject project, TestElement about, final Runnable changes) throws Exception {
		// EMFStore records deletions when the command ends, so the operation must end after it
		final ESCompositeOperationHandle handle = project.beginCompositeOperation();
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				changes.run();
				return null;
			}
		});
		handle.end("Capture", "Captured results", project.getModelElementId(about)); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/** A time of the day that moves on by some milliseconds with each call. */
	private String time() {
		clock += 1 + random.nextInt(9999);
		return String.format("%02d:%02d:%02d.%03d", clock / 3600000 % 24, clock / 60000 % 60, clock / 1000 % 60, //$NON-NLS-1$
			clock % 1000);
	}

	/** Everything in a project as text, to compare copies. */
	private static String contents(ESLocalProject project) {
		final List<String> roots = new ArrayList<String>();
		for (final EObject root : project.getModelElements()) {
			final StringBuilder text = new StringBuilder();
			append(text, (TestElement) root);
			roots.add(text.toString());
		}
		Collections.sort(roots);
		return roots.toString();
	}

	private static void append(StringBuilder text, TestElement element) {
		text.append(element.getStrings()).append(element.getName()).append(',').append(element.getDescription());
		for (final TestElement target : new TestElement[] { element.getReference(), element.getOtherReference() }) {
			text.append(',').append(target == null ? null : target.getStrings().get(0) + target.getName());
		}
		final EList<TestElement> children = element.getContainedElements();
		text.append('{');
		for (final TestElement child : children) {
			append(text, child);
		}
		text.append('}');
	}

	private static long size(File file) {
		final File[] files = file.listFiles();
		if (files == null) {
			return file.length();
		}
		long size = 0;
		for (final File child : files) {
			size += size(child);
		}
		return size;
	}

	/** A user's copy of the project, with its entries in the order of the races. */
	private static final class Copy {
		private final ESLocalProject project;
		private final List<TestElement> entries = new ArrayList<TestElement>();

		Copy(ESLocalProject project) {
			this.project = project;
			for (final TestElement element : project.getAllModelElementsByClass(TestElement.class)) {
				if ("entry".equals(element.getStrings().get(0))) { //$NON-NLS-1$
					entries.add(element);
				}
			}
			Collections.sort(entries, new Comparator<TestElement>() {
				public int compare(TestElement a, TestElement b) {
					return Integer.compare(Integer.parseInt(a.getName()), Integer.parseInt(b.getName()));
				}
			});
		}
	}
}
