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
package org.eclipse.emf.emfstore.internal.client.test.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.client.ESReplica;
import org.eclipse.emf.emfstore.client.ESReplicaChange;
import org.eclipse.emf.emfstore.client.ESReplicaIndex;
import org.eclipse.emf.emfstore.client.ESReplicaListener;
import org.eclipse.emf.emfstore.client.ESReplicaModel;
import org.eclipse.emf.emfstore.client.ESReplicaOptions;
import org.eclipse.emf.emfstore.client.exceptions.ESLoginFailedException;
import org.eclipse.emf.emfstore.client.exceptions.ESReplicaFolderException;
import org.eclipse.emf.emfstore.client.test.common.dsl.Roles;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.common.model.ESObjectContainer;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.ReplicaImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESServerImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.exceptions.ConnectionException;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.eclipse.emf.emfstore.server.exceptions.ESAccessDeniedException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESHistoryTrimmedException;
import org.eclipse.emf.emfstore.server.exceptions.ESPackageNotAcceptedException;
import org.eclipse.emf.emfstore.server.exceptions.ESProjectNotFoundException;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A replica follows the project on the server, whatever happens in between.
 */
public class ReplicaTest extends AbstractHttpSyncTest {

	private static final int QUIET_MS = 700;
	private static final int COMMITS = 40;
	private static final int EDITS = 8;
	private static final int READERS = 8;
	private static final ESReplicaIndex<String, TestElement> BY_NAME = ESReplicaIndex.of(TestElement.class,
		TestElement::getName);
	private static final ESReplicaIndex<String, TestElement> BY_STRING = ESReplicaIndex.ofMany(TestElement.class,
		TestElement::getStrings);

	@Rule
	public final TemporaryFolder temporary = new TemporaryFolder();

	private final List<ESReplica> replicas = new ArrayList<ESReplica>();
	private final Heard heard = new Heard();
	private final Faults faults = new Faults();
	private ESReplicaOptions options;

	/** Remembers what it hears. */
	private static final class Heard implements ESReplicaListener {
		private final BlockingQueue<ESReplicaChange> changes = new LinkedBlockingQueue<ESReplicaChange>();
		private final AtomicInteger deletions = new AtomicInteger();

		public void changed(ESReplica replica, ESReplicaChange change) {
			changes.add(change);
		}

		@Override
		public void projectDeleted(ESReplica replica) {
			deletions.incrementAndGet();
		}

