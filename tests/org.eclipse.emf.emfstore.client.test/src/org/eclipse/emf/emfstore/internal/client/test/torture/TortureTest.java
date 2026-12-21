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

import static org.junit.Assert.fail;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.edit.command.ChangeCommand;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithSharedProject;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.impl.AdminBrokerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.ProjectInvariants;
import org.eclipse.emf.emfstore.internal.client.test.torture.Action.Kind;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Ignore;
import org.junit.Test;

/**
 * Torture test of update, commit and sync: several clients share one project and make random changes, undo and
 * redo, commit, update, sync and revert in a random order. After every step each client's project is checked with
 * {@link ProjectInvariants}, and at checkpoints all clients sync and must end up with the same project, equal to
 * what they saved and to a fresh checkout. Conflicts are resolved by keeping local changes, as an application with
 * a last-writer-wins policy would.
 * <p>
 * Each run is generated from a seed and recorded. A failing run is shortened by replaying it with steps left out,
 * keeping the shortest sequence that still fails the same way, and written to {@code target/torture}.
 * <p>
 * System properties, passed with {@code -Demfstore.torture.args="..."} to Maven:
 * <ul>
 * <li>{@code emfstore.torture.seed}: the first seed, default 1</li>
 * <li>{@code emfstore.torture.seeds}: how many seeds to run, default 3</li>
 * <li>{@code emfstore.torture.steps}: steps in each run, default 80</li>
 * <li>{@code emfstore.torture.clients}: clients, default 3</li>
 * <li>{@code emfstore.torture.shrinkSeconds}: time to spend shortening each failure, default 120</li>
 * </ul>
 */
public class TortureTest extends ESTestWithSharedProject {

