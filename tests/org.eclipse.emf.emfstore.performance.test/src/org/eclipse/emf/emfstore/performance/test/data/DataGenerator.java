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
package org.eclipse.emf.emfstore.performance.test.data;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.Callable;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESRemoteProject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.ESUsersession;
import org.eclipse.emf.emfstore.client.ESWorkspaceProvider;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ESWorkspaceProviderImpl;
import org.eclipse.emf.emfstore.internal.client.model.ProjectSpace;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.AdminConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESLocalProjectImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESServerImpl;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESUsersessionImpl;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.server.EMFStoreController;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.model.FileIdentifier;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnitId;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.RolesPackage;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;
import org.eclipse.emf.emfstore.server.model.versionspec.ESVersionSpec;
import org.eclipse.emf.emfstore.test.model.TestElement;
import org.eclipse.emf.emfstore.test.model.TestmodelFactory;
import org.eclipse.emf.emfstore.test.model.TypeWithFeatureMapContainment;
import org.junit.Assume;
import org.junit.Test;

/**
 * Writes a server folder and a client workspace of EMFStore 1.9.0, and what they contain as text. EMFStore 2.0 has a
 * test that opens them. Runs only if the system property emfstore.data names the folder to write to.
 */
@SuppressWarnings("nls")
public class DataGenerator {

	private final File target = new File(System.getProperty("emfstore.data", ""));

	private static TestElement element(String name) {
		final TestElement element = TestmodelFactory.eINSTANCE.createTestElement();
		element.setName(name);
		return element;
	}

	private static void change(final Runnable runnable) {
		RunESCommand.run(new Callable<Void>() {
			public Void call() {
				runnable.run();
				return null;
			}
		});
	}

	private void expect(String name, ESLocalProject project) throws Exception {
		FileUtils.writeStringToFile(new File(target, "expected/" + name + ".txt"), dump(project), "UTF-8");
	}

	private static ESPrimaryVersionSpec commit(ESLocalProject project, String message) throws Exception {
		return project.commit(message, null, new NullProgressMonitor());
	}

	private static TypeWithFeatureMapContainment featureMap(String name) {
		final TypeWithFeatureMapContainment type = TestmodelFactory.eINSTANCE.createTypeWithFeatureMapContainment();
		type.setName(name);
		for (int i = 0; i < 4; i++) {
			final TypeWithFeatureMapContainment child = TestmodelFactory.eINSTANCE.createTypeWithFeatureMapContainment();
			child.setName(name + " entry " + i);
			(i % 2 == 0 ? type.getFirstKeyContainment() : type.getSecondKeyContainment()).add(child);
		}
		return type;
	}

