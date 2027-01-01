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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.emfstore.client.callbacks.ESUpdateCallback;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.connection.ServerKeyStoreManager;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdToEObjectMapping;
import org.eclipse.emf.emfstore.server.ESConflict;
import org.eclipse.emf.emfstore.server.ESConflictSet;
import org.eclipse.emf.emfstore.server.model.ESChangePackage;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.eclipse.emf.emfstore.test.model.TestmodelPackage;
import org.eclipse.emf.emfstore.test.model.TestType;
import org.eclipse.emf.emfstore.test.model.TypeWithFeatureMapContainment;
import org.eclipse.emf.emfstore.test.model.TypeWithFeatureMapNonContainment;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

/**
 * Runs the web client in web/client in Node.js while a desktop client commits random changes, and compares each version
 * of the web client's copy with the project.
 */
public class WebClientTest extends AbstractAdministrationTest {

	private static final String CLIENT = "emfstore.web.client";
	private static final String REQUIRED = "EMFSTORE_WEB_CLIENT_REQUIRED";
	private static final TestmodelFactory FACTORY = TestmodelFactory.eINSTANCE;
	private static final EReference[] CONTAINMENTS = { TestmodelPackage.Literals.TEST_ELEMENT__CONTAINED_ELEMENTS,
		TestmodelPackage.Literals.TEST_ELEMENT__CONTAINED_ELEMENTS2,
		TestmodelPackage.Literals.TEST_ELEMENT__CONTAINED_ELEMENT,
		TestmodelPackage.Literals.TEST_ELEMENT__CONTAINED_ELEMENTS_NO_OPPOSITE,
		TestmodelPackage.Literals.TEST_ELEMENT__CONTAINED_ELEMENT_NO_OPPOSITE,
		TestmodelPackage.Literals.TEST_ELEMENT__FEATURE_MAP_REFERENCES1,
		TestmodelPackage.Literals.TEST_ELEMENT__FEATURE_MAP_REFERENCES2 };

	private final BlockingQueue<String> lines = new LinkedBlockingQueue<String>();
	private final List<String> history = new ArrayList<String>();
	private Process process;
	private ESLocalProject project;

	@Override
	@Before
	public void before() throws Exception {
		System.setProperty(ServerConfiguration.WEB_PORT, "0");
		// for a follower that runs in a browser
		System.setProperty(ServerConfiguration.WEB_ORIGINS, "http://localhost:18999");
		super.before();
	}

	@Override
	@After
	public void after() throws Exception {
		if (process != null) {
			process.destroy();
		}
		System.clearProperty(ServerConfiguration.WEB_PORT);
		System.clearProperty(ServerConfiguration.WEB_ORIGINS);
		super.after();
	}

	private void startWebClient() throws Exception {
		startWebClient(System.getProperty("emfstore.web.follower", "test/follow.ts"));
	}

