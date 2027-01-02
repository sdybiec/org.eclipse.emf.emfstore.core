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

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.URIConverter;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.admin.AdminCli;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ServerCall;
import org.eclipse.emf.emfstore.internal.client.model.impl.AdminBrokerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.ProjectInvariants;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.admin.ServerCalls;
import org.eclipse.emf.emfstore.internal.server.exceptions.ConnectionException;
import org.eclipse.emf.emfstore.internal.server.exceptions.UnknownSessionException;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.After;
import org.junit.Test;

/**
 * Three clients edit one project on a real server with its files, and the server stops and starts again in the middle of
 * their calls: it crashes, which leaves its files as they were after any one of the call's writes, or it is stopped while
 * the call runs. The call then fails, or a later call of the same step. Afterwards
 * <ul>
 * <li>the server must start, and have every version it ever confirmed to a client, with the same content;</li>
 * <li>each client must be consistent, and go on without a new checkout;</li>
 * <li>all clients and a new checkout must have the same content, with no change lost that a client made or applied
 * twice;</li>
 * <li>and the server's own check of its files must find nothing.</li>
 * </ul>
 * A failing run is shortened by leaving out steps.
 * <p>
 * System properties, passed with {@code -Demfstore.restart.args="..."} to Maven: {@code emfstore.restart.seed}, the first
 * seed; {@code emfstore.restart.seeds}, how many; and {@code emfstore.restart.steps} in each run.
 */
public class ServerRestartRandomTest extends AbstractAdministrationTest {

	private static final String PREFIX = "emfstore.restart.";
	private static final int CLIENTS = 3;
	private static final int CHECKPOINT_EVERY = 12;
	private static final long SHORTEN_MILLIS = 120000;
	private static final long STOP_WAIT = 10000;
	/* how long the server's call waits for the stop that it runs into */
	private static final long STOP_HEAD_START = 100;

	/* instead of the number of a call: the first one that changes the server's files */
	private static final int FIRST_CHANGE = -1;

	private final List<ACOrgUnitId> users = new ArrayList<ACOrgUnitId>();
	private final List<ESUsersession> sessions = new ArrayList<ESUsersession>();
	private final Map<String, Integer> statistics = new TreeMap<String, Integer>();
	private Interruption interruption;
	private int runs;
	/* at how many writes the last crash could have been */
	private int crashPoints;
	/* the version that the project had after the last stop */
	private int newestAfterStop;

	/** What a step does. */
	private enum Kind {
		CREATE, RENAME, LINK, MOVE, DELETE, COMMIT, UPDATE, SYNC, CHECKOUT, SHARE, CONVERGE
	}

	/** How the server stops during a step. */
	private enum Stop {
		/** The process ends, and the files stay as they were after one of the writes. */
		CRASH,
		/** The server is told to stop, and waits for running changes. */
		GRACEFUL,
		/** The server is told to stop, and doesn't wait. */
		AT_ONCE
	}

	/**
	 * A step, with elements by their names. If it has a stop, that happens in one of its calls to the server, at one of
	 * the writes of this call. The server is back either before the call fails or after the step. The call is the one with
	 * this number in the step, or {@link #FIRST_CHANGE}.
	 */
	private record Step(int client, Kind kind, String element, String other, Stop stop, int call, int write,
		boolean back) {
		Step(int client, Kind kind, String element, String other) {
			this(client, kind, element, other, null, 0, 0, false);
		}

		@Override
		public String toString() {
			return "client " + client + ' ' + kind + (element == null ? "" : ' ' + element)
				+ (other == null ? "" : " -> " + other)
				+ (stop == null ? ""
					: " {" + stop + " in " + (call == FIRST_CHANGE ? "the first change" : "call " + call) + " at write " + write + (back ? ", back at once}" : "}"));
		}
	}

	/** Forgets the connection that stops the server. */
	@Override
	@After
	public void after() throws Exception {
		AtomicFileGroup.setStepListener(null);
		if (interruption != null) {
			interruption.startAgain();
		}
		super.after();
	}