	/** Writes the data. */
	@Test
	public void generate() throws Exception {
		Assume.assumeNotNull(System.getProperty("emfstore.data"));
		CommonUtil.setTesting(true);
		final ESServer server = ESServer.FACTORY.createAndStartLocalServer();
		Files.write(new File(ServerConfiguration.getConfDirectory(), "user.properties").toPath(),
			"# the team\nalice=wonderland\nbob = b\\u00fcro 1\n".getBytes(StandardCharsets.ISO_8859_1));
		final ESUsersession superSession = server.login("super", "super");
		final SessionId sessionId = ((ESUsersessionImpl) superSession).toInternalAPI().getSessionId();
		final AdminConnectionManager admin = ESWorkspaceProviderImpl.getInstance().getAdminConnectionManager();
		admin.initConnection(((ESServerImpl) server).toInternalAPI(), sessionId);
		final ACOrgUnitId alice = admin.createUser(sessionId, "alice");
		final ACOrgUnitId bob = admin.createUser(sessionId, "bob");
		final ACOrgUnitId team = admin.createGroup(sessionId, "team");
		admin.addMember(sessionId, team, bob);

		final ESLocalProject library = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("Library");
		final List<TestElement> all = new ArrayList<TestElement>();
		change(() -> {
			TestElement parent = null;
			for (int i = 0; i < 40; i++) {
				final TestElement element = element("element " + i);
				element.getStrings().add("value " + i);
				element.getStrings().add("\u00fcml\u00e4ut \u20ac \u6f22\u5b57 <&\"'>");
				if (i % 8 == 0) {
					library.getModelElements().add(element);
					parent = element;
				} else {
					parent.getContainedElements().add(element);
				}
				all.add(element);
			}
			for (int i = 0; i < all.size(); i++) {
				all.get(i).setReference(all.get((i * 7 + 3) % all.size()));
				all.get(i).getReferences().add(all.get((i * 5 + 1) % all.size()));
				all.get(i).getNonContained_NToM().add(all.get((i * 3 + 2) % all.size()));
			}
			all.get(0).getStringToStringMap().put("key", "map value");
			all.get(0).getElementToStringMap().put(all.get(9), "by element");
		});
		final ESRemoteProject remote = library.shareProject(superSession, new NullProgressMonitor());
		admin.addParticipant(sessionId,
			((ESLocalProjectImpl) library).toInternalAPI().getProjectId(), alice, RolesPackage.eINSTANCE.getWriterRole());
		admin.addParticipant(sessionId,
			((ESLocalProjectImpl) library).toInternalAPI().getProjectId(), team, RolesPackage.eINSTANCE.getReaderRole());
		expect("trunk-0", library);

		change(() -> {
			all.get(1).setName("renamed");
			all.get(2).setDescription("line one\nline two");
			all.get(3).getStrings().add(0, "first");
			all.get(3).getStrings().move(2, 0);
		});
		commit(library, "Rename, set, add and move values");
		expect("trunk-1", library);

		change(() -> {
			all.get(8).getContainedElements().add(all.get(4));
			all.get(0).getContainedElements().move(0, 3);
			all.get(16).getContainedElements().add(element("new child"));
			library.getModelElements().add(element("new root"));
		});
		commit(library, "Move and add elements");
		expect("trunk-2", library);

		change(() -> {
			org.eclipse.emf.ecore.util.EcoreUtil.delete(all.get(17), true);
			org.eclipse.emf.ecore.util.EcoreUtil.delete(all.get(24), true);
			all.get(0).getStringToStringMap().put("second", "added");
		});
		final ESPrimaryVersionSpec third = commit(library, "Delete an element and a subtree");
		expect("trunk-3", library);
		library.addTag(third, ESVersionSpec.FACTORY.createTAG("release", "trunk"), new NullProgressMonitor());

		final ESLocalProject branch = remote.checkout("Branch", superSession, third, new NullProgressMonitor());
		change(() -> branch.getAllModelElementsByClass(TestElement.class).stream()
			.filter(e -> "element 5".equals(e.getName())).forEach(e -> e.setName("on the branch")));
		branch.commitToBranch(ESVersionSpec.FACTORY.createBRANCH("experiment"), "Try something", null,
			new NullProgressMonitor());
		expect("branch", branch);

		final File attachment = new File(target, "attachment.txt");
		FileUtils.writeStringToFile(attachment, "an attached file\n", "UTF-8");
		final ProjectSpace space = ((ESLocalProjectImpl) library).toInternalAPI();
		final FileIdentifier file = RunESCommand.runWithResult(new Callable<FileIdentifier>() {
			public FileIdentifier call() throws Exception {
				return space.addFile(attachment);
			}
		});
		change(() -> all.get(6).setDescription("attachment " + file.getIdentifier()));
		commit(library, "Attach a file");
		expect("trunk-5", library);
		FileUtils.writeStringToFile(new File(target, "expected/attachment-id.txt"), file.getIdentifier(), "UTF-8");

		// alice has a copy of version 3 and changes nobody has seen
		final ESUsersession aliceSession = server.login("alice", "wonderland");
		final ESLocalProject copy = remote.checkout("Alice's copy", aliceSession, third, new NullProgressMonitor());
		change(() -> {
			copy.getAllModelElementsByClass(TestElement.class).stream()
				.filter(e -> "element 10".equals(e.getName())).forEach(e -> {
					e.setName("changed offline");
					e.getContainedElements().add(element("added offline"));
				});
		});
		// 1.9.0 can share and add elements whose feature maps are filled already, but not record changes in them
		final ESLocalProject maps = ESWorkspaceProvider.INSTANCE.getWorkspace().createLocalProject("Feature maps");
		change(() -> maps.getModelElements().add(featureMap("shared")));
		final ESRemoteProject remoteMaps = maps.shareProject(superSession, new NullProgressMonitor());
		expect("maps-0", maps);
		change(() -> maps.getModelElements().add(featureMap("added")));
		commit(maps, "Add an element with a filled feature map");
		expect("maps-1", maps);
		final ESLocalProject checkedOutMaps = remoteMaps.checkout("Checked out feature maps", superSession,
			new NullProgressMonitor());

		copy.save();
		library.save();
		maps.save();
		checkedOutMaps.save();
		branch.save();
		expect("offline", copy);

		final File client = new File(Configuration.getFileInfo().getWorkspaceDirectory());
		final File home = new File(ServerConfiguration.getServerHome());
		EMFStoreController.getInstance().stop();
		FileUtils.copyDirectory(client, new File(target, "client"));
		FileUtils.copyDirectory(home, new File(target, "server"));
	}