	private static final String PREFIX = "emfstore.torture."; //$NON-NLS-1$
	private static final String PASSWORD = "secret"; //$NON-NLS-1$
	private static final int CHECKPOINT_EVERY = 20;
	// faults on a server call, in an action's value
	private static final String FAULT_REFUSE = "refuse "; //$NON-NLS-1$
	private static final String FAULT_LOSE = "lose answer of "; //$NON-NLS-1$
	// the server calls of commit, update and sync that faults are aimed at
	private static final String[] CALLS = { "resolveVersionSpec", "getChanges", "createVersion", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		"acquireProjectLease", "renewProjectLease", "releaseProjectLease", "createVersionWithLease" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
	private static final String FAULT_CHANGING_LISTENER = "listener changes the model"; //$NON-NLS-1$
	private static final String FAULT_THROWING_LISTENER = "listener throws"; //$NON-NLS-1$
	private static final int REPLAYS = 3;
	private static final String[] CONTAINMENTS = { "containedElements", "containedElements2", //$NON-NLS-1$ //$NON-NLS-2$
		"containedElement" }; //$NON-NLS-1$

	private final List<ACOrgUnitId> users = new ArrayList<ACOrgUnitId>();
	private final List<String> userNames = new ArrayList<String>();
	private final List<ESUsersession> sessions = new ArrayList<ESUsersession>();
	private int runs;
	// faults that did not fire, fired with the call succeeding, and fired with the call failing
	private final int[] faultStats = new int[3];

	// the clients' connection to the server, which can break calls
	private FaultyConnection faults;

	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Before
	public void breakableConnection() {
		faults = FaultyConnection.wrap(ESWorkspaceProviderImpl.getInstance().getConnectionManager());
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(faults.connection());
	}

	@After
	public void restoreConnection() {
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(faults.delegate());
	}

	private static int setting(String name, int defaultValue) {
		return Integer.getInteger(PREFIX + name, defaultValue);
	}

	/**
	 * Runs random histories. It runs only when {@code emfstore.torture.seeds} is set, because it is an
	 * exploration tool: it still finds the known failures below, and a new finding should become a fixed
	 * test. For example, through the test pom's {@code emfstore.torture.args}:
	 * {@code -Demfstore.torture.args="-Demfstore.torture.seeds=100 -Demfstore.torture.steps=200"}.
	 */
	@Test
	public void randomHistoriesKeepEveryClientConsistent() throws Exception {
		Assume.assumeTrue("set emfstore.torture.seeds to run random histories", //$NON-NLS-1$
			System.getProperty(PREFIX + "seeds") != null); //$NON-NLS-1$
		final int firstSeed = setting("seed", 1); //$NON-NLS-1$
		final int seeds = setting("seeds", 3); //$NON-NLS-1$
		final int steps = setting("steps", 80); //$NON-NLS-1$
		final int clients = setting("clients", 3); //$NON-NLS-1$
		final long shrinkMillis = setting("shrinkSeconds", 120) * 1000L; //$NON-NLS-1$

		final List<String> failures = new ArrayList<String>();
		try {
			createUsers(clients);
			for (int seed = firstSeed; seed < firstSeed + seeds; seed++) {
				final List<Action> recorded = new ArrayList<Action>();
				final Failure failure = run(new Random(seed), steps, null, recorded);
				System.out.println("TORTURE " + configuration() + " seed " + seed + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					+ (failure == null ? "passed" : "failed at step " + failure.step + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
						+ firstLine(failure.message)));
				if (failure != null) {
					final List<Action> prefix = prefix(recorded, failure);
					int reproduced = 0;
					for (int replay = 0; replay < REPLAYS; replay++) {
						final Failure again = run(null, 0, prefix, new ArrayList<Action>());
						if (again != null && failure.signature().equals(again.signature())) {
							reproduced++;
						}
					}
					final List<Action> shortest = reproduced == 0 ? prefix
						: shrink(prefix, failure, shrinkMillis);
					final Failure again = run(null, 0, shortest, new ArrayList<Action>());
					failures.add(report(seed, recorded, failure, reproduced, shortest,
						again == null ? failure : again));
				}
			}
		} finally {
			deleteUsers();
		}
		System.out.println("TORTURE " + configuration() + " faults: " + faultStats[0] + " did not fire, " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			+ faultStats[1] + " fired and the call still succeeded, " + faultStats[2] //$NON-NLS-1$
			+ " fired and the call failed"); //$NON-NLS-1$
		if (!failures.isEmpty()) {
			fail(failures.size() + " of the runs failed:\n" + String.join("\n", failures)); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/* ===== failures found by the random runs, kept as fixed sequences ===== */

	@Test
	public void undoOfACreateKeepsTheClientsInStep() throws Exception {
		assertScriptPasses(3,
			new Action(0, Kind.CREATE, "e0", null, "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(1, Kind.CREATE, "e1", null, "containedElements", true), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(1, Kind.UNDO, null, null, null));
	}

	/**
	 * Found by the random runs under TED: an error that escaped one command, a stack overflow on a containment
	 * cycle, left the command stack believing that command was still running. Every later command then counted as
	 * nested, so EMFStore never saw one complete, and ids of deleted elements stayed held for good.
	 */
	@Test
	public void anErrorEscapingACommandDoesNotBreakLaterCommands() throws Exception {
		createUsers(1);
		World world = null;
		try {
			world = new World(runs++);
			final TestClient client = world.clients.get(0);
			try {
				commandStack().execute(new ChangeCommand(client.getInternalProject()) {
					@Override
					protected void doExecute() {
						throw new StackOverflowError("thrown by the test"); //$NON-NLS-1$
					}
				});
			} catch (final StackOverflowError expected) {
				// the stack lets errors through; what matters is the commands after it
			}
			for (final Action action : new Action[] {
				new Action(0, Kind.CREATE, "e0", null, "containedElement", true), //$NON-NLS-1$ //$NON-NLS-2$
				new Action(0, Kind.DELETE, "e0", null, "0", true) }) { //$NON-NLS-1$ //$NON-NLS-2$
				String problem = perform(world, action);
				if (problem == null) {
					problem = checkAll(world);
				}
				if (problem != null) {
					fail(action + ": " + problem); //$NON-NLS-1$
				}
			}
		} finally {
			if (world != null) {
				world.dispose();
			}
			deleteUsers();
		}
	}

	/**
	 * Under TED an EMFStore command is undoable too. Its undo used to take the recorded create out of an
	 * in-memory change package as well, leaving only the delete recorded for the undo, and the next
	 * update then failed its checksum.
	 */
	@Test
	public void undoOfAnEMFStoreCommandKeepsItsOperations() throws Exception {
		assertScriptPasses(3,
			new Action(0, Kind.CREATE, "e0", null, "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(1, Kind.CREATE, "e1", null, "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(1, Kind.UNDO, null, null, null));
	}

	@Test
	public void undoOfADeleteRestoresTheElementInPlace() throws Exception {
		assertScriptPasses(3,
			new Action(2, Kind.CREATE, "e0", null, "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(2, Kind.COMMIT, null, null, null),
			new Action(0, Kind.CREATE, "e1", null, "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(0, Kind.DELETE, "e0", null, "0", true), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(1, Kind.UNDO, null, null, null));
	}

	/**
	 * Found by the random runs, seed 80: undoing a delete of a referenced element through EMF's recorded undo restored
	 * the reference while the element was still held by the undo's change record, so the change record was added to
	 * the project as a new element. One client, no server calls.
	 */
	@Test
	public void undoOfADeleteLeavesNoChangeRecordsInTheProject() throws Exception {
		assertScriptPasses(3,
			new Action(1, Kind.CREATE, "e5", null, "containedElement", true),
			new Action(1, Kind.CREATE, "e6", null, "containedElement", true),
			new Action(1, Kind.ADD_REFERENCE, "e6", "e5", null, true),
			new Action(1, Kind.DELETE, "e5", null, "1", true),
			new Action(1, Kind.UNDO, null, null, null));
	}

	/**
	 * Found by the random runs, seed 1: an undone delete brought the element back under a new id. When another client
	 * then kept its own change to the parent over the parent's deletion, the element's first and second creation both
	 * survived, and every client had two copies of it.
	 */
	@Test
	public void undoOfADeleteDoesNotDuplicateAnElement() throws Exception {
		assertScriptPasses(3,
			new Action(2, Kind.CREATE, "e1", null, "containedElement", true),
			new Action(1, Kind.CREATE, "e3", null, "containedElements2", true),
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(0, Kind.CREATE, "e13", "e3", "containedElements", true),
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(1, Kind.CREATE, "e14", "e13", "containedElement", true),
			new Action(2, Kind.ADD_REFERENCE, "e13", "e1", null),
			new Action(1, Kind.DELETE, "e14", null, "0", true),
			new Action(0, Kind.UNDO, null, null, null),
			new Action(1, Kind.DELETE, "e13", null, "0", true));
	}

	/** The smallest containment cycle: two clients each move one of two elements into the other. */
	@Test
	public void crossedMovesDoNotCreateAContainmentCycle() throws Exception {
		assertScriptPasses(2,
			new Action(0, Kind.CREATE, "e0", null, "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(0, Kind.CREATE, "e1", null, "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(0, Kind.MOVE, "e0", "e1", "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			new Action(1, Kind.MOVE, "e1", "e0", "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			new Action(0, Kind.CONVERGE, null, null, null));
	}

	/**
	 * Found by the random runs, seed 79. One client deletes an element while others move elements into it and around it. Keeping the local
	 * delete rejects the moves into it, and moving those back, together with the incoming moves that were accepted, would put an element inside
	 * itself, which the server refuses. The incoming moves on that path must be rejected too.
	 */
	@Test
	public void concurrentMovesDoNotCreateAContainmentCycle() throws Exception {
		assertScriptPasses(3,
			new Action(0, Kind.CREATE, "e5", null, "containedElements"),
			new Action(1, Kind.CREATE, "e9", null, "containedElement"),
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(1, Kind.CREATE, "e15", "e5", "containedElements2"),
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(0, Kind.CREATE, "e17", "e15", "containedElements2"),
			new Action(2, Kind.CREATE, "e18", null, "containedElements"),
			new Action(0, Kind.CREATE, "e19", null, "containedElement"),
			new Action(2, Kind.CREATE, "e20", "e18", "containedElement", true),
			new Action(0, Kind.CREATE, "e21", "e17", "containedElements", true),
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(2, Kind.CREATE, "e24", "e21", "containedElement"),
			new Action(2, Kind.CREATE, "e25", "e19", "containedElement"),
			new Action(2, Kind.MOVE, "e17", "e9", "containedElements", true),
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(0, Kind.MOVE, "e24", "e20", "containedElements", true),
			new Action(1, Kind.MOVE, "e21", "e20", "containedElements2", true),
			new Action(0, Kind.MOVE, "e19", "e24", "containedElements2", true),
			new Action(1, Kind.MOVE, "e9", "e25", "containedElements"),
			new Action(2, Kind.REMOVE_FROM_CONTAINER, "e20", null, null, true),
			new Action(0, Kind.CONVERGE, null, null, null));
	}

	/**
	 * Found by the random runs, seed 13. A listener that changes the model during an update makes the update stop and roll back. The rollback
	 * reverses the update with EMF's change recorder, and while it ran, an element held by the change record was taken into the project, so it
	 * stayed in the id maps after leaving the project. The same cause as undo of a delete; the change notifier now ignores such elements.
	 */
	@Test
	public void aListenerChangingTheModelDuringAnUpdateKeepsTheIdMapsRight() throws Exception {
		assertScriptPasses(3,
			new Action(2, Kind.CREATE, "e4", null, "containedElements2"),
			new Action(2, Kind.CREATE, "e5", null, "containedElement"),
			new Action(0, Kind.CREATE, "e6", null, "containedElements2", true),
			new Action(0, Kind.CREATE, "e8", "e6", "containedElements2"),
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(0, Kind.CREATE, "e12", "e4", "containedElement"),
			new Action(2, Kind.CREATE, "e13", "e5", "containedElement"),
			new Action(0, Kind.MOVE, "e6", "e12", "containedElements", true),
			new Action(0, Kind.CREATE, "e15", "e6", "containedElements2", true),
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(1, Kind.MOVE, "e13", "e6", "containedElements2", true),
			new Action(1, Kind.DELETE, "e12", null, "0", true),
			new Action(1, Kind.COMMIT, null, null, "refuse renewProjectLease"),
			new Action(0, Kind.SET_REFERENCE, "e8", "e15", null, true),
			new Action(0, Kind.CREATE, "e19", "e5", "containedElement"),
			new Action(0, Kind.UPDATE, null, null, "listener changes the model"));
	}

	/**
	 * Found by the random runs with faults, seed 34. A listener throws during an update by a client with an unsent move, the update rolls
	 * back, and the next update fails its checksum.
	 */
	@Test
	public void aThrowingListenerDuringAnUpdateLeavesTheClientAbleToSync() throws Exception {
		assertScriptPasses(3,
			new Action(1, Kind.CREATE, "e9", null, "containedElement", true), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(2, Kind.CREATE, "e11", "e9", "containedElements"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			new Action(2, Kind.CREATE, "e23", null, "containedElements2", true), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(0, Kind.CONVERGE, null, null, null),
			new Action(1, Kind.MOVE, "e23", "e11", "containedElements2", true), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			new Action(0, Kind.CREATE, "e31", null, "containedElement", true), //$NON-NLS-1$ //$NON-NLS-2$
			new Action(0, Kind.COMMIT, null, null, null),
			new Action(1, Kind.UPDATE, null, null, FAULT_THROWING_LISTENER),
			new Action(0, Kind.CONVERGE, null, null, null));
	}

	private void assertScriptPasses(int clients, Action... script) throws Exception {
		try {
			createUsers(clients);
			final Failure failure = run(null, 0, java.util.Arrays.asList(script), new ArrayList<Action>());
			if (failure != null) {
				fail("step " + failure.step + ": " + failure.message); //$NON-NLS-1$ //$NON-NLS-2$
			}
		} finally {
			deleteUsers();
		}
	}

	/* ===== a run ===== */

	/**
	 * Runs generated steps (script {@code null}) or replays a script against fresh clients.
	 *
	 * @return the first failure, or {@code null}
	 */
	private Failure run(Random random, int steps, List<Action> script, List<Action> recorded) {
		World world = null;
		try {
			world = new World(runs++);
			final int count = script == null ? steps : script.size();
			for (int step = 0; step < count; step++) {
				final Action action;
				if (script != null) {
					action = script.get(step);
				} else if ((step + 1) % CHECKPOINT_EVERY == 0) {
					action = new Action(0, Kind.CONVERGE, null, null, null);
				} else {
					action = generate(random, world);
				}
				recorded.add(action);
				String problem = action.kind == Kind.CONVERGE ? converge(world, false) : perform(world, action);
				if (Boolean.getBoolean(PREFIX + "trace")) { //$NON-NLS-1$
					trace(world, action);
				}
				if (problem == null) {
					problem = checkAll(world);
				}
				if (problem != null) {
					return new Failure(step, problem);
				}
			}
			final String problem = converge(world, true);
			return problem == null ? null : new Failure(count, problem);
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final Throwable ex) {
			// END SUPRESS CATCH EXCEPTION
			// a corrupted project can make anything throw, even overflow the stack
			return new Failure(Math.max(0, recorded.size() - 1), "harness: " + stackTrace(ex)); //$NON-NLS-1$
		} finally {
			if (world != null) {
				world.dispose();
			}
		}
	}

	private final class World {
		final List<TestClient> clients = new ArrayList<TestClient>();
		final ESRemoteProject remote;
		int names;

		World(int run) throws Exception {
			commandStack().flush();
			final ESLocalProject origin = ESWorkspaceProvider.INSTANCE.getWorkspace()
				.createLocalProject("torture " + run); //$NON-NLS-1$
			remote = origin.shareProject(getSuperUsersession(), new NullProgressMonitor());
			final ProjectId projectId = ESLocalProjectImpl.class.cast(origin).toInternalAPI().getProjectId();
			origin.delete(new NullProgressMonitor());
			final AdminBrokerImpl broker = adminBroker();
			for (int i = 0; i < sessions.size(); i++) {
				broker.addParticipant(projectId, users.get(i), Roles.writer());
				final ESLocalProject checkout = remote.checkout(userNames.get(i) + " " + run, sessions.get(i), //$NON-NLS-1$
					new NullProgressMonitor());
				clients.add(new TestClient(userNames.get(i), sessions.get(i), checkout));
			}
		}

		void dispose() {
			try {
				commandStack().flush();
				// BEGIN SUPRESS CATCH EXCEPTION
			} catch (final Throwable ex) {
				// END SUPRESS CATCH EXCEPTION
				// a broken run may leave commands that cannot be flushed cleanly
			}
			for (final TestClient client : clients) {
				try {
					client.getProject().delete(new NullProgressMonitor());
					// BEGIN SUPRESS CATCH EXCEPTION
				} catch (final Throwable ex) {
					// END SUPRESS CATCH EXCEPTION
					// a broken client may not delete cleanly; the next run uses new ones
				}
			}
			try {
				remote.delete(getSuperUsersession(), new NullProgressMonitor());
			} catch (final Exception ex) {
				// as above
			}
		}
	}

	/* ===== generating steps ===== */

	private Action generate(Random random, World world) {
		final Action action = generateKind(random, world);
		if (action.kind.ordinal() <= Kind.MOVE.ordinal() && random.nextBoolean()) {
			return new Action(action.client, action.kind, action.element, action.other, action.value, true);
		}
		final boolean serverCall = action.kind == Kind.COMMIT || action.kind == Kind.UPDATE
			|| action.kind == Kind.SYNC;
		if (serverCall && random.nextInt(100) < setting("faults", 25)) { //$NON-NLS-1$
			final int fault = random.nextInt(action.kind == Kind.COMMIT ? 2 : 4);
			final String value;
			if (fault == 0) {
				value = FAULT_REFUSE + CALLS[random.nextInt(CALLS.length)];
			} else if (fault == 1) {
				value = FAULT_LOSE + CALLS[random.nextInt(CALLS.length)];
			} else if (fault == 2) {
				value = FAULT_CHANGING_LISTENER;
			} else {
				value = FAULT_THROWING_LISTENER;
			}
			return new Action(action.client, action.kind, null, null, value);
		}
		return action;
	}

	private Action generateKind(Random random, World world) {
		final int client = random.nextInt(world.clients.size());
		final List<String> names = new ArrayList<String>(elements(world.clients.get(client)).keySet());
		final int roll = random.nextInt(100);
		if (names.size() < 3 || roll < 18) {
			final String parent = names.isEmpty() || random.nextInt(10) < 3 ? null : pick(random, names);
			return new Action(client, Kind.CREATE, "e" + world.names++, parent, //$NON-NLS-1$
				CONTAINMENTS[random.nextInt(CONTAINMENTS.length)]);
		}
		final String element = pick(random, names);
		final String target = pick(random, names);
		final String value = "v" + random.nextInt(1000); //$NON-NLS-1$
		if (roll < 25) {
			return new Action(client, Kind.DELETE, element, null, String.valueOf(random.nextInt(2)));
		} else if (roll < 28) {
			return new Action(client, Kind.REMOVE_FROM_CONTAINER, element, null, null);
		} else if (roll < 38) {
			return new Action(client, Kind.SET_DESCRIPTION, element, null, value);
		} else if (roll < 43) {
			return new Action(client, Kind.ADD_STRING, element, null, value);
		} else if (roll < 46) {
			return new Action(client, Kind.REMOVE_STRING, element, null, null);
		} else if (roll < 53) {
			return new Action(client, Kind.SET_REFERENCE, element, random.nextInt(8) == 0 ? null : target, null);
		} else if (roll < 59) {
			return new Action(client, Kind.ADD_REFERENCE, element, target, null);
		} else if (roll < 62) {
			return new Action(client, Kind.REMOVE_REFERENCE, element, null, null);
		} else if (roll < 66) {
			return new Action(client, Kind.SET_N_TO_1, element, target, null);
		} else if (roll < 69) {
			return new Action(client, Kind.ADD_N_TO_M, element, target, null);
		} else if (roll < 75) {
			return new Action(client, Kind.MOVE, element, random.nextInt(4) == 0 ? null : target,
				CONTAINMENTS[random.nextInt(2)]);
		} else if (roll < 79) {
			return new Action(client, Kind.UNDO, null, null, null);
		} else if (roll < 81) {
			return new Action(client, Kind.REDO, null, null, null);
		} else if (roll < 87) {
			return new Action(client, Kind.COMMIT, null, null, null);
		} else if (roll < 92) {
			return new Action(client, Kind.UPDATE, null, null, null);
		} else if (roll < 98) {
			return new Action(client, Kind.SYNC, null, null, null);
		}
		return new Action(client, Kind.REVERT, null, null, null);
	}

	private static String pick(Random random, List<String> names) {
		return names.get(random.nextInt(names.size()));
	}

	/* ===== performing steps ===== */

	/** @return a problem, or {@code null} */
	private String perform(World world, final Action action) {
		if (isFault(action.value)) {
			return performWithFault(world, action);
		}
		return performPlainly(world, action);
	}

	private static boolean isFault(String value) {
		return value != null && (value.startsWith(FAULT_REFUSE) || value.startsWith(FAULT_LOSE)
			|| value.equals(FAULT_CHANGING_LISTENER) || value.equals(FAULT_THROWING_LISTENER));
	}

	/**
	 * Performs a server call with a fault. The call may fail; what counts is that every client stays
	 * consistent and they all converge afterwards.
	 */
	private String performWithFault(World world, Action action) {
		final Action plain = new Action(action.client, action.kind, null, null, null);
		final Project project = world.clients.get(action.client).getInternalProject();
		final FaultyListener listener = action.value.startsWith("listener") ? new FaultyListener( //$NON-NLS-1$
			FAULT_THROWING_LISTENER.equals(action.value))
			: null;
		if (listener != null) {
			project.eAdapters().add(listener);
		} else if (action.value.startsWith(FAULT_REFUSE)) {
			faults.arm(FaultyConnection.Mode.REFUSE, action.value.substring(FAULT_REFUSE.length()));
		} else {
			faults.arm(FaultyConnection.Mode.LOSE_ANSWER, action.value.substring(FAULT_LOSE.length()));
		}
		try {
			final String problem = performPlainly(world, plain);
			final boolean broken = faults.disarm() || listener != null && listener.done;
			faultStats[broken ? problem == null ? 1 : 2 : 0]++;
			if (Boolean.getBoolean(PREFIX + "trace")) { //$NON-NLS-1$
				System.out.println("FAULT " + action + (broken ? " fired" : " did not fire") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					+ (problem == null ? ", call succeeded" : ", call failed: " + firstLine(problem))); //$NON-NLS-1$ //$NON-NLS-2$
			}
			return null;
		} finally {
			faults.disarm();
			if (listener != null) {
				project.eAdapters().remove(listener);
			}
		}
	}

	private String performPlainly(World world, final Action action) {
		final TestClient client = world.clients.get(action.client);
		try {
			switch (action.kind) {
			case UNDO:
				if (commandStack().canUndo()) {
					commandStack().undo();
				}
				return null;
			case REDO:
				if (commandStack().canRedo()) {
					commandStack().redo();
				}
				return null;
			case COMMIT:
				try {
					client.commit();
				} catch (final ESUpdateRequiredException ex) {
					// refused: another client committed first
				}
				return null;
			case UPDATE:
				client.update(ConflictPolicy.MINE_WINS);
				return null;
			case SYNC:
				client.sync(ConflictPolicy.MINE_WINS);
				return null;
			case REVERT:
				client.getProject().revert();
				return null;
			default:
				edit(client, action);
				return null;
			}
		} catch (final Exception ex) {
			return action + " threw " + stackTrace(ex); //$NON-NLS-1$
		} catch (final AssertionError ex) {
			return action + " threw " + stackTrace(ex); //$NON-NLS-1$
		}
	}

	private void edit(final TestClient client, final Action action) {
		final Map<String, TestElement> elements = elements(client);
		final TestElement element = action.element == null ? null : elements.get(action.element);
		final TestElement other = action.other == null ? null : elements.get(action.other);
		if (action.kind != Kind.CREATE && element == null || action.other != null && other == null) {
			// the element was deleted, here or by another client: nothing to do
			return;
		}
		if (action.undoable) {
			commandStack().execute(new ChangeCommand(client.getInternalProject()) {
				@Override
				protected void doExecute() {
					change(client, action, element, other);
				}
			});
			return;
		}
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				change(client, action, element, other);
				return null;
			}
		});
	}

	private static void change(TestClient client, Action action, TestElement element, TestElement other) {
		switch (action.kind) {
		case CREATE: {
			final TestElement created = TestmodelFactory.eINSTANCE.createTestElement();
			created.setName(action.element);
			if (other == null) {
				client.getProject().getModelElements().add(created);
			} else if ("containedElement".equals(action.value)) { //$NON-NLS-1$
				other.setContainedElement(created);
			} else if ("containedElements2".equals(action.value)) { //$NON-NLS-1$
				other.getContainedElements2().add(created);
			} else {
				other.getContainedElements().add(created);
			}
			break;
		}
		case DELETE:
			if ("0".equals(action.value)) { //$NON-NLS-1$
				EcoreUtil.delete(element, true);
			} else {
				client.getInternalProject().deleteModelElement(element);
			}
			break;
		case REMOVE_FROM_CONTAINER:
			if (element.eContainer() instanceof Project) {
				client.getProject().getModelElements().remove(element);
			} else {
				EcoreUtil.remove(element);
			}
			break;
		case SET_DESCRIPTION:
			element.setDescription(action.value);
			break;
		case ADD_STRING:
			element.getStrings().add(action.value);
			break;
		case REMOVE_STRING:
			if (!element.getStrings().isEmpty()) {
				element.getStrings().remove(0);
			}
			break;
		case SET_REFERENCE:
			element.setReference(other);
			break;
		case ADD_REFERENCE:
			if (!element.getReferences().contains(other)) {
				element.getReferences().add(other);
			}
			break;
		case REMOVE_REFERENCE:
			if (!element.getReferences().isEmpty()) {
				element.getReferences().remove(0);
			}
			break;
		case SET_N_TO_1:
			element.setNonContained_NTo1(other);
			break;
		case ADD_N_TO_M:
			if (!element.getNonContained_NToM().contains(other)) {
				element.getNonContained_NToM().add(other);
			}
			break;
		case MOVE:
			if (other == null) {
				if (!(element.eContainer() instanceof Project)) {
					client.getProject().getModelElements().add(element);
				}
			} else if (other != element && !EcoreUtil.isAncestor(element, other)) {
				if ("containedElements2".equals(action.value)) { //$NON-NLS-1$
					other.getContainedElements2().add(element);
				} else {
					other.getContainedElements().add(element);
				}
			}
			break;
		default:
			throw new IllegalArgumentException(action.toString());
		}
	}

	/** The client's elements by name, found by walking its containment tree rather than its id maps. */
	private static Map<String, TestElement> elements(TestClient client) {
		final Map<String, TestElement> elements = new TreeMap<String, TestElement>();
		for (final EObject root : client.getInternalProject().getModelElements()) {
			collect(root, elements);
			for (final java.util.Iterator<EObject> it = root.eAllContents(); it.hasNext();) {
				collect(it.next(), elements);
			}
		}
		return elements;
	}

	/**
	 * The harness gives every element it creates a new name, so two elements with one name mean that
	 * EMFStore made a second copy of an element.
	 */
	private static String duplicateNames(TestClient client) {
		final Map<String, Integer> counts = new TreeMap<String, Integer>();
		for (final java.util.Iterator<EObject> it = EcoreUtil.getAllContents(
			client.getInternalProject().getModelElements(), false); it.hasNext();) {
			final EObject object = it.next();
			if (object instanceof TestElement && ((TestElement) object).getName() != null) {
				final String name = ((TestElement) object).getName();
				counts.put(name, counts.containsKey(name) ? counts.get(name) + 1 : 1);
			}
		}
		final StringBuilder twice = new StringBuilder();
		for (final Map.Entry<String, Integer> entry : counts.entrySet()) {
			if (entry.getValue() > 1) {
				twice.append(' ').append(entry.getKey()).append(" x").append(entry.getValue()); //$NON-NLS-1$
			}
		}
		return twice.length() == 0 ? null
			: "elements exist more than once after converging:" + twice; //$NON-NLS-1$
	}

	private static void collect(EObject object, Map<String, TestElement> elements) {
		if (object instanceof TestElement && ((TestElement) object).getName() != null) {
			elements.put(((TestElement) object).getName(), (TestElement) object);
		}
	}

	private static CommandStack commandStack() {
		return ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack();
	}

	/** An element, its id and its contents, for traces. */
	private static String tree(TestClient client, EObject object) {
		final StringBuilder text = new StringBuilder(object instanceof TestElement ? String.valueOf(((TestElement) object).getName())
			: object.eClass().getName());
		final org.eclipse.emf.emfstore.internal.common.model.ModelElementId id = client.getInternalProject().getModelElementId(object);
		text.append(':').append(id == null ? "none" : id.getId().substring(0, 6)); //$NON-NLS-1$
		if (!object.eContents().isEmpty()) {
			text.append('[');
			for (final EObject child : object.eContents()) {
				text.append(tree(client, child)).append(' ');
			}
			text.append(']');
		}
		return text.toString();
	}

	/** Prints each client's root order and the operations it has recorded but not committed. */
	private static void trace(World world, Action action) {
		final StringBuilder text = new StringBuilder("TRACE ").append(action).append('\n'); //$NON-NLS-1$
		for (final TestClient client : world.clients) {
			text.append("  ").append(client).append(" roots"); //$NON-NLS-1$ //$NON-NLS-2$
			for (final EObject root : client.getInternalProject().getModelElements()) {
				text.append(' ').append(tree(client, root));
			}
			text.append(" ops"); //$NON-NLS-1$
			final org.eclipse.emf.emfstore.server.ESCloseableIterable<org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation> operations = client
				.getProjectSpace().getLocalChangePackage().operations();
			try {
				for (final org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation operation : operations
					.iterable()) {
					text.append(' ').append(describe(operation));
				}
			} finally {
				operations.close();
			}
			text.append('\n');
		}
		System.out.print(text);
	}

	private static String describe(org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation operation) {
		final StringBuilder text = new StringBuilder(operation.eClass().getName());
		if (operation.getModelElementId() != null) {
			final String id = operation.getModelElementId().getId();
			// the start of an EMF UUID varies, its end is the same for all ids of a JVM
			text.append(':').append(id.substring(0, Math.min(id.length(), 6)));
		}
		if (operation instanceof org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation) {
			text.append('{');
			for (final org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation sub : ((org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation) operation)
				.getSubOperations()) {
				text.append(describe(sub)).append(' ');
			}
			text.append('}');
		}
		if (operation instanceof org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation) {
			text.append(((org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation) operation).isDelete() ? "(delete" : "(create"); //$NON-NLS-1$ //$NON-NLS-2$
			for (final org.eclipse.emf.emfstore.internal.server.model.versioning.operations.ReferenceOperation sub : ((org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation) operation)
				.getSubOperations()) {
				text.append(' ').append(describe(sub));
			}
			text.append(" ids");
			for (final java.util.Map.Entry<org.eclipse.emf.ecore.EObject, org.eclipse.emf.emfstore.internal.common.model.ModelElementId> entry : ((org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation) operation)
				.getEObjectToIdMap()) {
				final String name = entry.getKey() instanceof org.eclipse.emf.emfstore.test.model.TestElement
					? ((org.eclipse.emf.emfstore.test.model.TestElement) entry.getKey()).getName() : "?"; //$NON-NLS-1$
				text.append(' ').append(name).append('=').append(entry.getValue().getId().substring(0, 6));
			}
			text.append(')');
		}
		if (operation instanceof org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceOperation) {
			final org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceOperation reference = (org.eclipse.emf.emfstore.internal.server.model.versioning.operations.MultiReferenceOperation) operation;
			text.append('(').append(reference.getFeatureName()).append(reference.isAdd() ? " add@" : " remove@") //$NON-NLS-1$ //$NON-NLS-2$
				.append(reference.getIndex()).append(')');
		}
		return text.toString();
	}

	/* ===== checks ===== */

	private static String checkAll(World world) {
		for (final TestClient client : world.clients) {
			final List<String> violations = ProjectInvariants.check(client.getProjectSpace(), true);
			if (!violations.isEmpty()) {
				return client + ": " + String.join("; ", violations); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return null;
	}

	/**
	 * Has every client sync, twice so that each sees the others' changes, then compares them with each other, with
	 * what they saved and, at the end, with a fresh checkout.
	 */
	private String converge(World world, boolean withCheckout) throws Exception {
		for (int pass = 0; pass < 2; pass++) {
			for (final TestClient client : world.clients) {
				final Action sync = new Action(world.clients.indexOf(client), Kind.SYNC, null, null, "converge"); //$NON-NLS-1$
				final String problem = perform(world, sync);
				if (Boolean.getBoolean(PREFIX + "trace")) { //$NON-NLS-1$
					trace(world, sync);
				}
				if (problem != null) {
					return problem;
				}
			}
		}
		for (final TestClient client : world.clients) {
			final String problem = perform(world, new Action(world.clients.indexOf(client), Kind.UPDATE, null,
				null, "converge")); //$NON-NLS-1$
			if (problem != null) {
				return problem;
			}
		}
		final String check = checkAll(world);
		if (check != null) {
			return "after converging: " + check; //$NON-NLS-1$
		}
		final TestClient first = world.clients.get(0);
		final String duplicates = duplicateNames(first);
		if (duplicates != null) {
			return duplicates;
		}
		final String expected = ProjectInvariants.canonical(first.getInternalProject());
		for (final TestClient client : world.clients) {
			if (client.hasLocalChanges()) {
				return client + " still has local changes after converging"; //$NON-NLS-1$
			}
			final String actual = ProjectInvariants.canonical(client.getInternalProject());
			if (!expected.equals(actual)) {
				return "clients diverged: " + first + " and " + client + " differ\n" + diff(expected, actual); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			}
			final String saved = saved(client.getProjectSpace());
			if (!actual.equals(saved)) {
				return client + "'s saved project differs from its live project\n" + diff(actual, saved); //$NON-NLS-1$
			}
		}
		if (withCheckout) {
			final ESLocalProject fresh = world.remote.checkout("torture check", getSuperUsersession(), //$NON-NLS-1$
				new NullProgressMonitor());
			try {
				final String checkedOut = ProjectInvariants.canonical(
					ESLocalProjectImpl.class.cast(fresh).toInternalAPI().getProject());
				if (!expected.equals(checkedOut)) {
					return "a fresh checkout differs from the clients\n" + diff(expected, checkedOut); //$NON-NLS-1$
				}
			} finally {
				fresh.delete(new NullProgressMonitor());
			}
		}
		return null;
	}

	/** Loads what the client saved of its project into a separate resource set. */
	private static String saved(ProjectSpace projectSpace) throws IOException {
		final Resource live = projectSpace.getProject().eResource();
		final ResourceSet resourceSet = new ResourceSetImpl();
		resourceSet.setURIConverter(live.getResourceSet().getURIConverter());
		resourceSet.setResourceFactoryRegistry(live.getResourceSet().getResourceFactoryRegistry());
		final Resource copy = resourceSet.createResource(live.getURI());
		copy.load(ModelUtil.getResourceLoadOptions());
		final Project project = (Project) copy.getContents().get(0);
		return ProjectInvariants.canonical(project.getModelElements(), new ProjectInvariants.IdFunction() {
			public String idOf(EObject element) {
				return ((XMLResource) copy).getID(element);
			}
		});
	}

	/* ===== shrinking and reporting ===== */

	/**
	 * An application listener that misbehaves on the first change it sees during an update or sync: it
	 * changes the model, as an application's notifyChanged may, or throws.
	 */
	private static final class FaultyListener extends EContentAdapter {
		private final boolean throwing;
		private boolean done;

		FaultyListener(boolean throwing) {
			this.throwing = throwing;
		}

		@Override
		public void notifyChanged(Notification notification) {
			super.notifyChanged(notification);
			if (done || notification.isTouch() || !(notification.getNotifier() instanceof TestElement)) {
				return;
			}
			done = true;
			if (throwing) {
				throw new IllegalStateException("listener failed"); //$NON-NLS-1$
			}
			((TestElement) notification.getNotifier()).setDescription("set by a listener"); //$NON-NLS-1$
		}
	}

	private static final class Failure {
		final int step;
		final String message;

		Failure(int step, String message) {
			this.step = step;
			this.message = message;
		}

		String signature() {
			// the kind of failure, without ids, names, hashes and numbers that differ between replays
			return firstLine(message).replaceAll("[0-9a-f]{6,}|e\\d+|\\d+|'[^']*'|_[\\w-]+", "#"); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/** The steps up to and including the failing one; a failure after the last step keeps them all. */
	private static List<Action> prefix(List<Action> recorded, Failure failure) {
		return new ArrayList<Action>(recorded.subList(0, Math.min(failure.step + 1, recorded.size())));
	}

	/** Leaves out steps, larger groups first, as long as the run still fails the same way. */
	private List<Action> shrink(List<Action> failing, Failure failure, long millis) throws Exception {
		final long deadline = System.currentTimeMillis() + millis;
		final String signature = failure.signature();
		List<Action> current = new ArrayList<Action>(failing);
		for (int chunk = current.size() / 2; chunk >= 1 && System.currentTimeMillis() < deadline; chunk /= 2) {
			boolean removed = true;
			while (removed && System.currentTimeMillis() < deadline) {
				removed = false;
				for (int start = 0; start + chunk <= current.size()
					&& System.currentTimeMillis() < deadline; start += chunk) {
					final List<Action> candidate = new ArrayList<Action>(current.subList(0, start));
					candidate.addAll(current.subList(start + chunk, current.size()));
					final Failure again = run(null, 0, candidate, new ArrayList<Action>());
					if (again != null && signature.equals(again.signature())) {
						current = prefix(candidate, again);
						removed = true;
						break;
					}
				}
			}
		}
		return current;
	}

	private String report(int seed, List<Action> recorded, Failure failure, int reproduced,
		List<Action> shortest, Failure shortestFailure) throws IOException {
		final StringBuilder text = new StringBuilder();
		text.append("seed ").append(seed).append(" failed at step ").append(failure.step).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$
		text.append("replaying the run reproduced the failure ").append(reproduced).append(" of ") //$NON-NLS-1$ //$NON-NLS-2$
			.append(REPLAYS).append(" times\n"); //$NON-NLS-1$
		text.append(failure.message).append("\n\nshortest failing sequence (").append(shortest.size()) //$NON-NLS-1$
			.append(" steps):\n"); //$NON-NLS-1$
		for (final Action action : shortest) {
			text.append("  ").append(action).append('\n'); //$NON-NLS-1$
		}
		text.append("which fails with:\n").append(shortestFailure.message).append("\n\nfull run:\n"); //$NON-NLS-1$ //$NON-NLS-2$
		for (int i = 0; i <= failure.step && i < recorded.size(); i++) {
			text.append("  ").append(i).append(": ").append(recorded.get(i)).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$
		}
		final File directory = new File("target/torture"); //$NON-NLS-1$
		directory.mkdirs();
		final File file = new File(directory, "seed-" + seed + "-" + configuration() + ".txt"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		final Writer writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8);
		try {
			writer.write(text.toString());
		} finally {
			writer.close();
		}
		System.out.println("TORTURE " + text); //$NON-NLS-1$
		return "seed " + seed + ": " + firstLine(shortestFailure.message) + " (" + shortest.size() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			+ " steps, reproduced " + reproduced + "/" + REPLAYS + ", see " + file.getAbsolutePath() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
	}

	/** Names the test configuration, so that the reports of the module's test runs don't overwrite each other. */
	private static String configuration() {
		final StringBuilder name = new StringBuilder();
		if (ESWorkspaceProviderImpl.getInstance().getEditingDomain().getClass().getName().contains("Transactional")) { //$NON-NLS-1$
			name.append("ted-"); //$NON-NLS-1$
		}
		if (Boolean.getBoolean("emfstore.inMemoryChangePackage")) { //$NON-NLS-1$
			name.append("in-memory"); //$NON-NLS-1$
		} else if (Boolean.getBoolean("emfstore.server.fileBasedChangePackage")) { //$NON-NLS-1$
			name.append("server-file-based"); //$NON-NLS-1$
		} else {
			name.append("default"); //$NON-NLS-1$
		}
		return name.toString();
	}

	private static String diff(String expected, String actual) {
		final List<String> left = lines(expected);
		final List<String> right = lines(actual);
		final StringBuilder diff = new StringBuilder();
		int shown = 0;
		for (final String line : left) {
			if (!right.contains(line) && shown++ < 10) {
				diff.append("- ").append(line).append('\n'); //$NON-NLS-1$
			}
		}
		for (final String line : right) {
			if (!left.contains(line) && shown++ < 20) {
				diff.append("+ ").append(line).append('\n'); //$NON-NLS-1$
			}
		}
		return diff.toString();
	}

	private static List<String> lines(String text) {
		final List<String> lines = new ArrayList<String>();
		Collections.addAll(lines, text.split("\n")); //$NON-NLS-1$
		return lines;
	}

	private static String firstLine(String text) {
		final int end = text.indexOf('\n');
		return end < 0 ? text : text.substring(0, end);
	}

	private static String stackTrace(Throwable throwable) {
		final StringWriter text = new StringWriter();
		throwable.printStackTrace(new PrintWriter(text));
		final String[] lines = text.toString().split("\n"); //$NON-NLS-1$
		final StringBuilder shortened = new StringBuilder();
		for (int i = 0; i < lines.length && i < 25; i++) {
			shortened.append(lines[i]).append('\n');
		}
		return shortened.toString();
	}

	/* ===== users ===== */

	private void createUsers(int count) throws Exception {
		final AdminBrokerImpl broker = adminBroker();
		for (int i = 0; i < count; i++) {
			final String name = "torturer" + i; //$NON-NLS-1$
			final ACOrgUnitId id = broker.createUser(name);
			users.add(id);
			userNames.add(name);
			broker.changeUser(id, name, PASSWORD);
			sessions.add(getServer().login(name, PASSWORD));
		}
	}

	private void deleteUsers() throws Exception {
		final AdminBrokerImpl broker = adminBroker();
		for (final ACOrgUnitId user : users) {
			broker.deleteUser(user);
		}
		users.clear();
		userNames.clear();
		sessions.clear();
	}

	private AdminBrokerImpl adminBroker() throws Exception {
		final ESUsersessionImpl superSession = ESUsersessionImpl.class.cast(getSuperUsersession());
		return new AdminBrokerImpl(superSession.toInternalAPI().getServerInfo(),
			superSession.toInternalAPI().getSessionId());
	}
}