	@Test
	public void restartsDuringCallsLoseNothing() throws Exception {
		final int first = Integer.getInteger(PREFIX + "seed", 1);
		final int seeds = Integer.getInteger(PREFIX + "seeds", 3);
		final int steps = Integer.getInteger(PREFIX + "steps", 60);
		setUpUsers();
		final List<String> failures = new ArrayList<String>();
		for (int seed = first; seed < first + seeds; seed++) {
			configure(seed);
			final List<Step> recorded = new ArrayList<Step>();
			final String problem = run(new Random(seed), steps, null, recorded);
			System.out.println("RESTARTS seed " + seed + (problem == null ? " passed" : " failed: " + problem));
			if (problem != null) {
				failures.add("seed " + seed + ": " + shorten(recorded, problem));
			}
		}
		System.out.println("RESTARTS " + statistics);
		if (!failures.isEmpty()) {
			fail(String.join("\n\n", failures));
		}
		assertTrue("no crash in " + statistics, statistics.containsKey(Stop.CRASH.name()));
	}

	@Test
	public void aCrashAtAnyWriteOfASyncLosesNothing() throws Exception {
		crashAtEveryWrite(Kind.SYNC);
	}

	@Test
	public void aCrashAtAnyWriteOfSharingAProjectLeavesTheOthersIntact() throws Exception {
		crashAtEveryWrite(Kind.SHARE);
	}

	private void crashAtEveryWrite(Kind kind) throws Exception {
		setUpUsers();
		configure(0);
		crashPoints = 1;
		final StringBuilder outcomes = new StringBuilder();
		for (int write = 0; write < crashPoints; write++) {
			final String problem = run(null, 0, List.of(
				new Step(0, Kind.CREATE, "e0", null),
				new Step(0, Kind.SYNC, null, null),
				new Step(1, Kind.SYNC, null, null),
				new Step(1, Kind.CREATE, "e1", "e0"),
				new Step(1, Kind.RENAME, "e0", "renamed"),
				new Step(2, Kind.CREATE, "e2", null),
				new Step(1, kind, null, null, Stop.CRASH, FIRST_CHANGE, write, write % 2 == 0)),
				new ArrayList<Step>());
			if (problem != null) {
				fail("write " + write + " of " + crashPoints + ": " + problem);
			}
			outcomes.append(newestAfterStop);
		}
		System.out.println("RESTARTS " + kind + " versions after a crash at each write: " + outcomes);
		// version 1 is from the first sync; the commit is not there, or completely from the write on that lists its files,
		// while they still have to be renamed
		assertTrue(outcomes.toString(), outcomes.toString().matches(kind == Kind.SHARE ? "1{10,}" : "1{5,}2{6,}"));
	}

	private void setUpUsers() throws Exception {
		restartWith(ServerConfiguration.AUTHENTICATION_POLICY, "model");
		final AdminBrokerImpl broker = broker();
		for (int i = 0; i < CLIENTS; i++) {
			final String name = "restarter" + i;
			final ACOrgUnitId id = broker.createUser(name);
			broker.changeUser(id, name, PASSWORD);
			users.add(id);
			sessions.add(server.login(name, PASSWORD));
		}
		interruption = new Interruption(connection());
		ESWorkspaceProviderImpl.getInstance().setConnectionManager(interruption.connection());
	}

	/* a new server would compress nothing and keep each state */
	private void configure(int seed) throws Exception {
		restartWith(Map.of(ServerConfiguration.STORAGE_COMPRESSION, seed % 2 == 0 ? "1" : "0",
			ServerConfiguration.PROJECTSTATE_VERSION_PERSISTENCE,
			ServerConfiguration.PROJECTSTATE_VERSION_PERSISTENCE_EVERYXVERSIONS,
			ServerConfiguration.PROJECTSTATE_VERSION_PERSISTENCE_EVERYXVERSIONS_X, seed % 4 < 2 ? "4" : "1"));
	}

	private AdminBrokerImpl broker() throws ESException {
		final ESUsersessionImpl session = (ESUsersessionImpl) admin;
		return new AdminBrokerImpl(session.toInternalAPI().getServerInfo(), session.toInternalAPI().getSessionId());
	}

	private String shorten(List<Step> failing, String problem) {
		final long deadline = System.currentTimeMillis() + SHORTEN_MILLIS;
		List<Step> current = failing;
		String message = problem;
		for (int chunk = current.size() / 2; chunk > 0; chunk /= 2) {
			for (int start = 0; start + chunk <= current.size() && System.currentTimeMillis() < deadline;) {
				final List<Step> candidate = new ArrayList<Step>(current.subList(0, start));
				candidate.addAll(current.subList(start + chunk, current.size()));
				final List<Step> recorded = new ArrayList<Step>();
				final String again = run(null, 0, candidate, recorded);
				if (again != null && kindOf(again).equals(kindOf(problem))) {
					current = recorded;
					message = again;
				} else {
					start += chunk;
				}
			}
		}
		final StringBuilder text = new StringBuilder(message);
		for (final Step step : current) {
			text.append("\n  ").append(step);
		}
		return text.toString();
	}

