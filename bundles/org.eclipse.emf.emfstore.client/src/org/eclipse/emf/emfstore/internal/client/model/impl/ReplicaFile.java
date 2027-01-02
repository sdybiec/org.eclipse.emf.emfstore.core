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
package org.eclipse.emf.emfstore.internal.client.model.impl;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.MessageFormat;
import java.util.Collections;
import java.util.Set;
import java.util.TimeZone;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.emfstore.client.exceptions.ESReplicaFolderException;
import org.eclipse.emf.emfstore.internal.common.ChecksumTimeZone;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrationException;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrator;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigratorUtil;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * The folder in which a replica saves its model, so that it can start without loading everything from the server. The
 * file is only a cache: one that can't be read is ignored. It is compressed XMI, whose metamodel is
 * <code>model/replica.ecore</code>.
 */
final class ReplicaFile implements AutoCloseable {

	/** The name of the file. */
	static final String NAME = "replica.xmi.gz"; //$NON-NLS-1$
	private static final String NEW_NAME = NAME + ".new"; //$NON-NLS-1$
	/** What earlier versions of EMFStore wrote. */
	private static final String OLD_NAME = "replica.bin"; //$NON-NLS-1$
	private static final String LOCK_NAME = "replica.lock"; //$NON-NLS-1$

	private static final String NS_URI = "http://eclipse.org/emf/emfstore/client/replica/1.0.0"; //$NON-NLS-1$
	private static final String PROJECT_ID = "projectId"; //$NON-NLS-1$
	private static final String BRANCH = "branch"; //$NON-NLS-1$
	private static final String VERSION = "version"; //$NON-NLS-1$
	private static final String CHECKSUM = "checksum"; //$NON-NLS-1$
	private static final String PROJECT = "project"; //$NON-NLS-1$

	/** A model with its version. */
	record Saved(Project project, PrimaryVersionSpec version) {
	}

	private final File folder;
	private final String projectId;
	private final FileChannel lockChannel;

	/**
	 * @param folder the folder
	 * @param projectId the id of the project
	 * @throws ESReplicaFolderException if the folder can't be used, or another replica uses it
	 */
	ReplicaFile(File folder, String projectId) throws ESReplicaFolderException {
		this.folder = folder;
		this.projectId = projectId;
		FileChannel channel = null;
		boolean locked = false;
		try {
			Files.createDirectories(folder.toPath());
			channel = FileChannel.open(folder.toPath().resolve(LOCK_NAME), StandardOpenOption.CREATE,
				StandardOpenOption.WRITE);
			// held until the channel is closed
			final FileLock lock = channel.tryLock();
			locked = lock != null;
		} catch (final OverlappingFileLockException ex) {
			locked = false;
		} catch (final IOException | InvalidPathException ex) {
			closeQuietly(channel);
			throw new ESReplicaFolderException(
				MessageFormat.format("The folder {0} for a replica can''t be used", folder), folder, ex); //$NON-NLS-1$
		}
		if (!locked) {
			closeQuietly(channel);
			throw new ESReplicaFolderException(
				MessageFormat.format("Another replica uses the folder {0}", folder), folder); //$NON-NLS-1$
		}
		lockChannel = channel;
	}

	private static void closeQuietly(FileChannel channel) {
		if (channel != null) {
			try {
				channel.close();
			} catch (final IOException ex) {
				ModelUtil.logException(ex);
			}
		}
	}

	/**
	 * @return the time zone of the server's checksums, or <code>null</code> if it isn't known
	 */
	TimeZone getTimeZone() {
		return ChecksumTimeZone.read(folder.toPath());
	}