		ESReplicaChange next() throws InterruptedException {
			final ESReplicaChange change = changes.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS);
			assertNotNull("no change in time", change); //$NON-NLS-1$
			return change;
		}
	}

	/** Stands between a replica and its connection. */
	private static final class Faults implements InvocationHandler {
		private final ConnectionManager server = ESWorkspaceProviderImpl.getInstance().getConnectionManager();
		private final Map<String, AtomicInteger> calls = Collections.synchronizedMap(
			new TreeMap<String, AtomicInteger>());
		private volatile ESException trimmed;
		private volatile boolean unreachable;
		private volatile boolean unreadableProject;
		private volatile boolean brokenChanges;
		private volatile boolean unreachableAfterBrokenChanges;
		private volatile PrimaryVersionSpec head;
		/** Runs once, when the replica has a stream of events and is about to ask for the newest version. */
		private final AtomicReference<Callable<?>> beforeWatchAsks = new AtomicReference<Callable<?>>();

		public Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
			calls.computeIfAbsent(method.getName(), name -> new AtomicInteger()).incrementAndGet();
			if ("resolveVersionSpec".equals(method.getName()) //$NON-NLS-1$
				&& "EMFStore project watch".equals(Thread.currentThread().getName())) { //$NON-NLS-1$
				final Callable<?> first = beforeWatchAsks.getAndSet(null);
				if (first != null) {
					first.call();
				}
			}
			if (unreachable && !"isLoggedIn".equals(method.getName())) { //$NON-NLS-1$
				throw new ConnectionException("unreachable"); //$NON-NLS-1$
			}
			if (unreadableProject && "getProject".equals(method.getName())) { //$NON-NLS-1$
				throw new IllegalStateException("unknown package"); //$NON-NLS-1$
			}
			if ("getChanges".equals(method.getName())) { //$NON-NLS-1$
				if (trimmed != null) {
					throw trimmed;
				}
				if (brokenChanges) {
					unreachable = unreachableAfterBrokenChanges;
					return Collections.singletonList(brokenChanges());
				}
			}
			if (head != null && "resolveVersionSpec".equals(method.getName())) { //$NON-NLS-1$
				return head;
			}
			try {
				return method.invoke(server, arguments);
			} catch (final InvocationTargetException ex) {
				throw ex.getCause();
			}
		}

		/* an operation that fails */
		private static ChangePackage brokenChanges() {
			final ChangePackage changes = VersioningFactory.eINSTANCE.createChangePackage();
			final CreateDeleteOperation fails = OperationsFactory.eINSTANCE.createCreateDeleteOperation();
			changes.getOperations().add(fails);
			return changes;
		}

		int count(String method) {
			final AtomicInteger count = calls.get(method);
			return count == null ? 0 : count.get();
		}
	}

	@Override
	@Before
	public void before() {
		super.before();
		options = new ESReplicaOptions().setCollectMs(0).setListener(heard);
	}

	@Override
	@After
	public void after() {
		for (final ESReplica replica : replicas) {
			replica.close();
		}
		super.after();
	}

	private String projectId() {
		return bob().getProjectSpace().getProjectId().getId();
	}

	private ESReplica open() throws ESException {
		return remember(getServer().openReplica(projectId(), "alice", PASSWORD, options, new NullProgressMonitor())); //$NON-NLS-1$
	}

	private ESReplica openWithFaults() throws ESException {
		final ConnectionManager connection = (ConnectionManager) Proxy.newProxyInstance(getClass().getClassLoader(),
			new Class<?>[] { ConnectionManager.class }, faults);
		return remember(new ReplicaImpl(connection, ((ESServerImpl) getServer()).toInternalAPI(), projectId(), "alice", //$NON-NLS-1$
			PASSWORD, options));
	}

	private ESReplica remember(ESReplica replica) {
		replicas.add(replica);
		return replica;
	}

	private static Set<String> names(ESReplica replica) {
		return replica.read(model -> model.getAllModelElementsByClass(TestElement.class).stream()
			.map(TestElement::getName).collect(Collectors.toSet()));
	}

	private int commit(String name) throws ESException {
		bob().addElement(name);
		return bob().commit().getIdentifier();
	}

	private static void awaitVersion(ESReplica replica, int version) throws Exception {
		await("version " + version, () -> replica.getVersion().getIdentifier() == version); //$NON-NLS-1$
	}

	@Test
	public void startsWithTheNewestVersionAndFollows() throws Exception {
		commit("first"); //$NON-NLS-1$
		final ESReplica replica = open();
		assertEquals(Collections.singleton("first"), names(replica)); //$NON-NLS-1$
		final int before = replica.getVersion().getIdentifier();
		await("connected", replica::isConnected); //$NON-NLS-1$

		final TestElement second = bob().addElement("second"); //$NON-NLS-1$
		final int version = bob().commit().getIdentifier();
		final ESReplicaChange change = heard.next();
		assertEquals(before, change.getPreviousVersion().getIdentifier());
		assertEquals(version, change.getVersion().getIdentifier());
		assertFalse(change.isReloaded());
		assertEquals(Collections.singleton(bob().idOf(second).toAPI()), change.getChangedElements());
		assertEquals(Collections.singleton(TestmodelPackage.Literals.TEST_ELEMENT), change.getChangedTypes());
		assertEquals(2, names(replica).size());
		assertEquals(Integer.valueOf(version), replica.read(model -> model.getVersion().getIdentifier()));
		assertNull(replica.getProblem());
	}

	@Test
	public void theLastCurrentTimeMovesOnWithoutChanges() throws Exception {
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		final Instant before = replica.getLastCurrent();
		await("later", () -> replica.getLastCurrent().isAfter(before.plusMillis(2 * HEARTBEAT_MS))); //$NON-NLS-1$
	}

	@Test
	public void aReaderRoleIsEnough() throws Exception {
		commit("first"); //$NON-NLS-1$
		admin().changeRole(bob().getProjectSpace().getProjectId(), userOf(alice()), Roles.reader());
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		awaitVersion(replica, commit("second")); //$NON-NLS-1$
		assertEquals(2, names(replica).size());
	}

	@Test
	public void commitsInQuickSuccessionCauseOneUpdate() throws Exception {
		options.setCollectMs(TimeUnit.SECONDS.toMillis(2));
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		int version = 0;
		for (int i = 0; i < 4; i++) {
			version = commit("element" + i); //$NON-NLS-1$
		}
		assertEquals(version, heard.next().getVersion().getIdentifier());
		assertEquals(4, names(replica).size());
	}

	/** Random edits: the replica has the same content as the server, and tells about every element that changed. */
	@Test
	public void hasTheSameContentAndReportsAllChanges() throws Exception {
		followRandomEdits();
	}

	/** Each update uses the other copy, so this checks both. */
	@Test
	public void bothCopiesHaveTheSameContentAndReportAllChanges() throws Exception {
		options.setTwoCopies(true);
		followRandomEdits();
	}

	private void followRandomEdits() throws Exception {
		options.addIndex(BY_NAME).addIndex(BY_STRING);
		// after each update
		options.setVerifyIntervalMs(0);
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		final Random random = new Random(1);
		Map<ESModelElementId, String> before = contentOf(replica);
		for (int i = 0; i < COMMITS; i++) {
			for (int edit = 0; edit < EDITS; edit++) {
				bob().edit(() -> {
					edit(bob(), random);
					return null;
				});
			}
			if (!bob().hasLocalChanges()) {
				continue;
			}
			final int version = bob().commit().getIdentifier();
			final ESReplicaChange change = heard.next();
			assertEquals(version, change.getVersion().getIdentifier());
			assertFalse(change.isReloaded());
			final Map<ESModelElementId, String> after = contentOf(replica);
			assertEquals(contentOf(bob()), after);
			replica.read(ReplicaTest::assertIndexes);
			final Set<ESModelElementId> changed = new HashSet<ESModelElementId>(before.keySet());
			changed.addAll(after.keySet());
			for (final ESModelElementId id : new ArrayList<ESModelElementId>(changed)) {
				if (before.containsKey(id) && before.get(id).equals(after.get(id))) {
					changed.remove(id);
				}
			}
			changed.removeAll(change.getChangedElements());
			assertEquals("not reported in commit " + i, Collections.emptySet(), changed); //$NON-NLS-1$
			before = after;
		}
		assertEquals("a wrong checksum would load the model again", 0, heard.changes.size()); //$NON-NLS-1$
	}

	/* compares what the indexes find with a search of the whole model */
	private static Void assertIndexes(ESReplicaModel model) {
		final Set<EObject> all = model.getAllModelElements();
		final Set<TestElement> expected = new HashSet<TestElement>();
		final Map<String, Set<TestElement>> byName = new HashMap<String, Set<TestElement>>();
		final Map<String, Set<TestElement>> byString = new HashMap<String, Set<TestElement>>();
		for (final EObject element : all) {
			if (element instanceof final TestElement test) {
				expected.add(test);
				byName.computeIfAbsent(test.getName(), key -> new HashSet<TestElement>()).add(test);
				for (final String string : test.getStrings()) {
					byString.computeIfAbsent(string, key -> new HashSet<TestElement>()).add(test);
				}
			}
		}
		assertEquals(expected, model.getAllModelElementsByClass(TestElement.class));
		assertEquals(all, model.getAllModelElementsByClass(EObject.class));
		byName.remove(null);
		byName.forEach((key, elements) -> assertEquals(elements,
			new HashSet<TestElement>(model.find(BY_NAME, key))));
		for (int i = 0; i < EDITS; i++) {
			final String key = "value" + i; //$NON-NLS-1$
			assertEquals(byString.getOrDefault(key, Collections.emptySet()),
				new HashSet<TestElement>(model.find(BY_STRING, key)));
		}
		return null;
	}

	static void edit(TestClient client, Random random) {
		final List<TestElement> all = new ArrayList<TestElement>(
			client.getProject().getAllModelElementsByClass(TestElement.class));
		final int choice = random.nextInt(9);
		if (all.size() < EDITS || choice == 0) {
			final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
			element.setName("new" + random.nextInt()); //$NON-NLS-1$
			element.getContainedElements().add(TestmodelFactory.eINSTANCE.createTestElement());
			client.getProject().getModelElements().add(element);
			return;
		}
		final TestElement element = all.get(random.nextInt(all.size()));
		final TestElement other = all.get(random.nextInt(all.size()));
		switch (choice) {
		case 1:
			EcoreUtil.delete(element, true);
			break;
		case 2:
			element.getReferences().add(other);
			break;
		case 3:
			element.setReference(other);
			break;
		case 4:
			element.getStrings().add("value" + random.nextInt(EDITS)); //$NON-NLS-1$
			break;
		case 5:
			element.getStringToStringMap().put("key" + random.nextInt(EDITS), "value" + random.nextInt()); //$NON-NLS-1$ //$NON-NLS-2$
			break;
		case 6:
			if (!EcoreUtil.isAncestor(element, other)) {
				other.getContainedElements2().add(element);
			}
			break;
		case 7:
			if (element.getReferences().size() > 1) {
				element.getReferences().move(0, element.getReferences().size() - 1);
			}
			break;
		default:
			element.setName("renamed" + random.nextInt()); //$NON-NLS-1$
		}
	}

	private static Map<ESModelElementId, String> contentOf(ESReplica replica) {
		return replica.read(ReplicaTest::contentOf);
	}

	private static Map<ESModelElementId, String> contentOf(TestClient client) {
		return contentOf(client.getProject());
	}

	private static Map<ESModelElementId, String> contentOf(
		ESObjectContainer<ESModelElementId> container) {
		final Map<ESModelElementId, String> content = new HashMap<ESModelElementId, String>();
		for (final EObject element : container.getAllModelElements()) {
			final StringBuilder text = new StringBuilder();
			for (final EStructuralFeature feature : element.eClass().getEAllStructuralFeatures()) {
				if (!feature.isDerived() && !feature.isTransient()) {
					text.append(feature.getName()).append('=');
					final Object value = element.eGet(feature);
					for (final Object single : value instanceof List ? (List<?>) value
						: Collections.singletonList(value)) {
						text.append(single instanceof EObject
							? container.getModelElementId((EObject) single).getId() : single).append(',');
					}
				}
			}
			content.put(container.getModelElementId(element), text.toString());
		}
		return content;
	}

	/** Every commit gives all elements the same name, so a reader that sees two names sees two versions. */
	@Test
	public void readersAlwaysSeeOneWholeVersion() throws Exception {
		readDuringUpdates();
	}

	@Test
	public void readersOfTwoCopiesAlwaysSeeOneWholeVersion() throws Exception {
		options.setTwoCopies(true);
		readDuringUpdates();
	}

	private void readDuringUpdates() throws Exception {
		options.addIndex(BY_NAME);
		final List<TestElement> elements = new ArrayList<TestElement>();
		for (int i = 0; i < COMMITS; i++) {
			final TestElement element = bob().addElement("version 0"); //$NON-NLS-1$
			bob().edit(() -> {
				element.getStringToStringMap().put("version", "version 0"); //$NON-NLS-1$ //$NON-NLS-2$
				return null;
			});
			elements.add(element);
		}
		bob().commit();
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		final AtomicBoolean done = new AtomicBoolean();
		final AtomicInteger reads = new AtomicInteger();
		final ExecutorService readers = Executors.newFixedThreadPool(READERS);
		final List<Future<?>> results = new ArrayList<Future<?>>();
		try {
			for (int i = 0; i < READERS; i++) {
				results.add(readers.submit(() -> {
					while (!done.get()) {
						final Set<String> seen = replica.read(ReplicaTest::namesAndMapValues);
						assertEquals(seen.toString(), 1, seen.size());
						reads.incrementAndGet();
					}
				}));
			}
			for (int version = 1; version <= COMMITS; version++) {
				final String name = "version " + version; //$NON-NLS-1$
				bob().edit(() -> {
					for (final TestElement element : elements) {
						element.setName(name);
						element.getStringToStringMap().put("version", name); //$NON-NLS-1$
					}
					return null;
				});
				awaitVersion(replica, bob().commit().getIdentifier());
			}
		} finally {
			done.set(true);
			readers.shutdown();
		}
		for (final Future<?> result : results) {
			result.get();
		}
		assertTrue(reads.get() > COMMITS);
		assertEquals(Collections.singleton("version " + COMMITS), names(replica)); //$NON-NLS-1$
	}

	private static Set<String> namesAndMapValues(ESReplicaModel model) {
		final Set<String> seen = new HashSet<String>();
		for (final TestElement element : model.getAllModelElementsByClass(TestElement.class)) {
			seen.add(element.getName());
			seen.add(element.getStringToStringMap().get("version")); //$NON-NLS-1$
			assertTrue(model.find(BY_NAME, element.getName()).contains(element));
		}
		return seen;
	}

	/** With one copy, the second reader would wait for the first one. */
	@Test
	public void withTwoCopiesNobodyWaitsForASlowReader() throws Exception {
		options.setTwoCopies(true);
		commit("first"); //$NON-NLS-1$
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		final CountDownLatch reading = new CountDownLatch(1);
		final CountDownLatch goOn = new CountDownLatch(1);
		final ExecutorService slow = Executors.newSingleThreadExecutor();
		final int third;
		try {
			final Future<Set<String>> seen = slow.submit(() -> replica.<Set<String>, Exception> read(model -> {
				reading.countDown();
				assertTrue(goOn.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
				// a reader within a reader sees the same version
				return names(replica);
			}));
			assertTrue(reading.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
			final int second = commit("second"); //$NON-NLS-1$
			assertEquals(second, heard.next().getVersion().getIdentifier());
			assertEquals(2, names(replica).size());
			third = commit("third"); //$NON-NLS-1$
			assertFalse(seen.isDone());
			goOn.countDown();
			assertEquals(Collections.singleton("first"), seen.get()); //$NON-NLS-1$
		} finally {
			goOn.countDown();
			slow.shutdown();
		}
		assertEquals(third, heard.next().getVersion().getIdentifier());
		assertEquals(3, names(replica).size());
	}

	@Test
	public void withTwoCopiesChangesThatFailLeaveTheOldVersion() throws Exception {
		options.setTwoCopies(true);
		commit("first"); //$NON-NLS-1$
		final ESReplica replica = openWithFaults();
		final int before = replica.getVersion().getIdentifier();
		faults.unreachableAfterBrokenChanges = true;
		faults.brokenChanges = true;
		final int version = commit("second"); //$NON-NLS-1$
		await("the server is lost", () -> faults.unreachable && replica.getProblem() != null); //$NON-NLS-1$
		assertEquals(Collections.singleton("first"), names(replica)); //$NON-NLS-1$
		assertEquals(before, replica.getVersion().getIdentifier());
		faults.brokenChanges = false;
		faults.unreachable = false;
		awaitVersion(replica, version);
		assertEquals(2, names(replica).size());
	}

	@Test
	public void withTwoCopiesAnEditIsUndoneToo() throws Exception {
		options.setTwoCopies(true);
		commit("right"); //$NON-NLS-1$
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		for (int i = 0; i < 2; i++) {
			replica.read(model -> {
				model.getAllModelElementsByClass(TestElement.class).iterator().next().setName("wrong"); //$NON-NLS-1$
				return null;
			});
			assertTrue(heard.next().isReloaded());
			assertEquals(Collections.singleton("right"), names(replica)); //$NON-NLS-1$
			commit("right"); //$NON-NLS-1$
			assertFalse(heard.next().isReloaded());
			assertEquals(Collections.singleton("right"), names(replica)); //$NON-NLS-1$
		}
	}

	@Test
	public void anIndexThatFailsLeavesTheElementOut() throws Exception {
		final ESReplicaIndex<Integer, TestElement> byLength = ESReplicaIndex.of(TestElement.class,
			element -> element.getName().length());
		options.addIndex(byLength);
		commit("four"); //$NON-NLS-1$
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		commit(null);
		assertFalse(heard.next().isReloaded());
		assertEquals(2, names(replica).size());
		assertEquals(Integer.valueOf(1), replica.read(model -> model.find(byLength, "four".length()).size())); //$NON-NLS-1$
		try {
			replica.read(model -> model.find(BY_NAME, "four")); //$NON-NLS-1$
			fail("the replica has no such index"); //$NON-NLS-1$
		} catch (final IllegalArgumentException expected) {
			assertNull(replica.getProblem());
		}
	}

	@Test
	public void startsFromItsFolderWhileTheServerIsDown() throws Exception {
		options.setFolder(temporary.getRoot());
		commit("saved"); //$NON-NLS-1$
		open().close();
		final int version = commit("missed"); //$NON-NLS-1$
		ServerUtil.stopServer();
		final ESReplica replica;
		try {
			replica = open();
			assertEquals(Collections.singleton("saved"), names(replica)); //$NON-NLS-1$
			assertNull(replica.getLastCurrent());
			await("the problem is known", () -> replica.getProblem() != null); //$NON-NLS-1$
			assertFalse(replica.isConnected());
		} finally {
			start();
		}
		getSuperUsersession().refresh();
		awaitVersion(replica, version);
		assertFalse("only the changes were received", heard.next().isReloaded()); //$NON-NLS-1$
		assertEquals(2, names(replica).size());
		await("no problem", () -> replica.getProblem() == null && replica.getLastCurrent() != null); //$NON-NLS-1$
	}

	@Test
	public void aServerRestartIsSurvived() throws Exception {
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		ServerUtil.stopServer();
		await("disconnected", () -> !replica.isConnected()); //$NON-NLS-1$
		start();
		getSuperUsersession().refresh();
		bob().getSession().refresh();
		awaitVersion(replica, commit("after")); //$NON-NLS-1$
		await("connected again", replica::isConnected); //$NON-NLS-1$
	}

	@Test
	public void aDamagedFileIsReplaced() throws Exception {
		options.setFolder(temporary.getRoot());
		commit("first"); //$NON-NLS-1$
		open().close();
		final File file = new File(temporary.getRoot(), "replica.xmi.gz"); //$NON-NLS-1$
		final byte[] bytes = Files.readAllBytes(file.toPath());
		bytes[bytes.length / 2] ^= 1;
		Files.write(file.toPath(), bytes);
		final ESReplica replica = open();
		assertEquals(Collections.singleton("first"), names(replica)); //$NON-NLS-1$
		assertNotNull("loaded from the server", replica.getLastCurrent()); //$NON-NLS-1$
	}

	/** Windows can neither replace nor delete a file that is open. */
	@Test
	public void aFileThatIsNoReplicaIsNotLeftOpen() throws Exception {
		options.setFolder(temporary.getRoot());
		commit("first"); //$NON-NLS-1$
		final File file = new File(temporary.getRoot(), "replica.xmi.gz"); //$NON-NLS-1$
		Files.write(file.toPath(), new byte[] { 1, 2, 3 });
		open().close();
		assertEquals(Collections.emptyList(), openFiles(file.getName()));
		Files.delete(file.toPath());
	}

	/** @return the open files of this process with that name, where the system lists them */
	private static List<String> openFiles(String name) {
		final List<String> open = new ArrayList<String>();
		final File[] descriptors = new File("/proc/self/fd").listFiles(); //$NON-NLS-1$
		if (descriptors != null) {
			for (final File descriptor : descriptors) {
				try {
					// also names a file that has been replaced since
					final String target = Files.readSymbolicLink(descriptor.toPath()).toString();
					if (target.contains(name)) {
						open.add(target);
					}
				} catch (final IOException closedMeanwhile) {
					continue;
				}
			}
		}
		return open;
	}

	@Test
	public void changesAreSavedWhileItRuns() throws Exception {
		options.setFolder(temporary.getRoot()).setSaveIntervalMs(0);
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		final File file = new File(temporary.getRoot(), "replica.xmi.gz"); //$NON-NLS-1$
		await("first save", file::isFile); //$NON-NLS-1$
		final byte[] before = Files.readAllBytes(file.toPath());
		commit("second"); //$NON-NLS-1$
		heard.next();
		await("second save", () -> !Arrays.equals(before, Files.readAllBytes(file.toPath()))); //$NON-NLS-1$
	}

	@Test
	public void twoReplicasDoNotShareAFolder() throws Exception {
		options.setFolder(temporary.getRoot());
		final ESReplica first = open();
		final ESReplicaFolderException inUse = assertThrows(ESReplicaFolderException.class, this::open);
		assertTrue(inUse.getMessage(), inUse.getMessage().startsWith("Another replica")); //$NON-NLS-1$
		assertTrue(inUse.isInUse());
		assertEquals(temporary.getRoot(), inUse.getFolder());
		first.close();
		open();
	}

	@Test
	public void aFolderThatCannotBeUsedIsNamed() throws Exception {
		final File file = temporary.newFile();
		for (final File folder : new File[] { file, new File(file, "inside a file"), new File("not\0allowed") }) { //$NON-NLS-1$ //$NON-NLS-2$
			options.setFolder(folder);
			final ESReplicaFolderException unusable = assertThrows(ESReplicaFolderException.class, this::open);
			assertFalse(unusable.isInUse());
			assertEquals(folder, unusable.getFolder());
			assertNotNull(unusable.getCause());
		}
	}

	@Test
	public void aRefusedLoginIsToldFromAMissingRight() throws Exception {
		final ESLoginFailedException wrongPassword = assertThrows(ESLoginFailedException.class,
			() -> getServer().openReplica(projectId(), "alice", "wrong", options, null)); //$NON-NLS-1$ //$NON-NLS-2$
		assertFalse(wrongPassword.isSessionExpired());
		assertThrows(ESLoginFailedException.class, () -> getServer().login("alice", "wrong")); //$NON-NLS-1$ //$NON-NLS-2$

		admin().removeParticipant(bob().getProjectSpace().getProjectId(), userOf(alice()));
		final ESAccessDeniedException noRight = assertThrows(ESAccessDeniedException.class, this::open);
		assertFalse(noRight.toString(), noRight instanceof ESLoginFailedException);
		assertFalse(noRight.isSessionExpired());
	}

	@Test
	public void anEditIsUndoneByLoadingAgain() throws Exception {
		commit("right"); //$NON-NLS-1$
		final ESReplica replica = open();
		replica.read(model -> {
			model.getAllModelElementsByClass(TestElement.class).iterator().next().setName("wrong"); //$NON-NLS-1$
			return null;
		});
		assertTrue(heard.next().isReloaded());
		assertEquals(Collections.singleton("right"), names(replica)); //$NON-NLS-1$
		try {
			replica.read(model -> model.getModelElements().remove(0));
			fail("the list is read-only"); //$NON-NLS-1$
		} catch (final UnsupportedOperationException expected) {
			assertEquals(1, names(replica).size());
		}
	}

	/** The package of an element that Bob adds, in place of another version of the metamodel. */
	private static EPackage otherPackage() {
		final EClass eClass = EcoreFactory.eINSTANCE.createEClass();
		eClass.setName("Other"); //$NON-NLS-1$
		final EPackage other = EcoreFactory.eINSTANCE.createEPackage();
		other.setName("other"); //$NON-NLS-1$
		other.setNsPrefix("other"); //$NON-NLS-1$
		other.setNsURI("http://www.eclipse.org/emf/emfstore/test/replica/other"); //$NON-NLS-1$
		other.getEClassifiers().add(eClass);
		return other;
	}

	/* calls the test while Bob's project has an element of the other package, at the given version */
	private void withOtherPackage(ThrowingConsumer test) throws Exception {
		final EPackage other = otherPackage();
		EPackage.Registry.INSTANCE.put(other.getNsURI(), other);
		try {
			test.accept(other);
		} finally {
			EPackage.Registry.INSTANCE.remove(other.getNsURI());
		}
	}

	/** A test with the other package. */
	@FunctionalInterface
	private interface ThrowingConsumer {
		void accept(EPackage other) throws Exception;
	}

	private int commitElementOf(EPackage other) throws ESException {
		bob().edit(() -> {
			bob().getProject().getModelElements().add(EcoreUtil.create((EClass) other.getEClassifiers().get(0)));
			return null;
		});
		return bob().commit().getIdentifier();
	}

	private void deleteElementsOf(EPackage other) {
		bob().edit(() -> {
			for (final EObject element : new ArrayList<EObject>(bob().getProject().getModelElements())) {
				if (element.eClass().getEPackage() == other) {
					EcoreUtil.delete(element, true);
				}
			}
			return null;
		});
	}

	private static void assertNotAccepted(EPackage other, ESException problem) {
		assertTrue(String.valueOf(problem), problem instanceof ESPackageNotAcceptedException);
		assertEquals(Collections.singleton(other.getNsURI()), ((ESPackageNotAcceptedException) problem).getNsURIs());
	}

	@Test
	public void keepsItsVersionIfAPackageIsNotAccepted() throws Exception {
		keepsItsVersion();
	}

	@Test
	public void twoCopiesKeepTheirVersionIfAPackageIsNotAccepted() throws Exception {
		options.setTwoCopies(true);
		keepsItsVersion();
	}

	/** As after an upgrade on the server: the changes since the replica's version are of no use. */
	@Test
	public void keepsItsVersionIfTheReloadedModelIsNotAccepted() throws Exception {
		faults.trimmed = new ESHistoryTrimmedException("trimmed"); //$NON-NLS-1$
		keepsItsVersion();
	}

	private void keepsItsVersion() throws Exception {
		withOtherPackage(other -> {
			options.setAcceptedPackages(ePackage -> ePackage != other);
			commit("first"); //$NON-NLS-1$
			final ESReplica replica = openWithFaults();
			await("connected", replica::isConnected); //$NON-NLS-1$
			final int before = replica.getVersion().getIdentifier();

			commitElementOf(other);
			commit("second"); //$NON-NLS-1$
			await("the problem is known", () -> replica.getProblem() != null); //$NON-NLS-1$
			assertNotAccepted(other, replica.getProblem());
			assertEquals(Collections.singleton("first"), names(replica)); //$NON-NLS-1$
			assertEquals(before, replica.getVersion().getIdentifier());
			assertEquals(0, heard.changes.size());

			// it tries again, but doesn't load the whole model each time
			final int loaded = faults.count("getProject"); //$NON-NLS-1$
			final int asked = faults.count("resolveVersionSpec"); //$NON-NLS-1$
			await("another attempt", () -> faults.count("resolveVersionSpec") > asked + 1); //$NON-NLS-1$ //$NON-NLS-2$
			assertEquals(loaded, faults.count("getProject")); //$NON-NLS-1$
			assertNotAccepted(other, replica.getProblem());

			deleteElementsOf(other);
			final int version = bob().commit().getIdentifier();
			replica.refresh();
			assertEquals(version, replica.getVersion().getIdentifier());
			assertNull(replica.getProblem());
			assertEquals(2, names(replica).size());
		});
	}

	@Test
	public void doesNotOpenIfAPackageIsNotAccepted() throws Exception {
		withOtherPackage(other -> {
			commitElementOf(other);
			options.setFolder(temporary.getRoot());
			open().close();
			options.setAcceptedPackages(ePackage -> ePackage != other);
			final ESPackageNotAcceptedException ex = assertThrows(ESPackageNotAcceptedException.class, this::open);
			assertNotAccepted(other, ex);

			// the folder can be used again, and the model that was saved in it isn't
			deleteElementsOf(other);
			final int version = bob().commit().getIdentifier();
			assertEquals(version, open().getVersion().getIdentifier());
		});
	}

	/** The first version has no checksum, so the server can't tell whether the changes fit. */
	@Test
	public void loadsTheModelAfterTheFirstVersionIfItChecksPackages() throws Exception {
		options.setAcceptedPackages(ePackage -> true);
		final ESReplica replica = open();
		assertEquals(0, replica.getVersion().getIdentifier());
		await("connected", replica::isConnected); //$NON-NLS-1$
		commit("first"); //$NON-NLS-1$
		assertTrue(heard.next().isReloaded());
		commit("second"); //$NON-NLS-1$
		assertFalse(heard.next().isReloaded());
	}

	/** News from the server that nothing changed don't make a replica current that could not get what is there. */
	@Test
	public void aFailedRefreshStaysAProblem() throws Exception {
		commit("first"); //$NON-NLS-1$
		final ESReplica replica = openWithFaults();
		await("connected", replica::isConnected); //$NON-NLS-1$
		// the same version with other content, as after an upgrade
		final PrimaryVersionSpec upgraded = ModelUtil.clone(bob().getProjectSpace().getBaseVersion());
		upgraded.setProjectStateChecksum(upgraded.getProjectStateChecksum() + 1);
		faults.head = upgraded;
		faults.unreadableProject = true;
		assertThrows(ESException.class, replica::refresh);
		final Instant before = replica.getLastCurrent();
		Thread.sleep(3 * HEARTBEAT_MS);
		assertNotNull(replica.getProblem());
		assertEquals(before, replica.getLastCurrent());
		faults.head = null;
		faults.unreadableProject = false;
		await("no problem", () -> replica.getProblem() == null); //$NON-NLS-1$
	}

	@Test
	public void signsOutAlthoughAPackageIsNotAccepted() throws Exception {
		withOtherPackage(other -> {
			options.setAcceptedPackages(ePackage -> ePackage != other);
			commit("first"); //$NON-NLS-1$
			final ESReplica replica = openWithFaults();
			await("connected", replica::isConnected); //$NON-NLS-1$
			commitElementOf(other);
			await("the problem is known", () -> replica.getProblem() != null); //$NON-NLS-1$
			replica.close();
			assertEquals(1, faults.count("logout")); //$NON-NLS-1$
		});
	}

	/** For example because the application doesn't have the metamodel. */
	@Test
	public void aModelThatCannotBeReadIsAProblem() throws Exception {
		commit("first"); //$NON-NLS-1$
		final ESReplica replica = openWithFaults();
		await("connected", replica::isConnected); //$NON-NLS-1$
		faults.trimmed = new ESHistoryTrimmedException("trimmed"); //$NON-NLS-1$
		faults.unreadableProject = true;
		final int version = commit("second"); //$NON-NLS-1$
		await("the problem is known", () -> replica.getProblem() != null); //$NON-NLS-1$
		assertTrue(replica.getProblem().getCause() instanceof IllegalStateException);
		assertEquals(Collections.singleton("first"), names(replica)); //$NON-NLS-1$
		assertThrows(ESException.class, this::openWithFaults);
		faults.unreadableProject = false;
		awaitVersion(replica, version);
		assertNull(replica.getProblem());
	}

	@Test
	public void withoutTheHistoryItLoadsEverything() throws Exception {
		final ESReplica replica = openWithFaults();
		faults.trimmed = new ESHistoryTrimmedException("trimmed"); //$NON-NLS-1$
		final int version = commit("first"); //$NON-NLS-1$
		final ESReplicaChange change = heard.next();
		assertTrue(change.isReloaded());
		assertEquals(version, change.getVersion().getIdentifier());
		assertEquals(1, names(replica).size());
	}

	/** Changes that can't be applied leave a half changed model, which nobody must see. */
	@Test
	public void changesThatFailLeadToAFreshModel() throws Exception {
		final ESReplica replica = openWithFaults();
		faults.brokenChanges = true;
		commit("first"); //$NON-NLS-1$
		assertTrue(heard.next().isReloaded());
		assertEquals(1, names(replica).size());
	}

	@Test
	public void changesThatFailAndNoServerLeadToTheSavedModel() throws Exception {
		commit("saved"); //$NON-NLS-1$
		options.setFolder(temporary.getRoot()).setSaveIntervalMs(0);
		final ESReplica replica = openWithFaults();
		await("saved", new File(temporary.getRoot(), "replica.xmi.gz")::isFile); //$NON-NLS-1$ //$NON-NLS-2$
		final int before = replica.getVersion().getIdentifier();
		faults.unreachableAfterBrokenChanges = true;
		faults.brokenChanges = true;
		final int version = commit("later"); //$NON-NLS-1$
		await("the server is lost", () -> faults.unreachable && replica.getProblem() != null); //$NON-NLS-1$
		assertEquals(Collections.singleton("saved"), names(replica)); //$NON-NLS-1$
		assertEquals(before, replica.getVersion().getIdentifier());
		faults.brokenChanges = false;
		faults.unreachable = false;
		awaitVersion(replica, version);
	}

	@Test
	public void changesThatFailWithNothingElseStopReadersUntilTheServerIsBack() throws Exception {
		final ESReplica replica = openWithFaults();
		faults.unreachableAfterBrokenChanges = true;
		faults.brokenChanges = true;
		final int version = commit("first"); //$NON-NLS-1$
		await("the server is lost", () -> faults.unreachable && replica.getProblem() != null); //$NON-NLS-1$
		try {
			names(replica);
			fail("there is no model"); //$NON-NLS-1$
		} catch (final IllegalStateException expected) {
			assertNotNull(expected.getCause());
		}
		faults.brokenChanges = false;
		faults.unreachable = false;
		awaitVersion(replica, version);
		assertEquals(1, names(replica).size());
	}

	/** After a restore from a backup, the server has an older version, or another one with the same number. */
	@Test
	public void followsARestoredServer() throws Exception {
		final int older = commit("first"); //$NON-NLS-1$
		final PrimaryVersionSpec head = bob().getProjectSpace().getBaseVersion();
		commit("second"); //$NON-NLS-1$
		final ESReplica replica = openWithFaults();
		assertEquals(2, names(replica).size());
		faults.head = ModelUtil.clone(head);
		replica.refresh();
		assertEquals(older, replica.getVersion().getIdentifier());
		assertTrue(heard.next().isReloaded());
		assertEquals(1, names(replica).size());

		final int loads = faults.count("getProject"); //$NON-NLS-1$
		replica.refresh();
		assertEquals(loads, faults.count("getProject")); //$NON-NLS-1$
		final PrimaryVersionSpec other = ModelUtil.clone(head);
		other.setProjectStateChecksum(head.getProjectStateChecksum() + 1);
		faults.head = other;
		replica.refresh();
		assertEquals(loads + 1, faults.count("getProject")); //$NON-NLS-1$
	}

	@Test
	public void aWrongChecksumLeadsToAFreshModel() throws Exception {
		options.setVerifyIntervalMs(0);
		final ESReplica replica = openWithFaults();
		commit("first"); //$NON-NLS-1$
		heard.next();
		await("quiet", () -> faults.count("getProject") == 1); //$NON-NLS-1$ //$NON-NLS-2$
		final PrimaryVersionSpec wrong = ModelUtil
			.clone(bob().getProjectSpace().getBaseVersion());
		commit("second"); //$NON-NLS-1$
		heard.next();
		// the same number as the replica has next, but the checksum of an earlier version
		bob().addElement("third"); //$NON-NLS-1$
		wrong.setIdentifier(bob().commit().getIdentifier());
		heard.next();
		assertEquals(3, names(replica).size());
		assertEquals("right checksums load nothing", 1, faults.count("getProject")); //$NON-NLS-1$ //$NON-NLS-2$
		faults.head = wrong;
		wrong.setIdentifier(wrong.getIdentifier() + 1);
		bob().addElement("fourth"); //$NON-NLS-1$
		assertEquals(wrong.getIdentifier(), bob().commit().getIdentifier());
		assertFalse(heard.next().isReloaded());
		assertTrue(heard.next().isReloaded());
		assertEquals(4, names(replica).size());
	}

	/** With intervals of 0, everything that fails would be tried again at once. */
	@Test
	public void waitsBeforeItTriesAgain() throws Exception {
		options.setVerifyIntervalMs(0).setSaveIntervalMs(0).setFolder(temporary.newFolder());
		final ESReplica replica = openWithFaults();
		await("connected", replica::isConnected); //$NON-NLS-1$
		await("saved", new File(options.getFolder(), "replica.xmi.gz")::isFile); //$NON-NLS-1$ //$NON-NLS-2$
		// from now on, it can't be saved
		assertTrue(new File(options.getFolder(), "replica.xmi.gz.new").mkdir()); //$NON-NLS-1$
		final int version = commit("first"); //$NON-NLS-1$
		assertEquals(version, heard.next().getVersion().getIdentifier());
		faults.unreachable = true;
		commit("second"); //$NON-NLS-1$
		await("the problem is known", () -> replica.getProblem() != null); //$NON-NLS-1$
		final int before = faults.count("resolveVersionSpec"); //$NON-NLS-1$
		Thread.sleep(3 * QUIET_MS);
		final int calls = faults.count("resolveVersionSpec") - before; //$NON-NLS-1$
		assertTrue("calls: " + calls, calls <= EDITS); //$NON-NLS-1$
		faults.unreachable = false;
		await("up to date", () -> names(replica).size() == 2); //$NON-NLS-1$
	}

	@Test
	public void closingEndsTheSession() throws Exception {
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		final int before = sessions();
		replica.close();
		assertEquals(before - 1, sessions());
	}

	private static int sessions() {
		return EMFStoreController.getInstance().getAccessControl().getLoginService().getActiveSessions().size();
	}

	@Test
	public void signsInAgain() throws Exception {
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		endSessions(alice());
		awaitVersion(replica, commit("first")); //$NON-NLS-1$
	}

	@Test
	public void aWrongPasswordIsNotTriedAgain() throws Exception {
		options.setFolder(temporary.getRoot());
		openWithFaults().close();
		final int before = faults.count("logIn"); //$NON-NLS-1$
		admin().changeUser(userOf(alice()), "alice", "another secret"); //$NON-NLS-1$ //$NON-NLS-2$
		final ESReplica replica = openWithFaults();
		await("refused", () -> replica.getProblem() != null); //$NON-NLS-1$
		Thread.sleep(3 * QUIET_MS);
		assertEquals(before + 1, faults.count("logIn")); //$NON-NLS-1$
		assertTrue(String.valueOf(replica.getProblem()), replica.getProblem() instanceof ESLoginFailedException);
		assertEquals(0, names(replica).size());

		admin().changeUser(userOf(alice()), "alice", PASSWORD); //$NON-NLS-1$
		replica.refresh();
		assertNull(replica.getProblem());
	}

	/** The roles in a project go with it, so the server refuses the question for the newest version. */
	@Test
	public void aProjectDeletedWhileTheReplicaConnectsIsReported() throws Exception {
		commit("first"); //$NON-NLS-1$
		faults.beforeWatchAsks.set(() -> {
			getLocalProject().getRemoteProject().delete(getSuperUsersession(), new NullProgressMonitor());
			return null;
		});
		final ESReplica replica = openWithFaults();
		await("reported", () -> heard.deletions.get() == 1); //$NON-NLS-1$
		assertTrue(replica.getProblem() instanceof ESProjectNotFoundException);
		assertEquals(1, names(replica).size());
	}

	@Test
	public void aDeletedProjectCanStillBeRead() throws Exception {
		commit("first"); //$NON-NLS-1$
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		getLocalProject().getRemoteProject().delete(getSuperUsersession(), new NullProgressMonitor());
		await("reported", () -> heard.deletions.get() == 1); //$NON-NLS-1$
		assertEquals(1, names(replica).size());
		assertFalse(replica.isConnected());
		assertTrue(replica.getProblem() instanceof ESProjectNotFoundException);
		try {
			replica.refresh();
			fail("there is no project"); //$NON-NLS-1$
		} catch (final ESProjectNotFoundException expected) {
			assertEquals(1, heard.deletions.get());
		}
	}

	@Test
	public void aClosedReplicaKeepsItsVersion() throws Exception {
		commit("first"); //$NON-NLS-1$
		final ESReplica replica = open();
		await("connected", replica::isConnected); //$NON-NLS-1$
		replica.close();
		commit("second"); //$NON-NLS-1$
		assertNull(heard.changes.poll(QUIET_MS, TimeUnit.MILLISECONDS));
		assertEquals(Collections.singleton("first"), names(replica)); //$NON-NLS-1$
	}

	@Test
	public void aReaderMustNotRefresh() throws Exception {
		final ESReplica replica = open();
		try {
			replica.<Void, ESException> read(model -> {
				replica.refresh();
				return null;
			});
			fail("would wait for itself"); //$NON-NLS-1$
		} catch (final IllegalStateException expected) {
			assertNull(replica.getProblem());
		}
	}

	@Test
	public void aFailingListenerHearsTheNextChange() throws Exception {
		options.setListener((replica, change) -> {
			heard.changed(replica, change);
			throw new IllegalStateException("a listener's bug"); //$NON-NLS-1$
		});
		open();
		for (int i = 0; i < 2; i++) {
			assertEquals(commit("element" + i), heard.next().getVersion().getIdentifier()); //$NON-NLS-1$
		}
	}
}