	private static String kindOf(String problem) {
		final int end = problem.indexOf(':');
		return end < 0 ? problem : problem.substring(0, end);
	}

	private void count(String what) {
		statistics.merge(what, 1, Integer::sum);
	}

	/* ===== a run ===== */

	/** The clients of a run, and what the server confirmed to them. */
	private final class World {
		final List<TestClient> clients = new ArrayList<TestClient>();
		final ESRemoteProject remote;
		final ProjectId projectId;
		/** The content of each version that a client had, by its number. */
		final Map<Integer, String> versions = new TreeMap<Integer, String>();
		/** Where each element ever was: its own name and those of the elements around it. */
		final Map<String, Set<String>> places = new TreeMap<String, Set<String>>();
		/** The elements that somebody deleted, with their contents. */
		final Set<String> deleted = new HashSet<String>();
		int confirmed;
		int names;

		World() throws ESException, IOException {
			final ESLocalProject origin = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("run " + runs);
			remote = origin.shareProject(admin, new NullProgressMonitor());
			projectId = projectId(origin);
			origin.delete(new NullProgressMonitor());
			for (int i = 0; i < CLIENTS; i++) {
				broker().addParticipant(projectId, users.get(i), Roles.writer());
				clients.add(new TestClient("client " + i, sessions.get(i),
					remote.checkout("run " + runs + " of " + i, sessions.get(i), new NullProgressMonitor())));
			}
			runs++;
		}

		void dispose() throws ESException, IOException {
			for (final TestClient client : clients) {
				client.getProject().delete(new NullProgressMonitor());
			}
			remote.delete(admin, new NullProgressMonitor());
		}

		/** Remembers what the client has if the server has the same. */
		String confirm(TestClient client) {
			final int version = client.getProject().getBaseVersion().getIdentifier();
			confirmed = Math.max(confirmed, version);
			if (client.hasLocalChanges()) {
				return null;
			}
			final String content = ProjectInvariants.canonical(client.getInternalProject());
			final String before = versions.putIfAbsent(version, content);
			return before == null || before.equals(content) ? null
				: "version differs between clients: " + version + " of " + client + "\n" + before + "\n" + content;
		}

		void recordPlaces() {
			for (final TestClient client : clients) {
				for (final TestElement element : elements(client).values()) {
					final Set<String> around = places.computeIfAbsent(element.getName(), name -> new HashSet<String>());
					for (EObject place = element; place instanceof TestElement; place = place.eContainer()) {
						around.add(((TestElement) place).getName());
					}
				}
			}
		}

		/** An element that is gone although nobody deleted it or anything it was in. */
		String lost(TestClient client) {
			final Set<String> there = elements(client).keySet();
			for (final Map.Entry<String, Set<String>> element : places.entrySet()) {
				if (!there.contains(element.getKey()) && Collections.disjoint(element.getValue(), deleted)) {
					return element.getKey();
				}
			}
			return null;
		}

		/** The newest version in the server's memory, which it read from its files if it was started again. */
		int newest() {
			for (final ProjectHistory project : EMFStoreController.getInstance().getServerSpace().getProjects()) {
				if (project.getProjectId().equals(projectId)) {
					return project.getVersions().size() - 1;
				}
			}
			return -1;
		}
	}

	/** Runs random steps, or the given ones, and returns the first problem. */
	private String run(Random random, int steps, List<Step> script, List<Step> recorded) {
		World world = null;
		// BEGIN SUPRESS CATCH EXCEPTION
		try {
			world = new World();
			final int count = script == null ? steps : script.size();
			for (int i = 0; i < count; i++) {
				final Step step = script != null ? script.get(i)
					: (i + 1) % CHECKPOINT_EVERY == 0 ? new Step(0, Kind.CONVERGE, null, null) : generate(random, world);
				recorded.add(step);
				final String problem = step.kind == Kind.CONVERGE ? converge(world, false) : perform(world, step);
				if (problem != null) {
					return problem;
				}
			}
			return converge(world, true);
		} catch (final Exception | AssertionError ex) {
			return "threw " + trace(ex);
		} finally {
			try {
				interruption.startAgain();
				if (world != null) {
					world.dispose();
				}
			} catch (final Exception ex) {
				// a broken client may not delete cleanly; the next run uses new ones
				System.out.println("RESTARTS could not clean up: " + ex);
			}
		}
		// END SUPRESS CATCH EXCEPTION
	}