	/* one line per element and feature, in an order that doesn't depend on hashes or on the version of EMFStore */
	private static String dump(ESLocalProject project) {
		final Map<EObject, String> ids = new HashMap<EObject, String>();
		int root = 0;
		for (final EObject element : project.getModelElements()) {
			nameElements(project, element, "root" + root++, ids);
		}
		final SortedMap<String, String> lines = new TreeMap<String, String>();
		for (final Map.Entry<EObject, String> entry : ids.entrySet()) {
			lines.put(entry.getValue(), describe(entry.getKey(), ids));
		}
		final StringBuilder result = new StringBuilder();
		for (final Map.Entry<String, String> line : lines.entrySet()) {
			result.append(line.getKey()).append(' ').append(line.getValue()).append('\n');
		}
		return result.toString();
	}

	private static void nameElements(ESLocalProject project, EObject element, String path, Map<EObject, String> ids) {
		// 1.9.0 has no lasting ids for elements in feature maps
		final boolean noId = element instanceof Map.Entry
			|| element.eContainmentFeature() != null && element.eContainmentFeature().isVolatile();
		final ESModelElementId id = noId ? null : project.getModelElementId(element);
		ids.put(element, id == null ? path : id.getId());
		int child = 0;
		for (final EObject content : element.eContents()) {
			nameElements(project, content, ids.get(element) + '/' + child++, ids);
		}
	}

	private static String describe(EObject element, Map<EObject, String> ids) {
		final StringBuilder result = new StringBuilder(element.eClass().getName());
		for (final EStructuralFeature feature : element.eClass().getEAllStructuralFeatures()) {
			if (feature.isDerived() || feature.isTransient() || !element.eIsSet(feature)) {
				continue;
			}
			result.append(' ').append(feature.getName()).append('=');
			final Object value = element.eGet(feature);
			if (value instanceof FeatureMap) {
				for (final FeatureMap.Entry entry : (FeatureMap) value) {
					result.append('[').append(entry.getEStructuralFeature().getName()).append(':')
						.append(name(entry.getValue(), ids)).append(']');
				}
			} else if (feature.isMany()) {
				for (final Object item : (Iterable<?>) value) {
					result.append('[').append(name(item, ids)).append(']');
				}
			} else {
				result.append(name(value, ids));
			}
		}
		return result.toString().replace("\n", "\\n");
	}

	private static String name(Object value, Map<EObject, String> ids) {
		return value instanceof EObject ? ids.get(value) : String.valueOf(value);
	}
}