	/**
	 * @return the saved model, or <code>null</code> if there is none that can be used
	 */
	Saved load() {
		final File file = new File(folder, NAME);
		try {
			// finishes or discards an upgrade that a crash interrupted
			AtomicFileGroup.recover(folder);
			if (!file.isFile()) {
				return null;
			}
			upgrade(file);
			// the file by itself, because GZIPInputStream throws, and closes nothing, if it isn't compressed
			try (FileInputStream bytes = new FileInputStream(file);
				InputStream in = new BufferedInputStream(new GZIPInputStream(bytes))) {
				final EObject replica = WireFormat.readXmi(in);
				if (replica.eClass() != replicaClass() || !projectId.equals(get(replica, PROJECT_ID))) {
					return null;
				}
				final PrimaryVersionSpec version = Versions.createPRIMARY((String) get(replica, BRANCH),
					(Integer) get(replica, VERSION));
				version.setProjectStateChecksum((Long) get(replica, CHECKSUM));
				final Project project = (Project) get(replica, PROJECT);
				if (!hasChecksum(project, version, getTimeZone())) {
					// for example because the application has another version of its metamodel now
					return null;
				}
				EcoreUtil.remove(project);
				return new Saved(project, version);
			}
		} catch (final IOException | RuntimeException | SerializationException | EMFStoreMigrationException ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: whatever is wrong with the file, the server has the model
			ModelUtil.logWarning(MessageFormat.format("The saved replica in {0} is not used: {1}", folder, ex)); //$NON-NLS-1$
			return null;
		}
	}

	/* The application may have a newer version of its metamodel than the file. */
	private static void upgrade(File file) throws EMFStoreMigrationException {
		if (!EMFStoreMigratorUtil.isMigratorAvailable()) {
			return;
		}
		final EMFStoreMigrator migrator = EMFStoreMigratorUtil.getEMFStoreMigrator();
		final Set<URI> files = Collections.singleton(URI.createFileURI(file.getAbsolutePath()));
		if (migrator.upgradesLocalCopies() && migrator.canHandle(files).isEmpty()
			&& !migrator.needsMigration(files).isEmpty()) {
			migrator.migrate(files, new NullProgressMonitor());
			ModelUtil.logInfo("Upgraded the saved replica in " + file.getParent() + '.'); //$NON-NLS-1$
		}
	}

	private static EClass replicaClass() {
		return (EClass) EPackage.Registry.INSTANCE.getEPackage(NS_URI).getEClassifier("Replica"); //$NON-NLS-1$
	}

	private static Object get(EObject replica, String feature) {
		return replica.eGet(replica.eClass().getEStructuralFeature(feature));
	}

	private static void set(EObject replica, String feature, Object value) {
		replica.eSet(replica.eClass().getEStructuralFeature(feature), value);
	}

	/**
	 * @param project a model
	 * @param version its version
	 * @param zone the time zone of the server's checksums, or <code>null</code> for that of this computer
	 * @return whether the model has the checksum of the version, or that isn't known
	 * @throws SerializationException if the checksum can't be computed
	 */
	static boolean hasChecksum(Project project, PrimaryVersionSpec version, TimeZone zone)
		throws SerializationException {
		return !isKnown(version.getProjectStateChecksum())
			|| ModelUtil.computeChecksum(project, zone) == version.getProjectStateChecksum();
	}

	/**
	 * @param checksum a checksum of a version
	 * @return whether the server knew it
	 */
	static boolean isKnown(long checksum) {
		return checksum != 0 && checksum != ModelUtil.NO_CHECKSUM;
	}

	/**
	 * Replaces the saved model. After a crash, either the old or the new one is there.
	 *
	 * @param project the model
	 * @param version its version
	 * @param zone the time zone of the server's checksums, or <code>null</code> if it isn't known
	 * @throws IOException if that fails
	 */
	void save(Project project, PrimaryVersionSpec version, TimeZone zone) throws IOException {
		if (zone != null) {
			ChecksumTimeZone.write(folder.toPath(), zone);
		}
		final Path target = folder.toPath().resolve(NAME);
		final Path written = folder.toPath().resolve(NEW_NAME);
		final EObject replica = EcoreUtil.create(replicaClass());
		set(replica, PROJECT_ID, projectId);
		set(replica, BRANCH, version.getBranch());
		set(replica, VERSION, version.getIdentifier());
		set(replica, CHECKSUM, version.getProjectStateChecksum());
		try (FileOutputStream file = new FileOutputStream(written.toFile())) {
			final GZIPOutputStream zip = WireFormat.gzip(new BufferedOutputStream(file), 1, false);
			final OutputStream out = new BufferedOutputStream(zip);
			WireFormat.writeXmi(out, replica, (EReference) replica.eClass().getEStructuralFeature(PROJECT), project);
			out.flush();
			zip.finish();
			zip.flush();
			file.getFD().sync();
		}
		Files.move(written, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		Files.deleteIfExists(folder.toPath().resolve(OLD_NAME));
	}

	/**
	 * Lets another replica use the folder.
	 */
	public void close() {
		closeQuietly(lockChannel);
	}
}