	private static String trace(Throwable problem) {
		final StringWriter trace = new StringWriter();
		problem.printStackTrace(new PrintWriter(trace));
		return trace.toString().substring(0, Math.min(4000, trace.toString().length()));
	}

	private static Step generate(Random random, World world) {
		final int client = random.nextInt(CLIENTS);
		final List<String> names = new ArrayList<String>(elements(world.clients.get(client)).keySet());
		final int roll = random.nextInt(100);
		if (roll < 20 || names.size() < 3) {
			return new Step(client, Kind.CREATE, "e" + world.names++,
				names.isEmpty() || random.nextBoolean() ? null : pick(random, names));
		} else if (roll < 35) {
			return new Step(client, Kind.RENAME, pick(random, names), "v" + random.nextInt(1000));
		} else if (roll < 42) {
			return new Step(client, Kind.LINK, pick(random, names), pick(random, names));
		} else if (roll < 48) {
			return new Step(client, Kind.MOVE, pick(random, names), pick(random, names));
		} else if (roll < 52) {
			return new Step(client, Kind.DELETE, pick(random, names), null);
		}
		final Kind kind = roll < 65 ? Kind.COMMIT : roll < 74 ? Kind.UPDATE : roll < 92 ? Kind.SYNC
			: roll < 96 ? Kind.CHECKOUT : Kind.SHARE;
		if (random.nextInt(10) < 3) {
			return new Step(client, kind, null, null);
		}
		final Stop stop = random.nextInt(3) > 0 ? Stop.CRASH : random.nextBoolean() ? Stop.GRACEFUL : Stop.AT_ONCE;
		return new Step(client, kind, null, null, stop, 
			random.nextBoolean() ? FIRST_CHANGE : random.nextInt(6), random.nextInt(30), random.nextBoolean());
	}

	private static String pick(Random random, List<String> names) {
		return names.get(random.nextInt(names.size()));
	}

	/* ===== steps ===== */

	private String perform(World world, final Step step) throws Exception {
		final TestClient client = world.clients.get(step.client);
		if (step.kind.ordinal() < Kind.COMMIT.ordinal()) {
			final Set<String> gone = new HashSet<String>(elements(client).keySet());
			RunESCommand.run(new Callable<Void>() {
				public Void call() {
					change(client, step);
					return null;
				}
			});
			gone.removeAll(elements(client).keySet());
			world.deleted.addAll(gone);
			world.recordPlaces();
			return check(world, step);
		}
		interruption.arm(step);
		String problem = null;
		boolean done = false;
		try {
			switch (step.kind) {
			case COMMIT:
				client.commit();
				break;
			case UPDATE:
				client.update(ConflictPolicy.MINE_WINS);
				break;
			case SYNC:
				client.sync(ConflictPolicy.MINE_WINS);
				break;
			case CHECKOUT:
				world.remote.checkout("another", client.getSession(), new NullProgressMonitor())
					.delete(new NullProgressMonitor());
				break;
			default:
				shareAndDelete();
				break;
			}
			done = true;
		} catch (final ESUpdateRequiredException ex) {
			// another client committed first
			done = true;
		} catch (final ESException ex) {
			if (!interruption.fired()) {
				problem = "failed without a restart: " + step + ": " + trace(ex);
			}
		} finally {
			interruption.startAgain();
		}
		if (interruption.fired()) {
			count(step.stop.name());
			count(step.kind + (done ? " went on" : " failed"));
			newestAfterStop = world.newest();
			// before another commit can hide what is missing
			problem = checkFiles();
			problem = problem == null ? baseWithLocalChanges(client, step) : problem + " after " + step;
		}
		world.recordPlaces();
		if (problem == null && done) {
			problem = world.confirm(client);
		}
		return problem == null ? check(world, step) : problem;
	}

