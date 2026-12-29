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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESReplica;
import org.eclipse.emf.emfstore.client.ESReplicaIndex;
import org.eclipse.emf.emfstore.client.ESReplicaModel;
import org.eclipse.emf.emfstore.client.ESReplicaOptions;
import org.eclipse.emf.emfstore.client.ESReplicaView;
import org.eclipse.emf.emfstore.client.ESReplicaViewCache;
import org.eclipse.emf.emfstore.client.ESReplicaViewCacheOptions;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestType;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Tests the cache for views of a read-only replica. */
public class ReplicaViewCacheTest extends AbstractHttpSyncTest {

	private static final int COMMITS = 25;
	private static final int EDITS = 4;
	private static final int THREADS = 8;
	private static final long PLENTY = 1000000;

	private static final ESReplicaIndex<String, TestElement> BY_NAME = ESReplicaIndex.of(TestElement.class,
		TestElement::getName);

	/** All names. */
	private static final ESReplicaView<Void, String> NAMES = ESReplicaView.<Void, String> of("names", //$NON-NLS-1$
		(model, none) -> model.getAllModelElementsByClass(TestElement.class).stream()
			.map(element -> String.valueOf(element.getName())).sorted().collect(Collectors.joining(","))) //$NON-NLS-1$
		.dependingOn(TestElement.class);

	private ESReplicaOptions options;
	private ESReplica replica;
	private ESReplicaViewCache cache;

	@Override
	@Before
	public void before() {
		super.before();
		options = new ESReplicaOptions().setCollectMs(0).addIndex(BY_NAME);
	}

	@Override
	@After
	public void after() {
		if (replica != null) {
			replica.close();
		}
		super.after();
	}

	private void open() throws Exception {
		replica = getServer().openReplica(bob().getProjectSpace().getProjectId().getId(), "alice", PASSWORD, options, //$NON-NLS-1$
			new NullProgressMonitor());
		cache = replica.createViewCache(PLENTY);
		await("connected", replica::isConnected); //$NON-NLS-1$
	}

	private void commitAndWait() throws Exception {
		final int version = bob().commit().getIdentifier();
		if (replica == null) {
			return;
		}
		await("version " + version, () -> replica.getVersion().getIdentifier() == version); //$NON-NLS-1$
	}

	private void add(String name) throws Exception {
		bob().addElement(name);
		commitAndWait();
	}

	private static String details(ESReplicaModel model, String name) {
		return model.find(BY_NAME, name).stream().map(element -> element.getStrings() + " " //$NON-NLS-1$
			+ element.getContainedElements().size() + ' ' + element.getReferences().size() + ' '
			+ (element.getReference() == null ? null : element.getReference().getName()) + ' '
			+ element.getStringToStringMap().stream().map(entry -> entry.getKey() + '=' + entry.getValue()).sorted()
				.toList())
			.sorted().collect(Collectors.joining(";")); //$NON-NLS-1$
	}

	@Test
	public void computesAViewAgainOnlyIfItsElementsChanged() throws Exception {
		add("first"); //$NON-NLS-1$
		open();
		final ESReplicaView<Void, String> types = ESReplicaView
			.<Void, String> of("types", (model, none) -> "types: " //$NON-NLS-1$ //$NON-NLS-2$
				+ model.getAllModelElementsByClass(TestType.class).size())
			.dependingOn(TestType.class);
		final ESReplicaView<Void, Integer> version = ESReplicaView
			.<Void, Integer> of("version", (model, none) -> model.getVersion().getIdentifier()) //$NON-NLS-1$
			.withSize(value -> 1);
		assertEquals("first", cache.get(NAMES, null)); //$NON-NLS-1$
		assertSame(cache.get(NAMES, null), cache.get(NAMES, null));
		final String before = cache.get(types, null);
		assertEquals("types: 0", before); //$NON-NLS-1$
		assertEquals(replica.getVersion().getIdentifier(), cache.get(version, null).intValue());
		assertEquals(3, cache.getMisses());
		assertEquals(2, cache.getHits());

		add("second"); //$NON-NLS-1$
		assertEquals("first,second", cache.get(NAMES, null)); //$NON-NLS-1$
		assertSame("no element of its class changed", before, cache.get(types, null)); //$NON-NLS-1$
		assertEquals(replica.getVersion().getIdentifier(), cache.get(version, null).intValue());

		bob().edit(() -> bob().getProject().getModelElements().add(TestmodelFactory.eINSTANCE.createTestType()));
		commitAndWait();
		final long misses = cache.getMisses();
		assertEquals("types: 1", cache.get(types, null)); //$NON-NLS-1$
		assertEquals("first,second", cache.get(NAMES, null)); //$NON-NLS-1$
		assertEquals(misses + 1, cache.getMisses());
		cache.clear();
		assertEquals(0, cache.getEntries());
		assertEquals(0, cache.getBytes());
		assertEquals("types: 1", cache.get(types, null)); //$NON-NLS-1$
	}

