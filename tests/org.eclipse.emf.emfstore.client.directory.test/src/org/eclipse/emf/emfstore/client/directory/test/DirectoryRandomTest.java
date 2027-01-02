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
package org.eclipse.emf.emfstore.client.directory.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.edit.command.ChangeCommand;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.directory.Directory;
import org.eclipse.emf.emfstore.client.directory.DirectoryException;
import org.eclipse.emf.emfstore.client.directory.Element;
import org.eclipse.emf.emfstore.client.directory.Node;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectories;
import org.eclipse.emf.emfstore.client.directory.ProjectDirectory;
import org.eclipse.emf.emfstore.client.test.common.cases.ESTestWithSharedProject;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.AdminBrokerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.ProjectInvariants;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESUpdateRequiredException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Three clients make random changes to one folder tree through {@link ProjectDirectories}: they create, file, rename,
 * move and delete entries, with few names so that they clash, and undo, commit, update, sync and revert. Every so often
 * all sync; then they must have the same tree, and it must keep the tree's rules. A failing run is shortened by leaving
 * out steps.
 * <p>
 * System properties, passed with {@code -Demfstore.folders.args="..."} to Maven: {@code emfstore.folders.seed}, the first
 * seed; {@code emfstore.folders.seeds}, how many; and {@code emfstore.folders.steps} in each run.
 */
public class DirectoryRandomTest extends ESTestWithSharedProject {