	/* another project, whose files are all written or removed */
	private void shareAndDelete() throws ESException {
		final ESLocalProject project = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("short-lived");
		try {
			RunESCommand.run(new Callable<Void>() {
				public Void call() {
					project.getModelElements().add(element("only"));
					return null;
				}
			});
			project.shareProject(admin, new NullProgressMonitor()).delete(admin, new NullProgressMonitor());
		} finally {
			try {
				project.delete(new NullProgressMonitor());
			} catch (final IOException ex) {
				throw new UncheckedIOException(ex);
			}
		}
	}

	private static TestElement element(String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(name);
		return element;
	}

	private static void change(TestClient client, Step step) {
		final Map<String, TestElement> elements = elements(client);
		final TestElement element = elements.get(step.element);
		final TestElement other = step.other == null ? null : elements.get(step.other);
		if (step.kind == Kind.CREATE) {
			if (other == null) {
				client.getProject().getModelElements().add(element(step.element));
			} else {
				other.getContainedElements().add(element(step.element));
			}
			return;
		}
		if (element == null || other == null && (step.kind == Kind.LINK || step.kind == Kind.MOVE)) {
			// deleted, here or by another client
			return;
		}
		switch (step.kind) {
		case RENAME:
			element.setDescription(step.other);
			break;
		case LINK:
			element.getReferences().add(other);
			break;
		case MOVE:
			if (!EcoreUtil.isAncestor(element, other)) {
				other.getContainedElements().add(element);
			}
			break;
		default:
			client.getInternalProject().deleteModelElement(element);
			break;
		}
	}

	private static Map<String, TestElement> elements(TestClient client) {
		final Map<String, TestElement> elements = new TreeMap<String, TestElement>();
		for (final EObject element : client.getInternalProject().getAllModelElements()) {
			if (element instanceof TestElement) {
				elements.put(((TestElement) element).getName(), (TestElement) element);
			}
		}
		return elements;
	}

	/* ===== checks ===== */

	private static String check(World world, Step step) {
		for (final TestClient client : world.clients) {
			final List<String> violations = ProjectInvariants.check(client.getProjectSpace(), true);
			if (!violations.isEmpty()) {
				return "inconsistent: " + client + " after " + step + ": " + violations;
			}
			if (client.getInternalProject().getAllModelElements().size() != elements(client).size()) {
				return "an element exists twice: " + client + " after " + step;
			}
		}
		final int newest = world.newest();
		return newest < world.confirmed
			? "a confirmed version is lost: the server has " + newest + " and confirmed " + world.confirmed + ", after " + step
			: null;
	}

	/** Compares the client's project with its base version on the server and the changes it has not committed. */
	private String baseWithLocalChanges(TestClient client, Step step) throws ESException {
		final ProjectSpace projectSpace = client.getProjectSpace();
		// logs in again if the server doesn't know the client's session any more
		final Project expected = new ServerCall<Project>(projectSpace) {
			@Override
			protected Project run() throws ESException {
				return getConnectionManager().getProject(getSessionId(), projectSpace.getProjectId(),
					ModelUtil.clone(projectSpace.getBaseVersion()));
			}
		}.execute();
		final ESCloseableIterable<AbstractOperation> operations = projectSpace.getLocalChangePackage().operations();
		try {
			for (final AbstractOperation operation : operations.iterable()) {
				// a copy: an in-memory change package keeps its operations in the editing domain's resources
				ModelUtil.clone(operation).apply(expected);
			}
		} finally {
			operations.close();
		}
		final String content = ProjectInvariants.canonical(client.getInternalProject());
		return ProjectInvariants.canonical(expected).equals(content) ? null
			: "a client isn't its base version with its changes: " + client + " after " + step + "\n"
				+ ProjectInvariants.canonical(expected) + "\n" + content;
	}

