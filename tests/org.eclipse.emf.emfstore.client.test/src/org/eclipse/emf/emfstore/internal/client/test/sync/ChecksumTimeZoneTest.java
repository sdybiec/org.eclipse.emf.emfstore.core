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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.ESReplica;
import org.eclipse.emf.emfstore.client.ESReplicaOptions;
import org.eclipse.emf.emfstore.client.test.common.util.ServerUtil;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient;
import org.eclipse.emf.emfstore.client.test.common.util.TestClient.ConflictPolicy;
import org.eclipse.emf.emfstore.internal.client.model.impl.ProjectSpaceBase;
import org.eclipse.emf.emfstore.internal.common.ChecksumTimeZone;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A server and its clients can be in different time zones, though EMF writes dates in that of the computer, and a
 * checksum is that of the text.
 */
public class ChecksumTimeZoneTest extends AbstractHttpSyncTest {

	/** No computer that runs tests is there. */
	private static final String ZONE = "Pacific/Kiritimati"; //$NON-NLS-1$
	private static final String NS_URI = "http://emfstore.test/dates"; //$NON-NLS-1$

	@Rule
	public final TemporaryFolder temporary = new TemporaryFolder();

	private EClass event;
	private EAttribute start;
	private int edits;

	@BeforeClass
	public static void useOtherTimeZone() {
		System.setProperty(ServerConfiguration.CHECKSUM_TIME_ZONE, ZONE);
	}

	@AfterClass
	public static void restoreTimeZone() {
		System.clearProperty(ServerConfiguration.CHECKSUM_TIME_ZONE);
	}

	@Override
	@Before
	public void before() {
		super.before();
		event = EcoreFactory.eINSTANCE.createEClass();
		event.setName("Event"); //$NON-NLS-1$
		start = EcoreFactory.eINSTANCE.createEAttribute();
		start.setName("start"); //$NON-NLS-1$
		start.setEType(EcorePackage.Literals.EDATE);
		event.getEStructuralFeatures().add(start);
		final EPackage dates = EcoreFactory.eINSTANCE.createEPackage();
		dates.setName("dates"); //$NON-NLS-1$
		dates.setNsPrefix("dates"); //$NON-NLS-1$
		dates.setNsURI(NS_URI);
		dates.getEClassifiers().add(event);
		EPackage.Registry.INSTANCE.put(NS_URI, dates);
	}

	@Override
	@After
	public void after() {
		super.after();
		EPackage.Registry.INSTANCE.remove(NS_URI);
	}

	private EObject add(TestClient client) {
		return client.edit(() -> {
			final EObject element = EcoreUtil.create(event);
			element.eSet(start, new Date(1_000_000_007L * ++edits));
			client.getProject().getModelElements().add(element);
			return element;
		});
	}

	private static File folderOf(TestClient client) {
		final ProjectSpaceBase projectSpace = (ProjectSpaceBase) client.getProjectSpace();
		return new File(projectSpace.getResourceSet().getURIConverter().normalize(projectSpace.eResource().getURI())
			.toFileString()).getParentFile();
	}

	private static void assertHasServersChecksum(TestClient client) throws Exception {
		final long expected = client.getProjectSpace().getBaseVersion().getProjectStateChecksum();
		assertEquals(expected,
			ModelUtil.computeChecksum(client.getInternalProject(), TimeZone.getTimeZone(ZONE)));
		assertNotEquals("the date counts", expected, ModelUtil.computeChecksum(client.getInternalProject())); //$NON-NLS-1$
	}

	@Test
	public void clientsCommitUpdateAndSync() throws Exception {
		final EObject element = add(alice());
		alice().commit();
		assertHasServersChecksum(alice());
		bob().update();
		assertHasServersChecksum(bob());

		bob().edit(() -> {
			bob().<EObject> find(alice().idOf(element)).eSet(start, new Date(5));
			return null;
		});
		add(alice());
		assertTrue(bob().sync(ConflictPolicy.FAIL).isCommitted());
		assertTrue(alice().sync(ConflictPolicy.FAIL).isCommitted());
		assertHasServersChecksum(alice());
		assertEquals(new Date(5), element.eGet(start));
		bob().update();
		assertHasServersChecksum(bob());
	}

	@Test
	public void someOfTheChangesAreCommitted() throws Exception {
		add(alice());
		final List<String> first = alice().getProject().getUncommittedOperations(0).stream()
			.map(operation -> operation.getId()).toList();
		add(alice());
		alice().getProject().commitOperations(first, "first", null, new NullProgressMonitor()); //$NON-NLS-1$
		assertTrue(alice().hasLocalChanges());
		bob().update();
		assertHasServersChecksum(bob());
		assertEquals(1, bob().getProject().getModelElements().size());
	}

	@Test
	public void aLocalCopyKeepsTheTimeZoneUntilItIsDeleted() throws Exception {
		add(alice());
		alice().commit();
		final ESLocalProject copy = alice().getProject().getRemoteProject().checkout("copy", alice().getSession(), //$NON-NLS-1$
			new NullProgressMonitor());
		final File folder = folderOf(new TestClient("copy", alice().getSession(), copy)); //$NON-NLS-1$
		assertEquals(ZONE, ChecksumTimeZone.read(folder.toPath()).getID());
		assertEquals(ZONE, ChecksumTimeZone.read(folderOf(alice()).toPath()).getID());
		copy.delete(new NullProgressMonitor());
		// if changes are kept in memory, EMFStore leaves the empty folder for attachments
		final File[] left = folder.listFiles(File::isFile);
		assertTrue("no file is left", left == null || left.length == 0); //$NON-NLS-1$
	}

	@Test
	public void aReplicaUsesItsSavedModelAndVerifiesIt() throws Exception {
		add(alice());
		alice().commit();
		final ESReplicaOptions options = new ESReplicaOptions().setCollectMs(0).setFolder(temporary.getRoot())
			.setSaveIntervalMs(0).setVerifyIntervalMs(1);
		final String id = alice().getProjectSpace().getProjectId().getId();
		try (ESReplica replica = getServer().openReplica(id, "alice", PASSWORD, options, //$NON-NLS-1$
			new NullProgressMonitor())) {
			assertEquals(1, replica.getVersion().getIdentifier());
		}
		assertEquals(ZONE, ChecksumTimeZone.read(temporary.getRoot().toPath()).getID());
		ServerUtil.stopServer();
		try (ESReplica replica = getServer().openReplica(id, "alice", PASSWORD, options, //$NON-NLS-1$
			new NullProgressMonitor())) {
			assertEquals("the saved model is used", 1, replica.getVersion().getIdentifier()); //$NON-NLS-1$
			assertNull(replica.getLastCurrent());
		} finally {
			start();
		}
		getSuperUsersession().refresh();
	}

	@Test
	public void unknownTimeZonesAreRefused() {
		assertNull(ChecksumTimeZone.find("America/Nowhere")); //$NON-NLS-1$
		assertNull(ChecksumTimeZone.find(null));
		System.setProperty(ServerConfiguration.CHECKSUM_TIME_ZONE, "America/Nowhere"); //$NON-NLS-1$
		try {
			ServerConfiguration.getChecksumTimeZone();
			fail("An unknown time zone was accepted"); //$NON-NLS-1$
		} catch (final IllegalArgumentException expected) {
			assertTrue(expected.getMessage(), expected.getMessage().contains("America/Nowhere")); //$NON-NLS-1$
		} finally {
			System.setProperty(ServerConfiguration.CHECKSUM_TIME_ZONE, ZONE);
		}
		assertEquals(ZONE, ServerConfiguration.getChecksumTimeZone().getID());
	}
}