	/** For an application, the entry of a map isn't an element, but part of one. */
	@Test
	public void theValueInAMapBelongsToItsElement() throws Exception {
		final ESReplicaIndex<String, TestElement> byValue = ESReplicaIndex.ofMany(TestElement.class,
			element -> element.getStringToStringMap().values());
		options.addIndex(byValue);
		final TestElement element = bob().addElement("first"); //$NON-NLS-1$
		bob().edit(() -> element.getStringToStringMap().put("key", "old")); //$NON-NLS-1$ //$NON-NLS-2$
		bob().commit();
		open();
		final ESReplicaView<String, String> details = ESReplicaView
			.<String, String> of("details", ReplicaViewCacheTest::details).dependingOn(TestElement.class); //$NON-NLS-1$
		assertTrue(cache.get(details, "first").contains("key=old")); //$NON-NLS-1$ //$NON-NLS-2$
		bob().edit(() -> element.getStringToStringMap().put("key", "new")); //$NON-NLS-1$ //$NON-NLS-2$
		commitAndWait();
		assertTrue(cache.get(details, "first").contains("key=new")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals(Integer.valueOf(1), replica.read(model -> model.find(byValue, "new").size())); //$NON-NLS-1$
		assertEquals(Integer.valueOf(0), replica.read(model -> model.find(byValue, "old").size())); //$NON-NLS-1$
	}

	/** The cache compares each cached result with a new one here. */
	@Test
	public void resultsAreRightAfterRandomEdits() throws Exception {
		followRandomEdits();
	}

	@Test
	public void resultsOfTwoCopiesAreRightAfterRandomEdits() throws Exception {
		options.setTwoCopies(true);
		followRandomEdits();
	}

	private void followRandomEdits() throws Exception {
		final TestElement withMap = TestmodelFactory.eINSTANCE.createTestElement();
		withMap.setName("with a map"); //$NON-NLS-1$
		bob().edit(() -> bob().getProject().getModelElements().add(withMap));
		bob().edit(() -> withMap.getStringToStringMap().put("key", "value")); //$NON-NLS-1$ //$NON-NLS-2$
		bob().commit();
		open();
		cache.setCheckResults(true);
		final ESReplicaView<String, String> details = ESReplicaView
			.<String, String> of("details", ReplicaViewCacheTest::details).dependingOn(TestElement.class); //$NON-NLS-1$
		final Random random = new Random(2);
		for (int i = 0; i < 2 * COMMITS; i++) {
			for (int edit = 0; edit < (i % 2 == 0 ? 0 : EDITS); edit++) {
				bob().edit(() -> {
					ReplicaTest.edit(bob(), random);
					return null;
				});
			}
			if (i % 2 == 0 && bob().getProject().contains(withMap)) {
				// only the map changes
				bob().edit(() -> withMap.getStringToStringMap().put("key", "value" + random.nextInt())); //$NON-NLS-1$ //$NON-NLS-2$
			}
			if (!bob().hasLocalChanges()) {
				continue;
			}
			commitAndWait();
			for (int round = 0; round < 2; round++) {
				for (final String name : replica.read(model -> model.getAllModelElementsByClass(TestElement.class).stream()
					.map(TestElement::getName).filter(name -> name != null).collect(Collectors.toSet()))) {
					assertEquals(replica.read(model -> details(model, name)), cache.get(details, name));
				}
				cache.get(NAMES, null);
			}
		}
		assertTrue(cache.getHits() > COMMITS);
	}

	/** Once a reader has seen a version, the cache doesn't return an older one. */
	@Test
	public void readersNeverGoBack() throws Exception {
		readDuringUpdates();
	}

	@Test
	public void readersOfTwoCopiesNeverGoBack() throws Exception {
		options.setTwoCopies(true);
		readDuringUpdates();
	}

	private void readDuringUpdates() throws Exception {
		final TestElement element = bob().addElement("0"); //$NON-NLS-1$
		bob().commit();
		open();
		final AtomicBoolean done = new AtomicBoolean();
		final ExecutorService readers = Executors.newFixedThreadPool(THREADS);
		final List<Future<Void>> results = new ArrayList<Future<Void>>();
		try {
			for (int i = 0; i < THREADS; i++) {
				results.add(readers.submit(() -> {
					int last = 0;
					while (!done.get()) {
						final int direct = Integer.parseInt(replica.read(model -> NAMES.getRenderer().render(model, null)));
						final int cached = Integer.parseInt(cache.get(NAMES, null));
						assertTrue(last + " " + direct + " " + cached, last <= direct && direct <= cached); //$NON-NLS-1$ //$NON-NLS-2$
						last = cached;
					}
					return null;
				}));
			}
			for (int i = 1; i <= COMMITS; i++) {
				final String name = String.valueOf(i);
				bob().edit(() -> {
					element.setName(name);
					return null;
				});
				commitAndWait();
				assertEquals(name, cache.get(NAMES, null));
			}
		} finally {
			done.set(true);
			readers.shutdown();
		}
		for (final Future<Void> result : results) {
			result.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
		}
		assertTrue(cache.getHits() > cache.getMisses());
	}

	@Test
	public void manyReadersComputeAViewOnce() throws Exception {
		add("first"); //$NON-NLS-1$
		open();
		final CountDownLatch goOn = new CountDownLatch(1);
		final AtomicInteger computed = new AtomicInteger();
		final ESReplicaView<String, String> slow = ESReplicaView.of("slow", (model, parameter) -> { //$NON-NLS-1$
			computed.incrementAndGet();
			awaitLatch(goOn);
			return parameter + model.getAllModelElements().size();
		});
		final ExecutorService readers = Executors.newFixedThreadPool(THREADS);
		try {
			final List<Future<String>> results = new ArrayList<Future<String>>();
			for (int i = 0; i < THREADS; i++) {
				results.add(readers.submit(() -> cache.get(slow, "size "))); //$NON-NLS-1$
			}
			await("begun", () -> computed.get() == 1); //$NON-NLS-1$
			goOn.countDown();
			for (final Future<String> result : results) {
				assertEquals("size 1", result.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
			}
		} finally {
			goOn.countDown();
			readers.shutdown();
		}
		assertEquals(1, computed.get());
		assertEquals(1, cache.getMisses());
		assertEquals(THREADS - 1, cache.getHits());
	}

	private static void awaitLatch(CountDownLatch latch) {
		try {
			assertTrue(latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
		} catch (final InterruptedException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/** A result that was begun before an update and is stored after it must not be used. */
	@Test
	public void aLateResultIsNotUsed() throws Exception {
		options.setTwoCopies(true);
		add("first"); //$NON-NLS-1$
		open();
		final CountDownLatch begun = new CountDownLatch(1);
		final CountDownLatch goOn = new CountDownLatch(1);
		final ESReplicaView<Void, String> slow = ESReplicaView.<Void, String> of("slow", (model, none) -> { //$NON-NLS-1$
			final String names = NAMES.getRenderer().render(model, null);
			begun.countDown();
			awaitLatch(goOn);
			return names;
		}).dependingOn(TestElement.class);
		final ExecutorService reader = Executors.newFixedThreadPool(2);
		try {
			final Future<String> early = reader.submit(() -> cache.get(slow, null));
			awaitLatch(begun);
			add("second"); //$NON-NLS-1$
			// waits for the first one, but doesn't use its result
			final Future<String> later = reader.submit(() -> cache.get(slow, null));
			Thread.sleep(100);
			goOn.countDown();
			assertEquals("first", early.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
			assertEquals("first,second", later.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
		} finally {
			goOn.countDown();
			reader.shutdown();
		}
		assertEquals("first,second", cache.get(slow, null)); //$NON-NLS-1$
	}

	@Test
	public void aReaderGetsTheVersionThatItReads() throws Exception {
		options.setTwoCopies(true);
		add("first"); //$NON-NLS-1$
		open();
		final CountDownLatch begun = new CountDownLatch(1);
		final CountDownLatch goOn = new CountDownLatch(1);
		final ExecutorService reader = Executors.newSingleThreadExecutor();
		try {
			final Future<String> old = reader.submit(() -> replica.read(model -> {
				begun.countDown();
				awaitLatch(goOn);
				return cache.get(NAMES, null) + ' ' + cache.get(NAMES, null);
			}));
			awaitLatch(begun);
			add("second"); //$NON-NLS-1$
			assertEquals("first,second", cache.get(NAMES, null)); //$NON-NLS-1$
			goOn.countDown();
			assertEquals("first first", old.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
		} finally {
			goOn.countDown();
			reader.shutdown();
		}
		final long misses = cache.getMisses();
		assertEquals("first,second", cache.get(NAMES, null)); //$NON-NLS-1$
		assertEquals("the older result didn't replace the newer one", misses, cache.getMisses()); //$NON-NLS-1$
	}

	@Test
	public void aModelThatIsLoadedAgainMakesAllResultsOld() throws Exception {
		add("right"); //$NON-NLS-1$
		open();
		replica.read(model -> {
			model.getAllModelElementsByClass(TestElement.class).iterator().next().setName("wrong"); //$NON-NLS-1$
			return cache.get(NAMES, null);
		});
		await("right again", () -> "right".equals(cache.get(NAMES, null))); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void dropsWhatWasNotUsedForLongest() throws Exception {
		open();
		final int size = 1000;
		final ESReplicaView<Integer, byte[]> bytes = ESReplicaView.of("bytes", (model, length) -> new byte[length]); //$NON-NLS-1$
		cache = replica.createViewCache(5L * size);
		final byte[] first = cache.get(bytes, size);
		cache.get(bytes, size + 1);
		cache.get(bytes, size + 2);
		assertSame(first, cache.get(bytes, size));
		cache.get(bytes, size + 3);
		cache.get(bytes, size + 4);
		assertEquals(4, cache.getEntries());
		assertTrue("bytes: " + cache.getBytes(), cache.getBytes() > 4 * size && cache.getBytes() <= 5 * size); //$NON-NLS-1$
		assertSame(first, cache.get(bytes, size));
		final long misses = cache.getMisses();
		cache.get(bytes, size + 1);
		assertEquals(misses + 1, cache.getMisses());
		// larger than the whole cache
		final int entries = cache.getEntries();
		assertEquals(9 * size, cache.get(bytes, 9 * size).length);
		assertEquals(entries, cache.getEntries());
	}

	@Test
	public void refusesResultsOfUnknownSize() throws Exception {
		open();
		final ESReplicaView<Void, List<String>> list = ESReplicaView.of("list", (model, none) -> List.of("a", "b")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		assertRefused("withSize", () -> cache.get(list, null)); //$NON-NLS-1$
		assertEquals(2, cache.get(list.withSize(value -> 2L * value.size()), null).size());
		assertNull(cache.get(ESReplicaView.of("nothing", (model, none) -> null), null)); //$NON-NLS-1$
	}

	@Test
	public void refusesElementsThatAViewDoesNotDependOn() throws Exception {
		add("first"); //$NON-NLS-1$
		open();
		final List<ESReplicaView.Renderer<Void, String>> wrong = List.of(
			(model, none) -> "" + model.getAllModelElementsByClass(TestElement.class).size(), //$NON-NLS-1$
			(model, none) -> "" + model.getAllModelElementsByClass(EObject.class).size(), //$NON-NLS-1$
			(model, none) -> "" + model.getAllModelElements().size(), //$NON-NLS-1$
			(model, none) -> "" + model.getModelElements().size(), //$NON-NLS-1$
			(model, none) -> "" + model.find(BY_NAME, "first").size(), //$NON-NLS-1$ //$NON-NLS-2$
			(model, none) -> cache.get(NAMES, null));
		for (final ESReplicaView.Renderer<Void, String> renderer : wrong) {
			assertRefused("dependingOn", //$NON-NLS-1$
				() -> cache.get(ESReplicaView.of("wrong", renderer).dependingOn(TestType.class), null)); //$NON-NLS-1$
			cache.get(ESReplicaView.of("whole model", renderer), null); //$NON-NLS-1$
		}
		assertRefused("version", () -> cache.get(ESReplicaView //$NON-NLS-1$
			.<Void, String> of("wrong", (model, none) -> "" + model.getVersion()).dependingOn(TestElement.class), null)); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/** Elements that are reached through a reference can't be checked on the way, but by comparing results. */
	@Test
	public void theCheckFindsAMissingClass() throws Exception {
		final TestElement element = bob().addElement("first"); //$NON-NLS-1$
		bob().commit();
		open();
		final AtomicInteger calls = new AtomicInteger();
		final ESReplicaView<Void, String> wrong = ESReplicaView.<Void, String> of("wrong", (model, none) -> { //$NON-NLS-1$
			calls.incrementAndGet();
			return replica.read(any -> any.getAllModelElementsByClass(TestElement.class).iterator().next().getName());
		}).dependingOn(TestType.class);
		assertEquals("first", cache.get(wrong, null)); //$NON-NLS-1$
		bob().edit(() -> {
			element.setName("second"); //$NON-NLS-1$
			return null;
		});
		commitAndWait();
		assertEquals("an old result", "first", cache.get(wrong, null)); //$NON-NLS-1$ //$NON-NLS-2$
		cache.setCheckResults(true);
		assertRefused("depends on more", () -> cache.get(wrong, null)); //$NON-NLS-1$
		assertEquals(2, calls.get());
	}

	@Test
	public void aViewThatFailsIsTriedAgain() throws Exception {
		open();
		final AtomicBoolean fails = new AtomicBoolean(true);
		final ESReplicaView<Void, String> view = ESReplicaView.of("fails", (model, none) -> { //$NON-NLS-1$
			if (fails.get()) {
				throw new IllegalArgumentException("a bug"); //$NON-NLS-1$
			}
			return "right"; //$NON-NLS-1$
		});
		try {
			cache.get(view, null);
			fail("the view failed"); //$NON-NLS-1$
		} catch (final IllegalArgumentException expected) {
			assertEquals("a bug", expected.getMessage()); //$NON-NLS-1$
		}
		fails.set(false);
		assertEquals("right", cache.get(view, null)); //$NON-NLS-1$
		assertFalse(cache.getBytes() == 0);
	}

	/** An update may be waiting for the reader, and the one who computes the view for that update. */
	@Test
	public void aReaderDoesNotWaitForAnotherOne() throws Exception {
		add("first"); //$NON-NLS-1$
		open();
		final CountDownLatch begun = new CountDownLatch(1);
		final CountDownLatch goOn = new CountDownLatch(1);
		final AtomicBoolean waits = new AtomicBoolean(true);
		final ESReplicaView<Void, String> slow = ESReplicaView.of("slow", (model, none) -> { //$NON-NLS-1$
			if (waits.getAndSet(false)) {
				begun.countDown();
				awaitLatch(goOn);
			}
			return "size " + model.getAllModelElements().size(); //$NON-NLS-1$
		});
		final ExecutorService readers = Executors.newFixedThreadPool(2);
		try {
			final Future<String> outside = readers.submit(() -> cache.get(slow, null));
			awaitLatch(begun);
			final Future<String> within = readers.submit(() -> replica.read(model -> cache.get(slow, null)));
			assertEquals("size 1", within.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
			assertFalse(outside.isDone());
			goOn.countDown();
			assertEquals("size 1", outside.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
		} finally {
			goOn.countDown();
			readers.shutdown();
		}
		final long misses = cache.getMisses();
		assertEquals("size 1", cache.get(slow, null)); //$NON-NLS-1$
		assertEquals(misses, cache.getMisses());
	}

	@Test
	public void anErrorOfAViewReachesAllWhoWait() throws Exception {
		open();
		final CountDownLatch begun = new CountDownLatch(1);
		final CountDownLatch goOn = new CountDownLatch(1);
		final ESReplicaView<Void, String> view = ESReplicaView.of("error", (model, none) -> { //$NON-NLS-1$
			begun.countDown();
			awaitLatch(goOn);
			throw new StackOverflowError("too deep"); //$NON-NLS-1$
		});
		final ExecutorService readers = Executors.newFixedThreadPool(2);
		try {
			final List<Future<String>> results = new ArrayList<Future<String>>();
			results.add(readers.submit(() -> cache.get(view, null)));
			awaitLatch(begun);
			results.add(readers.submit(() -> cache.get(view, null)));
			goOn.countDown();
			for (final Future<String> result : results) {
				try {
					result.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
					fail("the view failed"); //$NON-NLS-1$
				} catch (final ExecutionException expected) {
					assertEquals(StackOverflowError.class, expected.getCause().getClass());
				}
			}
		} finally {
			goOn.countDown();
			readers.shutdown();
		}
		assertEquals(0, cache.getEntries());
	}

	@Test
	public void limitsTheNumberOfResults() throws Exception {
		open();
		// the size of a list isn't known, and doesn't have to be
		final ESReplicaView<Integer, List<Integer>> lists = ESReplicaView.of("lists", (model, number) -> List.of(number)); //$NON-NLS-1$
		cache = replica.createViewCache(new ESReplicaViewCacheOptions().setMaxEntries(3));
		final List<Integer> first = cache.get(lists, 1);
		cache.get(lists, 2);
		cache.get(lists, 3);
		assertEquals(0, cache.getEvictions());
		assertSame(first, cache.get(lists, 1));
		cache.get(lists, 4);
		assertEquals(3, cache.getEntries());
		assertEquals(1, cache.getEvictions());
		assertSame(first, cache.get(lists, 1));
		final long misses = cache.getMisses();
		cache.get(lists, 2);
		assertEquals("2 was not used for the longest time", misses + 1, cache.getMisses()); //$NON-NLS-1$
	}

	@Test
	public void dropsWhatNobodyAsksFor() throws Exception {
		add("first"); //$NON-NLS-1$
		open();
		cache = replica.createViewCache(new ESReplicaViewCacheOptions().setExpireAfterAccess(Duration.ofMillis(200)));
		cache.get(NAMES, null);
		assertEquals(1, cache.getEntries());
		await("dropped", () -> cache.getEntries() == 0); //$NON-NLS-1$
		assertEquals(0, cache.getBytes());
		assertEquals(1, cache.getEvictions());
		assertEquals("first", cache.get(NAMES, null)); //$NON-NLS-1$
	}

	@Test
	public void computesAViewAgainAfterSomeTime() throws Exception {
		open();
		final AtomicInteger computed = new AtomicInteger();
		final ESReplicaView<Void, String> counts = ESReplicaView.of("counts", //$NON-NLS-1$
			(model, none) -> "" + computed.incrementAndGet()); //$NON-NLS-1$
		cache = replica
			.createViewCache(new ESReplicaViewCacheOptions().setMaxBytes(PLENTY).setExpireAfterWrite(Duration.ofMillis(200)));
		assertEquals("1", cache.get(counts, null)); //$NON-NLS-1$
		// asking for it doesn't keep it
		await("computed again", () -> "2".equals(cache.get(counts, null))); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	public void resultsAreRightWithAllOptions() throws Exception {
		add("first"); //$NON-NLS-1$
		open();
		cache = replica.createViewCache(new ESReplicaViewCacheOptions().setMaxBytes(PLENTY).setSoftValues(true)
			.setExpireAfterAccess(Duration.ofHours(1)).setExpireAfterWrite(Duration.ofHours(1)));
		assertEquals("first", cache.get(NAMES, null)); //$NON-NLS-1$
		assertEquals("first", replica.read(model -> cache.get(NAMES, null))); //$NON-NLS-1$
		assertEquals(1, cache.getMisses());
		add("second"); //$NON-NLS-1$
		assertEquals("first,second", replica.read(model -> cache.get(NAMES, null))); //$NON-NLS-1$
		assertEquals("first,second", cache.get(NAMES, null)); //$NON-NLS-1$
		assertEquals(2, cache.getMisses());
		assertEquals(1, cache.getEntries());
		cache.clear();
		assertEquals(0, cache.getEntries());
	}

	@Test
	public void keepsNothingWithoutMemory() throws Exception {
		add("first"); //$NON-NLS-1$
		open();
		cache = replica.createViewCache(0);
		assertEquals("first", cache.get(NAMES, null)); //$NON-NLS-1$
		assertEquals("first", cache.get(NAMES, null)); //$NON-NLS-1$
		assertEquals(2, cache.getMisses());
		assertEquals(0, cache.getEntries());
	}

	@Test
	public void refusesOptionsThatMakeNoSense() throws Exception {
		open();
		final List<Runnable> wrong = List.of(
			() -> replica.createViewCache(new ESReplicaViewCacheOptions()),
			() -> replica.createViewCache(new ESReplicaViewCacheOptions().setMaxBytes(1).setMaxEntries(1)),
			() -> replica.createViewCache(-1),
			() -> new ESReplicaViewCacheOptions().setMaxEntries(-1),
			() -> new ESReplicaViewCacheOptions().setExpireAfterAccess(Duration.ZERO),
			() -> new ESReplicaViewCacheOptions().setExpireAfterWrite(Duration.ofSeconds(-1)));
		for (final Runnable call : wrong) {
			try {
				call.run();
			} catch (final IllegalArgumentException expected) {
				continue;
			}
			fail("not refused: " + wrong.indexOf(call)); //$NON-NLS-1$
		}
	}

	private static void assertRefused(String message, Runnable call) {
		try {
			call.run();
		} catch (final IllegalStateException expected) {
			assertTrue(expected.getMessage(), expected.getMessage().contains(message));
			return;
		}
		fail("not refused: " + message); //$NON-NLS-1$
	}
}