	/** Has every client sync, twice so that each gets the others' changes, and compares them and the server's files. */
	private String converge(World world, boolean withServer) throws Exception {
		for (int i = 0; i < 3 * CLIENTS; i++) {
			final String problem = perform(world,
				new Step(i % CLIENTS, i < 2 * CLIENTS ? Kind.SYNC : Kind.UPDATE, null, null));
			if (problem != null) {
				return problem;
			}
		}
		final String expected = ProjectInvariants.canonical(world.clients.get(0).getInternalProject());
		if (world.lost(world.clients.get(0)) != null) {
			return "an element is lost that nobody deleted: " + world.lost(world.clients.get(0)) + " in " + expected;
		}
		for (final TestClient client : world.clients) {
			if (client.hasLocalChanges()) {
				return "local changes are left: " + client;
			}
			if (!expected.equals(ProjectInvariants.canonical(client.getInternalProject()))) {
				return "clients differ: " + expected + "\n" + ProjectInvariants.canonical(client.getInternalProject());
			}
		}
		if (!withServer) {
			return null;
		}
		// from its files, not from what it has in memory
		ServerUtil.stopServer();
		ESServer.FACTORY.createAndStartLocalServer();
		for (final Map.Entry<Integer, String> version : world.versions.entrySet()) {
			final ESLocalProject checkout = world.remote.checkout("version " + version.getKey(), admin,
				ESVersionSpec.FACTORY.createPRIMARY(version.getKey()), new NullProgressMonitor());
			final String content = ProjectInvariants
				.canonical(new TestClient("checkout", admin, checkout).getInternalProject());
			checkout.delete(new NullProgressMonitor());
			if (!version.getValue().equals(content)) {
				return "a version has changed: " + version.getKey() + "\n" + version.getValue() + "\n" + content;
			}
		}
		return checkFiles();
	}

	/** Runs the server's own check of its files. */
	private String checkFiles() {
		return run("check", "--home", home().getPath()) == AdminCli.OK ? null
			: "the server's files are damaged: " + output + errors;
	}

	/* ===== the server's stops ===== */

	/** The clients' connection, which stops the server during one call and fails the calls while it is down. */
	private final class Interruption implements InvocationHandler {
		private final ConnectionManager delegate;
		private final List<Map<String, byte[]>> states = new ArrayList<Map<String, byte[]>>();
		private Step step;
		private int calls;
		private boolean fired;
		private boolean down;
		private Thread stopping;

		Interruption(ConnectionManager delegate) {
			this.delegate = delegate;
		}

		ConnectionManager connection() {
			return (ConnectionManager) Proxy.newProxyInstance(ConnectionManager.class.getClassLoader(),
				new Class<?>[] { ConnectionManager.class }, this);
		}

		synchronized void arm(Step next) {
			step = next.stop == null ? null : next;
			calls = 0;
			fired = false;
		}

		synchronized boolean fired() {
			return fired;
		}

		/** Starts the server if it is down. */
		synchronized void startAgain() throws Exception {
			step = null;
			if (down) {
				ESServer.FACTORY.createAndStartLocalServer();
				down = false;
			}
		}

		public Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
			if (method.getExceptionTypes().length == 0) {
				return call(method, arguments);
			}
			synchronized (this) {
				if (down) {
					throw new ConnectionException("the server is down, in " + method.getName());
				}
				if (step == null || !isMeant(method.getName())) {
					return call(method, arguments);
				}
				final Step current = step;
				step = null;
				fired = true;
				return current.stop == Stop.CRASH ? crash(current, method, arguments) : stop(current, method, arguments);
			}
		}

		private boolean isMeant(String method) {
			return step.call == FIRST_CHANGE
				? method.startsWith("createVersion") || method.equals("createProject") || method.equals("deleteProject")
				: calls++ == step.call;
		}

		private Object call(Method method, Object[] arguments) throws Throwable {
			try {
				return method.invoke(delegate, arguments);
			} catch (final InvocationTargetException ex) {
				throw ex.getCause();
			}
		}

		/* the client never hears from the server, whose files are as after one of the writes */
		private Object crash(Step current, Method method, Object[] arguments) throws Throwable {
			states.clear();
			final Runnable uninstall = watchWrites(this::keepState);
			try {
				keepState();
				call(method, arguments);
			} catch (final UnknownSessionException ex) {
				if (current.call == FIRST_CHANGE) {
					// the server was started again since this client logged in: the next try is the one
					step = current;
					fired = false;
					throw ex;
				}
			} catch (final ESException ex) {
				// whatever the server answered, the client doesn't get it
			} finally {
				uninstall.run();
			}
			keepState();
			crashPoints = states.size();
			ServerUtil.stopServer();
			restore(states.get(current.write % states.size()));
			count("crash points of " + method.getName() + ": " + states.size());
			comeBack(current);
			throw new ConnectionException("the server crashed in " + method.getName());
		}