	private void startWebClient(String program) throws Exception {
		// the variants of the test run leave it out
		Assume.assumeTrue(System.getProperty(CLIENT) != null);
		final File client = new File(System.getProperty(CLIENT));
		if (!new File(client, "node_modules").isDirectory()) {
			assertTrue("Run npm ci in " + client, System.getenv(REQUIRED) == null);
			Assume.assumeTrue("Run npm ci in web/client for this test", false);
		}
		final Path certificate = temp.resolve("certificate.pem");
		Files.writeString(certificate, "-----BEGIN CERTIFICATE-----\n" + java.util.Base64.getMimeEncoder()
			.encodeToString(ServerKeyStoreManager.getInstance().getServerCertificate().getEncoded())
			+ "\n-----END CERTIFICATE-----\n");
		final ProcessBuilder builder = new ProcessBuilder("node", program,
			"https://localhost:" + EMFStoreController.getInstance().getWebServer().getPort(),
			projectId(project).getId(), temp.toString()).directory(client).redirectErrorStream(true);
		builder.environment().put("NODE_EXTRA_CA_CERTS", certificate.toString());
		builder.environment().put("EMFSTORE_USER", ServerUtil.superUser());
		builder.environment().put("EMFSTORE_PASSWORD",
			Files.readString(passwordFile().toPath(), StandardCharsets.US_ASCII).trim());
		process = builder.start();
		final Thread reader = new Thread(() -> {
			try (BufferedReader in = new BufferedReader(
				new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
				for (String line = in.readLine(); line != null; line = in.readLine()) {
					lines.add(line);
				}
			} catch (final java.io.IOException ex) {
				// the process was stopped
			}
			lines.add("the web client ended");
		});
		reader.setDaemon(true);
		reader.start();
	}

	private String next() throws InterruptedException {
		final String line = lines.poll(60, TimeUnit.SECONDS);
		history.add(line);
		return line;
	}

	/** Waits until the web client has the desktop client's version, and compares both copies. */
	private void assertSame(boolean mayReload) throws Exception {
		final int version = project.getBaseVersion().getIdentifier();
		String line = next();
		while (line != null && line.startsWith("version ") && !line.startsWith("version " + version + ' ')) {
			line = next();
		}
		if (line == null || !line.startsWith("version " + version + ' ')) {
			// an error has more lines
			Thread.sleep(500);
			lines.drainTo(history);
			fail(String.join("\n", history));
		}
		assertTrue(line, line.endsWith(" ok"));
		if (!mayReload && !line.contains("changed")) {
			Thread.sleep(500);
			lines.drainTo(history);
			fail(String.join("\n", history));
		}
		assertSameContents(version);
	}

	private void assertSameContents(int version) throws Exception {
		final Project expected = ((ESLocalProjectImpl) project).toInternalAPI().getProject();
		final Project actual = load(temp.resolve(version + ".xmi"));
		if (ModelUtil.computeChecksum(expected) != ModelUtil.computeChecksum(actual)) {
			// only the lines that differ
			final List<String> wanted = List.of(describe(expected).split("\n(?=_)"));
			final List<String> found = List.of(describe(actual).split("\n(?=_)"));
			assertEquals(wanted.stream().filter(each -> !found.contains(each)).collect(Collectors.joining("\n")),
				found.stream().filter(each -> !wanted.contains(each)).collect(Collectors.joining("\n")));
			fail("The checksums of version " + version + " differ");
		}
	}

	private static Project load(Path file) throws Exception {
		final XMLResource resource = new XMIResourceImpl(URI.createFileURI(file.toString()));
		new ResourceSetImpl().getResources().add(resource);
		resource.load(null);
		final Map<EObject, String> ids = new HashMap<EObject, String>();
		final Map<String, EObject> elements = new HashMap<String, EObject>();
		final TreeIterator<EObject> contents = resource.getAllContents();
		while (contents.hasNext()) {
			final EObject element = contents.next();
			assertTrue("no id: " + element.eClass().getName(), resource.getID(element) != null);
			ids.put(element, resource.getID(element));
			elements.put(resource.getID(element), element);
		}
		final Project result = ModelFactory.eINSTANCE.createProject();
		result.getModelElements().addAll(resource.getContents());
		result.initMapping(ids, elements);
		return result;
	}

	/* each element with its values, in the order of the ids */
	private static String describe(Project project) {
		final Map<String, String> result = new java.util.TreeMap<String, String>();
		final TreeIterator<EObject> contents = project.eAllContents();
		while (contents.hasNext()) {
			final EObject element = contents.next();
			final StringBuilder text = new StringBuilder(element.eClass().getName());
			element.eClass().getEAllStructuralFeatures().stream().filter(element::eIsSet)
				.forEach(feature -> text.append("\n    ").append(feature.getName()).append(": ")
					.append(name(project, element.eGet(feature))));
			result.put(name(project, element), text.toString());
		}
		final StringBuilder all = new StringBuilder();
		result.forEach((id, text) -> all.append(id).append(' ').append(text).append('\n'));
		return all.toString();
	}

	private static String name(Project project, Object value) {
		if (value instanceof Collection) {
			return ((Collection<?>) value).stream().map(each -> name(project, each)).toList().toString();
		} else if (value instanceof org.eclipse.emf.ecore.util.FeatureMap.Entry) {
			final org.eclipse.emf.ecore.util.FeatureMap.Entry entry = (org.eclipse.emf.ecore.util.FeatureMap.Entry) value;
			return entry.getEStructuralFeature().getName() + '=' + name(project, entry.getValue());
		} else if (value instanceof EObject && !(value instanceof Project)) {
			final ModelElementId id = project.getModelElementId((EObject) value);
			return id == null ? EcoreUtil.getURI((EObject) value).toString() : id.getId();
		}
		return value instanceof Project ? "project" : String.valueOf(value);
	}

	/**
	 * After each of many random commits, the web client's copy has the same elements, values and orders as the project.
	 */
	@Test
	public void theWebClientFollowsRandomChanges() throws Exception {
		final long seed = Long.getLong("emfstore.web.seed", 1);
		final Random random = new Random(seed);
		project = share("followed");
		change(random, 60);
		project.commit(new NullProgressMonitor());
		startWebClient();
		assertSame(true);
		for (int commit = 0; commit < Integer.getInteger("emfstore.web.commits", 80); commit++) {
			// sometimes several versions at once
			for (int version = random.nextInt(3); version >= 0; version--) {
				change(random, 1 + random.nextInt(12));
				if (project.hasUncommitedChanges()) {
					project.commit(new NullProgressMonitor());
				}
			}
			final int before = history.size();
			try {
				if (!history.get(before - 1).startsWith("version " + project.getBaseVersion().getIdentifier() + ' ')) {
					assertSame(false);
				}
			} catch (final AssertionError ex) {
				throw new AssertionError("Commit " + commit + " with seed " + seed + ": " + ex.getMessage(), ex);
			}
		}
	}

	/** Sessions end with the server. The web client goes on trying while it is away, and then asks for a login. */
	@Test
	public void theWebClientOutlivesARestartOfTheServer() throws Exception {
		project = share("followed");
		commitElement(project);
		startWebClient();
		assertSame(true);
		final String port = String.valueOf(EMFStoreController.getInstance().getWebServer().getPort());
		ServerUtil.stopServer();
		assertTrue(next().startsWith("error goes on"));
		System.setProperty(ServerConfiguration.WEB_PORT, port);
		start();
		String line = next();
		while (line != null && !line.startsWith("error ends")) {
			line = next();
		}
		assertTrue(history.toString(), line != null && line.contains("ServerError"));
	}

	/** The web client says that a project was deleted. */
	@Test
	public void theWebClientNoticesTheDeletionOfTheProject() throws Exception {
		project = share("followed");
		commitElement(project);
		startWebClient();
		assertSame(true);
		// the stream opens after the first version was written
		commitElement(project);
		assertSame(false);
		remote().delete(admin, new NullProgressMonitor());
		assertEquals("deleted", next());
	}

	/** Has the editor do something, and returns its answer. */
	private String tell(String command) throws Exception {
		history.add("> " + command);
		process.getOutputStream().write((command + '\n').getBytes(StandardCharsets.UTF_8));
		process.getOutputStream().flush();
		final String answer = next();
		if (answer == null || !answer.startsWith("done ") || !answer.endsWith(" ok")) {
			Thread.sleep(500);
			lines.drainTo(history);
			fail(String.join("\n", history.subList(Math.max(0, history.size() - 40), history.size())));
		}
		return answer;
	}

	private void updateDesktop() throws Exception {
		project.update(ESVersionSpec.FACTORY.createHEAD(), new ESUpdateCallback() {
			public void noChangesOnServer() {
				// fine
			}

			public boolean inspectChanges(ESLocalProject updated, List<ESChangePackage> changes,
				ESModelElementIdToEObjectMapping idToEObjectMapping) {
				return true;
			}

			public boolean conflictOccurred(ESConflictSet conflicts, IProgressMonitor monitor) {
				for (final ESConflict conflict : conflicts.getConflicts()) {
					conflict.keepLocal();
				}
				return true;
			}
		}, new NullProgressMonitor());
	}

	/**
	 * A web client and a desktop client edit the same project at the same time. After each round both have the same
	 * elements, values and orders. The desktop client compares checksums with the server in each update, too.
	 */
	@Test
	public void webAndDesktopClientsEditTheSameProject() throws Exception {
		final long seed = Long.getLong("emfstore.web.seed", 1);
		final Random random = new Random(seed);
		project = share("edited");
		change(random, 60);
		project.commit(new NullProgressMonitor());
		startWebClient(System.getProperty("emfstore.web.editor", "test/editor.ts"));
		assertEquals("ready", next());
		for (int round = 0; round < Integer.getInteger("emfstore.web.rounds", 60); round++) {
			try {
				editOnce(random);
			} catch (final AssertionError ex) {
				throw new AssertionError("Round " + round + " with seed " + seed + ", which ended with "
					+ history.subList(Math.max(0, history.size() - 12), history.size()) + ": " + ex.getMessage(), ex);
			}
		}
	}

	private void editOnce(Random random) throws Exception {
		tell("edit " + random.nextInt(1000000) + ' ' + random.nextInt(10));
		if (random.nextInt(4) == 0) {
			tell("revert " + random.nextInt(1000000) + ' ' + random.nextInt(10));
		}
		reopenSometimes(random);
		if (random.nextBoolean()) {
			// the web client has to merge
			change(random, 1 + random.nextInt(8));
			if (project.hasUncommitedChanges()) {
				project.commit(new NullProgressMonitor());
			}
		}
		final int kind = random.nextInt(8);
		if (kind == 0) {
			assertTrue(tell("discard").contains(" same "));
		} else if (kind == 2) {
			assertTrue(tell("update").contains(" same "));
		} else {
			if (kind == 3) {
				if (random.nextInt(3) == 0) {
					tell("lose");
					reopenSometimes(random);
				}
				tell("merge");
				reopenSometimes(random);
				tell("revert " + random.nextInt(1000000) + ' ' + random.nextInt(6));
				tell("edit " + random.nextInt(1000000) + ' ' + random.nextInt(3));
			}
			if (kind == 1) {
				tell("lose");
				reopenSometimes(random);
				tell("edit " + random.nextInt(1000000) + ' ' + random.nextInt(3));
				reopenSometimes(random);
			}
			final int during = random.nextInt(3) == 0 ? 1 + random.nextInt(5) : 0;
			assertTrue(tell("commit " + random.nextInt(1000000) + ' ' + during).contains(" same "));
		}
		final int version = Integer.parseInt(history.get(history.size() - 1).split(" ")[1]);
		if (!project.hasUncommitedChanges() && random.nextBoolean()) {
			updateDesktop();
			assertEquals(version, project.getBaseVersion().getIdentifier());
			assertSameContents(version);
		} else {
			// the desktop client has to merge
			change(random, 1 + random.nextInt(8));
		}
		updateDesktop();
		if (project.hasUncommitedChanges()) {
			project.commit(new NullProgressMonitor());
		}
		assertTrue(tell("refresh").startsWith("done " + project.getBaseVersion().getIdentifier() + " same"));
		assertSameContents(project.getBaseVersion().getIdentifier());
	}

	/* the page is closed, and opened again without a connection */
	private void reopenSometimes(Random random) throws Exception {
		if (random.nextInt(3) == 0) {
			tell("reopen " + random.nextInt(1000000) + ' ' + random.nextInt(6));
		}
	}

	// ---- random changes

	private void change(Random random, int steps) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				for (int step = 0; step < steps; step++) {
					change(random);
				}
				return null;
			}
		});
	}

	private void change(Random random) {
		final List<TestElement> elements = all(TestElement.class);
		final String text = "v" + random.nextInt(1000) + (random.nextInt(4) == 0 ? " <&\"\n\u00e4\ud83d\ude00" : "");
		final int kind = random.nextInt(24);
		if (elements.size() < 5 || kind < 4) {
			final TestElement created = FACTORY.createTestElement();
			created.setName(text);
			if (random.nextInt(3) == 0) {
				created.getContainedElements().add(FACTORY.createTestElement());
			}
			place(random, created, elements);
			return;
		}
		final TestElement element = pick(random, elements);
		final TestElement other = pick(random, elements);
		switch (kind) {
		case 4:
			place(random, element, elements);
			break;
		case 5:
			if (elements.size() > 30) {
				EcoreUtil.delete(element, true);
			}
			break;
		case 6:
			element.setDescription(random.nextInt(4) == 0 ? null : text);
			break;
		case 7:
			element.getStrings().add(random.nextInt(element.getStrings().size() + 1), text);
			break;
		case 8:
			shuffle(random, element.getStrings());
			break;
		case 9:
			element.setReference(random.nextInt(4) == 0 ? null : other);
			break;
		case 10:
			element.getReferences().add(other);
			break;
		case 11:
			shuffle(random, element.getReferences());
			break;
		case 12:
			element.setNonContained_NTo1(random.nextInt(4) == 0 ? null : other);
			break;
		case 13:
			element.getNonContained_1ToN().add(other);
			break;
		case 14:
			// EMF loads such a list in another order if the element refers to itself
			if (other != element) {
				element.getNonContained_NToM().add(other);
			}
			break;
		case 15:
			if (other != element) {
				other.getNonContained_MToN().add(element);
			}
			break;
		case 16:
			shuffle(random, random.nextBoolean() ? element.getNonContained_NToM() : element.getNonContained_1ToN());
			break;
		case 17:
			shuffle(random, element.getContainedElements());
			break;
		case 18:
			shuffle(random, element.getFeatureMapEntries());
			break;
		case 19:
			element.getStringToStringMap().put("k" + random.nextInt(5), text);
			break;
		case 20:
			element.getElementToStringMap().put(other, text);
			break;
		case 21:
			element.getStringToStringMap().removeKey("k" + random.nextInt(5));
			break;
		case 22:
			changeContainmentMap(random, text);
			break;
		default:
			changeReferenceMap(random, text);
			break;
		}
	}

	private void changeContainmentMap(Random random, String text) {
		final List<TypeWithFeatureMapContainment> maps = all(TypeWithFeatureMapContainment.class);
		if (maps.size() < 3) {
			maps.add(FACTORY.createTypeWithFeatureMapContainment());
			project.getModelElements().add(maps.get(maps.size() - 1));
		}
		final TypeWithFeatureMapContainment map = pick(random, maps);
		final TestType value = FACTORY.createTestType();
		value.setName(text);
		(random.nextBoolean() ? map.getFirstKeyContainment() : map.getSecondKeyContainment()).add(value);
		shuffle(random, map.getMapContainment());
	}

	private void changeReferenceMap(Random random, String text) {
		final List<TypeWithFeatureMapNonContainment> maps = all(TypeWithFeatureMapNonContainment.class);
		if (maps.size() < 3) {
			maps.add(FACTORY.createTypeWithFeatureMapNonContainment());
			project.getModelElements().add(maps.get(maps.size() - 1));
		}
		final TypeWithFeatureMapNonContainment map = pick(random, maps);
		final TestType value = pick(random, all(TestType.class));
		value.setName(text);
		(random.nextBoolean() ? map.getFirstKey() : map.getSecondKey()).add(value);
		shuffle(random, map.getMap());
	}

	@SuppressWarnings("unchecked")
	private void place(Random random, TestElement element, List<TestElement> elements) {
		final TestElement container = elements.isEmpty() || random.nextInt(5) == 0 ? null : pick(random, elements);
		if (container == null) {
			if (element.eContainer() != ((ESLocalProjectImpl) project).toInternalAPI().getProject()) {
				project.getModelElements().add(element);
			}
		} else if (!EcoreUtil.isAncestor(element, container)) {
			final EReference feature = CONTAINMENTS[random.nextInt(CONTAINMENTS.length)];
			if (FeatureMapUtil.isMany(container, feature)) {
				((Collection<EObject>) container.eGet(feature)).add(element);
			} else if (container.eGet(feature) == null) {
				container.eSet(feature, element);
			}
		}
	}

	private static void shuffle(Random random, org.eclipse.emf.common.util.EList<?> list) {
		if (list.size() > 1) {
			list.move(random.nextInt(list.size()), random.nextInt(list.size()));
			if (random.nextInt(4) == 0 && !(((List<?>) list).get(0) instanceof EObject)) {
				list.remove(random.nextInt(list.size()));
			}
		}
	}

	private static <T> T pick(Random random, List<T> list) {
		return list.get(random.nextInt(list.size()));
	}

	private <T> List<T> all(Class<T> type) {
		final List<T> result = new ArrayList<T>();
		for (final org.eclipse.emf.ecore.EObject each : project.getAllModelElements()) {
			if (type.isInstance(each)) {
				result.add(type.cast(each));
			}
		}
		// their order doesn't depend on the run
		return result;
	}
}