	private static final String PREFIX = "emfstore.folders."; //$NON-NLS-1$
	private static final String PASSWORD = "secret"; //$NON-NLS-1$
	private static final String ROOT = "root"; //$NON-NLS-1$
	private static final String[] NAMES = { "a", "b", "c", "a (2)" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
	private static final int CLIENTS = 3;
	private static final int CHECKPOINT_EVERY = 15;
	private static final long SHORTEN_MILLIS = 60000;

	private final List<ACOrgUnitId> users = new ArrayList<ACOrgUnitId>();
	private final List<ESUsersession> sessions = new ArrayList<ESUsersession>();
	private int runs;

	/** What a step does. */
	private enum Kind {
		MKDIR, FILE, RENAME, MOVE, DELETE, EDIT, LINK, UNDO, REDO, COMMIT, UPDATE, SYNC, REVERT, CONVERGE
	}

	/** A step. Entries are named by a label given at creation, since their ids differ between replays. */
	private static final class Step {
		final int client;
		final Kind kind;
		final String node;
		final String target;
		final String name;
		final boolean undoable;

		Step(int client, Kind kind, String node, String target, String name, boolean undoable) {
			this.client = client;
			this.kind = kind;
			this.node = node;
			this.target = target;
			this.name = name;
			this.undoable = undoable;
		}

		@Override
		public String toString() {
			return "client " + client + ' ' + kind + ' ' + node + " -> " + target + " \"" + name + '"' //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				+ (undoable ? " (undoable)" : ""); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/** Starts the test server. */
	@BeforeClass
	public static void beforeClass() {
		startEMFStore();
	}

	/** Stops the test server. */
	@AfterClass
	public static void afterClass() {
		stopEMFStore();
	}

	@Test
	public void randomChangesKeepTheTreesRules() throws Exception {
		final int first = Integer.getInteger(PREFIX + "seed", 1); //$NON-NLS-1$
		final int seeds = Integer.getInteger(PREFIX + "seeds", 6); //$NON-NLS-1$
		final int steps = Integer.getInteger(PREFIX + "steps", 60); //$NON-NLS-1$
		final List<String> failures = new ArrayList<String>();
		createUsers();
		try {
			for (int seed = first; seed < first + seeds; seed++) {
				final List<Step> recorded = new ArrayList<Step>();
				// every fourth project starts without a root, so that several clients may create one
				final boolean withRoot = seed % 4 != 0;
				final String problem = run(new Random(seed), steps, null, recorded, withRoot);
				System.out.println("FOLDERS seed " + seed + (problem == null ? " passed" : " failed: " + problem)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				if (problem != null) {
					failures.add("seed " + seed + (withRoot ? "" : ", without a root") + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
						+ shorten(recorded, problem, withRoot));
				}
			}
		} finally {
			deleteUsers();
		}
		if (!failures.isEmpty()) {
			fail(String.join("\n\n", failures)); //$NON-NLS-1$
		}
	}

	private String shorten(List<Step> failing, String problem, boolean withRoot) {
		final long deadline = System.currentTimeMillis() + SHORTEN_MILLIS;
		List<Step> current = failing;
		String message = problem;
		for (int chunk = current.size() / 2; chunk > 0; chunk /= 2) {
			for (int start = 0; start + chunk <= current.size() && System.currentTimeMillis() < deadline;) {
				final List<Step> candidate = new ArrayList<Step>(current.subList(0, start));
				candidate.addAll(current.subList(start + chunk, current.size()));
				final List<Step> recorded = new ArrayList<Step>();
				final String again = run(null, 0, candidate, recorded, withRoot);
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
			text.append("\n  ").append(step); //$NON-NLS-1$
		}
		return text.toString();
	}

	private static String kindOf(String problem) {
		final int end = problem.indexOf(':');
		return end < 0 ? problem : problem.substring(0, end);
	}

	/* ===== a run ===== */

	/** The clients of a run, and what its steps did. */
	private final class World {
		final List<TestClient> clients = new ArrayList<TestClient>();
		final ESRemoteProject remote;
		/** The id of each entry by its label. */
		final Map<String, ModelElementId> ids = new HashMap<String, ModelElementId>();
		/** The documents that exist or existed, with the ids of every entry each was ever in. */
		final Map<String, Set<String>> placesOfDocuments = new TreeMap<String, Set<String>>();
		/** The ids of entries somebody deleted, or whose creation somebody took back. */
		final Set<String> deleted = new HashSet<String>();
		int labels;

		World(boolean withRoot) throws ESException, IOException {
			commandStack().flush();
			final ESLocalProject origin = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("folders " + runs); //$NON-NLS-1$
			if (withRoot) {
				ProjectDirectories.ensureRoot(origin);
			}
			remote = origin.shareProject(getUsersession(), new NullProgressMonitor());
			final ProjectId projectId = ESLocalProjectImpl.class.cast(origin).toInternalAPI().getProjectId();
			origin.delete(new NullProgressMonitor());
			for (int i = 0; i < CLIENTS; i++) {
				adminBroker().addParticipant(projectId, users.get(i), Roles.writer());
				clients.add(new TestClient("client " + i, sessions.get(i), //$NON-NLS-1$
					remote.checkout("folders " + runs + " of " + i, sessions.get(i), new NullProgressMonitor()))); //$NON-NLS-1$ //$NON-NLS-2$
			}
			runs++;
		}

		void dispose() throws ESException, IOException {
			commandStack().flush();
			for (final TestClient client : clients) {
				client.getProject().delete(new NullProgressMonitor());
			}
			remote.delete(getUsersession(), new NullProgressMonitor());
		}

		Node find(TestClient client, String label) {
			if (ROOT.equals(label)) {
				return ProjectDirectories.ensureRoot(client.getProject());
			}
			final EObject found = ids.containsKey(label) ? client.find(ids.get(label)) : null;
			return found instanceof Node ? (Node) found : null;
		}
	}

	/** Runs random steps, or the given ones, and returns the first problem. */
	private String run(Random random, int steps, List<Step> script, List<Step> recorded, boolean withRoot) {
		World world = null;
		try {
			world = new World(withRoot);
			final int count = script == null ? steps : script.size();
			for (int i = 0; i < count; i++) {
				final Step step = script != null ? script.get(i)
					: (i + 1) % CHECKPOINT_EVERY == 0 ? new Step(0, Kind.CONVERGE, null, null, null, false)
						: generate(random, world);
				recorded.add(step);
				final String problem = step.kind == Kind.CONVERGE ? converge(world) : perform(world, step);
				if (problem != null) {
					return problem;
				}
			}
			return converge(world);
			// BEGIN SUPRESS CATCH EXCEPTION
		} catch (final Exception | AssertionError ex) {
			// END SUPRESS CATCH EXCEPTION
			final StringWriter trace = new StringWriter();
			ex.printStackTrace(new PrintWriter(trace));
			final String text = trace.toString();
			return "threw " + text.substring(0, Math.min(2500, text.length())); //$NON-NLS-1$
		} finally {
			if (world != null) {
				try {
					world.dispose();
				} catch (final ESException | IOException | RuntimeException ex) {
					// a broken client may not delete cleanly; the next run uses new ones
					System.out.println("FOLDERS could not clean up: " + ex); //$NON-NLS-1$
				}
			}
		}
	}

	private static Step generate(Random random, World world) {
		final int client = random.nextInt(CLIENTS);
		final List<String> directories = new ArrayList<String>();
		final List<String> documents = new ArrayList<String>();
		directories.add(ROOT);
		for (final String label : new TreeSet<String>(world.ids.keySet())) {
			final EObject node = world.clients.get(client).find(world.ids.get(label));
			if (node instanceof Directory) {
				directories.add(label);
			} else if (node != null) {
				documents.add(label);
			}
		}
		final List<String> entries = new ArrayList<String>(directories.subList(1, directories.size()));
		entries.addAll(documents);
		final String directory = pick(random, directories);
		final String name = pick(random, Arrays.asList(NAMES));
		final boolean undoable = random.nextBoolean();
		final int roll = random.nextInt(100);
		if (roll < 15 || entries.size() < 3) {
			return new Step(client, Kind.MKDIR, "n" + world.labels++, directory, name, undoable); //$NON-NLS-1$
		} else if (roll < 30) {
			return new Step(client, Kind.FILE, "n" + world.labels++, directory, name, undoable); //$NON-NLS-1$
		} else if (roll < 39) {
			return new Step(client, Kind.RENAME, pick(random, entries), null, name, undoable);
		} else if (roll < 57) {
			return new Step(client, Kind.MOVE, pick(random, entries), directory, random.nextBoolean() ? name : null,
				undoable);
		} else if (roll < 63) {
			return new Step(client, Kind.DELETE, pick(random, entries), null, null, undoable);
		} else if (roll < 68 && !documents.isEmpty()) {
			return new Step(client, Kind.EDIT, pick(random, documents), null, "v" + random.nextInt(100), undoable); //$NON-NLS-1$
		} else if (roll < 73 && !documents.isEmpty()) {
			return new Step(client, Kind.LINK, pick(random, documents), pick(random, documents), null, undoable);
		} else if (roll < 79) {
			return new Step(client, Kind.UNDO, null, null, null, false);
		} else if (roll < 81) {
			return new Step(client, Kind.REDO, null, null, null, false);
		} else if (roll < 88) {
			return new Step(client, Kind.COMMIT, null, null, null, false);
		} else if (roll < 93) {
			return new Step(client, Kind.UPDATE, null, null, null, false);
		} else if (roll < 99) {
			return new Step(client, Kind.SYNC, null, null, null, false);
		}
		return new Step(client, Kind.REVERT, null, null, null, false);
	}

	private static String pick(Random random, List<String> labels) {
		return labels.get(random.nextInt(labels.size()));
	}

	/* ===== steps ===== */

	private String perform(final World world, final Step step) throws ESException {
		final TestClient client = world.clients.get(step.client);
		// undo and redo work on the command stack all clients of this process share
		final boolean local = step.kind.ordinal() < Kind.COMMIT.ordinal() || step.kind == Kind.REVERT;
		final List<Set<String>> before = new ArrayList<Set<String>>();
		for (final TestClient each : world.clients) {
			before.add(nodeIds(each));
			recordPlaces(world, each);
		}
		switch (step.kind) {
		case UNDO:
			if (commandStack().canUndo()) {
				commandStack().undo();
			}
			break;
		case REDO:
			if (commandStack().canRedo()) {
				commandStack().redo();
			}
			break;
		case COMMIT:
			try {
				client.commit();
			} catch (final ESUpdateRequiredException ex) {
				// another client committed first
			}
			break;
		case UPDATE:
			client.update(ConflictPolicy.MINE_WINS);
			if (ProjectDirectories.renameUncommitted(client.getProject()) != 0) {
				return "an update left a name clash of an entry placed locally: " + tree(client); //$NON-NLS-1$
			}
			break;
		case SYNC:
			client.sync(ConflictPolicy.MINE_WINS);
			break;
		case REVERT:
			client.getProject().revert();
			break;
		default:
			if (step.undoable) {
				commandStack().execute(new ChangeCommand(client.getInternalProject()) {
					@Override
					protected void doExecute() {
						change(world, client, step);
					}
				});
			} else {
				RunESCommand.run(new Callable<Void>() {
					public Void call() {
						change(world, client, step);
						return null;
					}
				});
			}
			break;
		}
		for (int i = 0; i < world.clients.size(); i++) {
			final TestClient each = world.clients.get(i);
			if (local) {
				before.get(i).removeAll(nodeIds(each));
				world.deleted.addAll(before.get(i));
			}
			recordPlaces(world, each);
			final List<String> violations = ProjectInvariants.check(each.getProjectSpace(), true);
			if (!violations.isEmpty()) {
				return "inconsistent: " + each + " after " + step + ": " + violations; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			}
		}
		return null;
	}

	private static void change(World world, TestClient client, Step step) {
		final ESLocalProject project = client.getProject();
		final Node target = step.target == null ? null : world.find(client, step.target);
		try {
			if (step.kind == Kind.MKDIR || step.kind == Kind.FILE) {
				create(world, client, step, target);
				return;
			}
			final Node node = world.find(client, step.node);
			if (node == null || step.target != null && target == null) {
				// deleted, here or by another client
				return;
			}
			switch (step.kind) {
			case RENAME:
				ProjectDirectories.rename(project, node, step.name);
				break;
			case MOVE:
				ProjectDirectories.move(project, node, (Directory) target, step.name);
				break;
			case DELETE:
				ProjectDirectories.delete(project, node);
				break;
			case EDIT:
				if (document(node) != null) {
					document(node).setDescription(step.name);
				}
				break;
			case LINK:
				if (document(node) != null) {
					document(node).setReference(document(target));
				}
				break;
			default:
				throw new IllegalArgumentException(step.toString());
			}
		} catch (final DirectoryException ex) {
			// refused: the name is taken, or the move would make a cycle
		}
	}

	private static void create(World world, TestClient client, Step step, Node target) throws DirectoryException {
		if (!(target instanceof Directory) || ((Directory) target).getChild(step.name) != null) {
			return;
		}
		final Node created;
		if (step.kind == Kind.MKDIR) {
			final String parent = target.getPath();
			created = ProjectDirectories.mkdirs(client.getProject(),
				("/".equals(parent) ? "" : parent) + '/' + step.name); //$NON-NLS-1$ //$NON-NLS-2$
			if (created.getParent() != target) {
				// two directories have the same path until the next sync
				return;
			}
		} else {
			final TestElement content = TestmodelFactory.eINSTANCE.createTestElement();
			content.setName(step.node);
			client.getProject().getModelElements().add(content);
			created = ProjectDirectories.add(client.getProject(), (Directory) target, step.name, content);
			world.placesOfDocuments.put(step.node, new HashSet<String>());
		}
		world.ids.put(step.node, client.idOf(created));
	}

	private static TestElement document(Node node) {
		return node instanceof Element ? (TestElement) ((Element) node).getContent() : null;
	}

	/* ===== checks ===== */

	/** Has every client sync, twice so that each gets the others' changes, and compares them. */
	private String converge(World world) throws ESException {
		for (int i = 0; i < 2 * CLIENTS; i++) {
			final String problem = perform(world, new Step(i % CLIENTS, Kind.SYNC, null, null, null, false));
			if (problem != null) {
				return problem;
			}
		}
		for (int i = 0; i < CLIENTS; i++) {
			final String problem = perform(world, new Step(i, Kind.UPDATE, null, null, null, false));
			if (problem != null) {
				return problem;
			}
		}
		final TestClient first = world.clients.get(0);
		final String expected = ProjectInvariants.canonical(first.getInternalProject());
		for (final TestClient client : world.clients) {
			if (client.hasLocalChanges()) {
				return "local changes are left: " + client; //$NON-NLS-1$
			}
			if (!expected.equals(ProjectInvariants.canonical(client.getInternalProject()))) {
				return "clients differ: " + tree(first) + "\n" + tree(client); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return checkTree(world, first);
	}

	private static String checkTree(World world, TestClient client) {
		int roots = 0;
		for (final EObject element : client.getProject().getModelElements()) {
			if (element instanceof ProjectDirectory) {
				roots++;
			} else {
				return "an entry or document is outside the tree: " + element + " in " + tree(client); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		if (roots > 1) {
			return "more than one root: " + tree(client); //$NON-NLS-1$
		}
		final Set<String> documents = new HashSet<String>();
		for (final Node node : nodes(client)) {
			if (node instanceof Element) {
				if (document(node) == null) {
					return "an entry has no document: " + node.getPath() + " in " + tree(client); //$NON-NLS-1$ //$NON-NLS-2$
				}
				documents.add(document(node).getName());
			}
			if (ProjectDirectories.find(client.getProject(), node.getPath()) != node) {
				return "two entries have one path: " + node.getPath() + " in " + tree(client); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		if (ProjectDirectories.repair(client.getProject()) != 0) {
			return "the tree still needs a repair: " + tree(client); //$NON-NLS-1$
		}
		for (final Map.Entry<String, Set<String>> document : world.placesOfDocuments.entrySet()) {
			if (!documents.contains(document.getKey())
				&& Collections.disjoint(document.getValue(), world.deleted)) {
				return "a document is lost that nobody deleted: " + document.getKey() + " in " + tree(client); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return null;
	}

	private static void recordPlaces(World world, TestClient client) {
		for (final Node node : nodes(client)) {
			if (document(node) != null) {
				final Set<String> places = world.placesOfDocuments.get(document(node).getName());
				for (EObject place = node; place instanceof Node; place = place.eContainer()) {
					places.add(client.idOf(place).getId());
				}
			}
		}
	}

	private static Collection<Node> nodes(TestClient client) {
		final List<Node> nodes = new ArrayList<Node>();
		for (final EObject element : client.getInternalProject().getAllModelElements()) {
			if (element instanceof Node) {
				nodes.add((Node) element);
			}
		}
		return nodes;
	}

	private static Set<String> nodeIds(TestClient client) {
		final Set<String> ids = new HashSet<String>();
		for (final Node node : nodes(client)) {
			ids.add(client.idOf(node).getId());
		}
		return ids;
	}

	private static String tree(TestClient client) {
		final Set<String> paths = new TreeSet<String>();
		for (final Node node : nodes(client)) {
			paths.add(node.getPath() + (node instanceof Element
				? "=" + (document(node) == null ? null : document(node).getName()) : "/")); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return client + " " + paths; //$NON-NLS-1$
	}

	/* ===== users ===== */

	private void createUsers() throws ESException {
		for (int i = 0; i < CLIENTS; i++) {
			final String name = "filer" + i; //$NON-NLS-1$
			final ACOrgUnitId id = adminBroker().createUser(name);
			users.add(id);
			adminBroker().changeUser(id, name, PASSWORD);
			sessions.add(getServer().login(name, PASSWORD));
		}
		assertEquals(CLIENTS, sessions.size());
	}

	private void deleteUsers() throws ESException {
		for (final ACOrgUnitId user : users) {
			adminBroker().deleteUser(user);
		}
	}

	private AdminBrokerImpl adminBroker() throws ESException {
		final ESUsersessionImpl session = ESUsersessionImpl.class.cast(getSuperUsersession());
		return new AdminBrokerImpl(session.toInternalAPI().getServerInfo(), session.toInternalAPI().getSessionId());
	}

	private static CommandStack commandStack() {
		return ESWorkspaceProviderImpl.getInstance().getEditingDomain().getCommandStack();
	}
}