		/* the call goes on while the server stops; what the client hears is up to the server */
		private Object stop(Step current, Method method, Object[] arguments) throws Throwable {
			final int[] writes = new int[1];
			stopping = null;
			final Runnable uninstall = watchWrites(() -> {
				if (stopping == null && writes[0]++ >= current.write % 12) {
					startStopping(current.stop);
				}
			});
			String answer = "no answer";
			try {
				final Object result = call(method, arguments);
				answer = "answer";
				return result;
			} finally {
				count(current.stop + (stopping == null ? " after the call" : " during the call, " + answer));
				if (stopping == null) {
					startStopping(current.stop);
				}
				stopping.join();
				// in a process of its own, the server's threads end with it
				ServerCalls.getInstance().awaitQuiet(STOP_WAIT);
				uninstall.run();
				comeBack(current);
			}
		}

		private void startStopping(Stop how) {
			stopping = new Thread(() -> {
				if (how == Stop.GRACEFUL) {
					EMFStoreController.getInstance().stopGracefully(STOP_WAIT);
				}
				ServerUtil.stopServer();
			}, "stop the server");
			stopping.start();
			try {
				stopping.join(STOP_HEAD_START);
			} catch (final InterruptedException ex) {
				// the server interrupts its threads when it stops
				Thread.currentThread().interrupt();
			}
		}

		private void comeBack(Step current) throws Exception {
			down = true;
			if (current.back) {
				startAgain();
			}
		}

		private void keepState() {
			try {
				final Map<String, byte[]> state = new TreeMap<String, byte[]>();
				for (final File file : home().listFiles()) {
					if (isStorage(file)) {
						read(file, "", state);
					}
				}
				if (states.isEmpty() || !same(states.get(states.size() - 1), state)) {
					states.add(state);
				}
			} catch (final IOException ex) {
				throw new UncheckedIOException(ex);
			}
		}

		private void restore(Map<String, byte[]> state) throws IOException {
			for (final File file : home().listFiles()) {
				if (isStorage(file)) {
					org.apache.commons.io.FileUtils.forceDelete(file);
				}
			}
			for (final Map.Entry<String, byte[]> file : state.entrySet()) {
				final File target = new File(home(), file.getKey());
				if (file.getValue() == null) {
					target.mkdirs();
				} else {
					target.getParentFile().mkdirs();
					Files.write(target.toPath(), file.getValue());
				}
			}
		}
	}

	private static boolean isStorage(File file) {
		return file.getName().startsWith("project-") || file.getName().startsWith("storage.uss")
			|| "trash".equals(file.getName());
	}

	/* a folder has no content */
	private static void read(File file, String prefix, Map<String, byte[]> state) throws IOException {
		final String path = prefix + file.getName();
		final File[] children = file.listFiles();
		if (children == null) {
			state.put(path, Files.readAllBytes(file.toPath()));
			return;
		}
		state.put(path, null);
		for (final File child : children) {
			read(child, path + '/', state);
		}
	}

	private static boolean same(Map<String, byte[]> one, Map<String, byte[]> other) {
		return one.keySet().equals(other.keySet())
			&& one.entrySet().stream().allMatch(file -> Arrays.equals(file.getValue(), other.get(file.getKey())));
	}

	/** Runs an action after each write of the server, and when it opens a file, whose old content is then gone. */
	private static Runnable watchWrites(Runnable action) {
		final ResourceSet resourceSet = EMFStoreController.getInstance().getServerSpace().eResource().getResourceSet();
		final URIConverter converter = resourceSet.getURIConverter();
		resourceSet.setURIConverter((URIConverter) Proxy.newProxyInstance(URIConverter.class.getClassLoader(),
			new Class<?>[] { URIConverter.class }, (proxy, method, arguments) -> {
				final Object result;
				try {
					result = method.invoke(converter, arguments);
				} catch (final InvocationTargetException ex) {
					throw ex.getCause();
				}
				if (!(result instanceof OutputStream)) {
					return result;
				}
				action.run();
				return new FilterOutputStream((OutputStream) result) {
					@Override
					public void write(byte[] bytes, int offset, int length) throws IOException {
						out.write(bytes, offset, length);
					}

					@Override
					public void close() throws IOException {
						super.close();
						action.run();
					}
				};
			}));
		AtomicFileGroup.setStepListener(action);
		return () -> {
			AtomicFileGroup.setStepListener(null);
			resourceSet.setURIConverter(converter);
		};
	}
}
