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

import java.io.IOException;
import java.text.MessageFormat;
import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.emfstore.client.ESReplica;
import org.eclipse.emf.emfstore.client.ESReplicaChange;
import org.eclipse.emf.emfstore.client.ESReplicaIndex;
import org.eclipse.emf.emfstore.client.ESReplicaListener;
import org.eclipse.emf.emfstore.client.ESReplicaOptions;
import org.eclipse.emf.emfstore.client.ESReplicaViewCache;
import org.eclipse.emf.emfstore.client.ESReplicaViewCacheOptions;
import org.eclipse.emf.emfstore.internal.client.model.Configuration;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.http.ServerTimeZones;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidProjectIdException;
import org.eclipse.emf.emfstore.internal.server.exceptions.InvalidVersionSpecException;
import org.eclipse.emf.emfstore.internal.server.exceptions.SessionTimedOutException;
import org.eclipse.emf.emfstore.internal.server.exceptions.UnknownSessionException;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.internal.server.model.versioning.AbstractChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Versions;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.server.ESCloseableIterable;
import org.eclipse.emf.emfstore.server.exceptions.ESAccessDeniedException;
import org.eclipse.emf.emfstore.server.exceptions.ESDifferentBaseVersionException;
import org.eclipse.emf.emfstore.server.exceptions.ESException;
import org.eclipse.emf.emfstore.server.exceptions.ESHistoryTrimmedException;
import org.eclipse.emf.emfstore.server.exceptions.ESPackageNotAcceptedException;
import org.eclipse.emf.emfstore.server.exceptions.ESProjectNotFoundException;
import org.eclipse.emf.emfstore.server.model.versionspec.ESPrimaryVersionSpec;

/**
 * Follows a project on the server.
 * <p>
 * A {@link ProjectWatch} tells it that there is a new version. A thread of its own then receives the changes and applies
 * them. That thread also saves and verifies the model. Whatever goes wrong with the model, the answer is to load it
 * again, because it has nothing that the server doesn't have.
 * </p>
 * <p>
 * Locks are taken in this order: {@link #updating}, {@link #access}, {@link #signingIn}, this object.
 * </p>
 */
public final class ReplicaImpl implements ESReplica {

	private static final long FIRST_RETRY_MS = 1000;
	private static final long LAST_RETRY_MS = TimeUnit.MINUTES.toMillis(1);
	/** How long to wait after the server refused the password, so that the account isn't locked. */
	private static final long REFUSED_RETRY_MS = TimeUnit.MINUTES.toMillis(15);
	/** How long to wait after the model on the server was not accepted, because looking again loads all of it. */
	private static final long NOT_ACCEPTED_RETRY_MS = TimeUnit.MINUTES.toMillis(15);
	/** Longer times mean the same. This keeps sums with them from overflowing. */
	private static final long LONGEST_MS = TimeUnit.DAYS.toMillis(3650);

	/** A call to the server. */
	@FunctionalInterface
	private interface Call<T> {
		T run(ConnectionManager server, SessionId session) throws ESException;
	}

	private final ConnectionManager connectionManager;
	private final ServerInfo serverInfo;
	private final ProjectId projectId;
	private final String user;
	private final String password;
	private final long collectMs;
	private final long saveMs;
	private final long verifyMs;
	private final ESReplicaListener listener;
	private final ReplicaFile file;
	private final boolean twoCopies;
	private final List<ESReplicaIndex<?, ?>> indexes;
	/** Null if every package is accepted. */
	private final Predicate<? super EPackage> acceptedPackages;

	/** The copy that the current thread reads. */
	private final ThreadLocal<ReplicaState> reading = new ThreadLocal<ReplicaState>();
	/** Held by the only thread that may change {@link #state} and what follows it. */
	private final ReentrantLock updating = new ReentrantLock();
	/** The copy that new readers get. Null while no usable one exists, because loading it again failed. */
	private volatile ReplicaState state;
	/**
	 * The second copy, for the next update. It has the same version as {@link #state}, or lacks {@link #missing}. Null if
	 * there is none, or none yet.
	 */
	private volatile ReplicaState spare;
	/** The changes that {@link #spare} still lacks, or null. */
	private List<AbstractChangePackage> missing;
	private volatile PrimaryVersionSpec version;
	/** Told of each change before readers can see it. */
	private final ReplicaChanges changes = new ReplicaChanges();

	private final ReentrantLock signingIn = new ReentrantLock();
	private volatile SessionId session;
	private ESException refused;
	private long nextSignIn = System.nanoTime();
	private long signInRetry = FIRST_RETRY_MS;

	/** Why the model on the server was not used, or null. */
	private ESPackageNotAcceptedException notAccepted;
	private long nextLoad;

	private ProjectWatch watch;
	private volatile boolean closed;
	private volatile boolean deleted;
	/** Counts what was heard from the server, and up to where that was received. */
	private long heard;
	private long received;
	private long updateAt;
	/** Nothing is tried before this time, after something failed. */
	private long retryAt = System.nanoTime();
	private volatile Instant lastCurrent;
	private volatile ESException problem;

	private PrimaryVersionSpec savedVersion;
	private long savedAt = System.nanoTime();
	private PrimaryVersionSpec verifiedVersion;
	private long verifiedAt = System.nanoTime();

	/**
	 * Opens a replica.
	 *
	 * @param connectionManager the connection manager
	 * @param serverInfo the server
	 * @param projectId the id of the project
	 * @param user the name of the user
	 * @param password the password of the user
	 * @param options the options
	 * @throws ESException if there is no saved model and it can't be loaded from the server, or the folder can't be used
	 */
	public ReplicaImpl(ConnectionManager connectionManager, ServerInfo serverInfo, String projectId, String user,
		String password, ESReplicaOptions options) throws ESException {
		this.connectionManager = connectionManager;
		this.serverInfo = ModelUtil.clone(serverInfo);
		this.serverInfo.setLastUsersession(null);
		this.projectId = ModelFactory.eINSTANCE.createProjectId();
		this.projectId.setId(projectId);
		this.user = user;
		this.password = password;
		collectMs = Math.min(LONGEST_MS, options.getCollectMs());
		saveMs = Math.min(LONGEST_MS, options.getSaveIntervalMs());
		verifyMs = Math.min(LONGEST_MS, options.getVerifyIntervalMs());
		listener = options.getListener();
		twoCopies = options.isTwoCopies();
		indexes = List.copyOf(options.getIndexes());
		acceptedPackages = options.getAcceptedPackages();
		file = options.getFolder() == null ? null : new ReplicaFile(options.getFolder(), projectId);
		boolean opened = false;
		try {
			open();
			opened = true;
		} finally {
			if (!opened && file != null) {
				file.close();
			}
		}
	}

	private void open() throws ESException {
		final ReplicaFile.Saved saved = loadSaved();
		if (saved == null) {
			final PrimaryVersionSpec head = resolveHead(Versions.createPRIMARY(0));
			setLoaded(load(head));
			lastCurrent = Instant.now();
		} else {
			setLoaded(newState(saved.project(), saved.version()));
			savedVersion = saved.version();
			verifiedVersion = saved.version();
		}
		watch = new ProjectWatch(new Watched());
		watch.start();
		final Thread thread = new Thread(this::run, "EMFStore replica"); //$NON-NLS-1$
		thread.setDaemon(true);
		thread.start();
	}

	private ReplicaState newState(Project project, PrimaryVersionSpec newVersion) {
		return new ReplicaState(project, newVersion, indexes, this::edited);
	}

	/* lets readers see a model that was loaded */
	private void setLoaded(ReplicaState loaded) {
		final long number = changes.replaced();
		if (loaded != null) {
			loaded.setState(number);
		}
		setState(loaded);
	}

	private void setState(ReplicaState newState) {
		state = newState;
		if (newState != null) {
			version = newState.getInternalVersion();
		}
	}

	/**
	 * {@inheritDoc}
	 */
	public <T, E extends Exception> T read(Reader<T, E> reader) throws E {
		final ReplicaState outer = reading.get();
		if (outer != null) {
			return reader.read(outer);
		}
		final ReplicaState current = enter();
		reading.set(current);
		try {
			return reader.read(current);
		} finally {
			reading.remove();
			current.leave();
		}
	}

	private ReplicaState enter() {
		while (true) {
			final ReplicaState current = state;
			if (current == null) {
				throw new IllegalStateException("The replica has no model until the server can be reached", problem); //$NON-NLS-1$
			}
			if (!twoCopies) {
				current.enter();
			} else if (!current.tryEnter()) {
				// replaced just now, so the next attempt gets the new one
				Thread.onSpinWait();
				continue;
			}
			if (current == state) {
				return current;
			}
			current.leave();
		}
	}

	/** @return the copy that the current thread reads, or null */
	ReplicaState getReading() {
		return reading.get();
	}

	/**
	 * {@inheritDoc}
	 */
	public ESReplicaViewCache createViewCache(long maxBytes) {
		return createViewCache(new ESReplicaViewCacheOptions().setMaxBytes(maxBytes));
	}

	/**
	 * {@inheritDoc}
	 */
	public ESReplicaViewCache createViewCache(ESReplicaViewCacheOptions options) {
		return new ReplicaViewCache(this, changes, options);
	}

	/**
	 * {@inheritDoc}
	 */
	public ESPrimaryVersionSpec getVersion() {
		return version.toAPI();
	}

	/**
	 * {@inheritDoc}
	 */
	public Instant getLastCurrent() {
		return lastCurrent;
	}

	/**
	 * {@inheritDoc}
	 */
	public boolean isConnected() {
		return watch.isConnected();
	}

	/**
	 * {@inheritDoc}
	 */
	public ESException getProblem() {
		return problem;
	}

	/**
	 * {@inheritDoc}
	 */
	public void refresh() throws ESException {
		checkNotReading();
		if (closed) {
			throw new IllegalStateException("The replica is closed"); //$NON-NLS-1$
		}
		signingIn.lock();
		try {
			refused = null;
			nextSignIn = System.nanoTime();
		} finally {
			signingIn.unlock();
		}
		updating.lock();
		try {
			notAccepted = null;
			update();
		} finally {
			updating.unlock();
		}
	}

	private void checkNotReading() {
		if (reading.get() != null) {
			throw new IllegalStateException("Must not be called by a reader"); //$NON-NLS-1$
		}
	}

	/**
	 * {@inheritDoc}
	 */
	public void close() {
		checkNotReading();
		synchronized (this) {
			if (closed) {
				return;
			}
			closed = true;
			notifyAll();
		}
		watch.close();
		updating.lock();
		try {
			dropSpare();
			if (file != null) {
				save();
				file.close();
			}
		} catch (final IOException | RuntimeException ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: the server has the model
			WorkspaceUtil.logException("A replica could not be saved", ex); //$NON-NLS-1$
			file.close();
		} finally {
			updating.unlock();
		}
		signOut();
	}

	/* The thread */

	private void run() {
		long retry = FIRST_RETRY_MS;
		while (true) {
			final boolean update;
			synchronized (this) {
				try {
					for (long pause = untilWork(); !closed && pause > 0; pause = untilWork()) {
						wait(pause);
					}
				} catch (final InterruptedException ex) {
					Thread.currentThread().interrupt();
					return;
				}
				if (closed) {
					return;
				}
				update = isUpdateDue();
			}
			try {
				if (update) {
					update();
					retry = FIRST_RETRY_MS;
				}
				updating.lock();
				try {
					followWithSpare();
					if (untilVerify() <= 0) {
						verify();
					}
					if (untilSave() <= 0) {
						save();
					}
				} finally {
					updating.unlock();
				}
			} catch (final ESException | IOException | RuntimeException ex) {
				// SUPPRESS CHECKSTYLE IllegalCatch: the replica must go on
				if (!(ex instanceof ESException) && !closed) {
					WorkspaceUtil.logException("Updating a replica failed", ex); //$NON-NLS-1$
				}
				synchronized (this) {
					// clients that lost the same server don't all come back at the same moment
					retryAt = System.nanoTime() + TimeUnit.MILLISECONDS
						.toNanos(retry / 2 + ThreadLocalRandom.current().nextLong(retry / 2 + 1));
				}
				retry = Math.min(LAST_RETRY_MS, 2 * retry);
			}
		}
	}

	private synchronized boolean isUpdateDue() {
		return isBehind() && updateAt - System.nanoTime() <= 0;
	}

	private synchronized long untilWork() {
		long pause = isSpareNeeded() ? 0 : Math.min(untilSave(), untilVerify());
		if (isBehind()) {
			pause = Math.min(pause, millisUntil(updateAt));
		}
		return Math.max(pause, millisUntil(retryAt));
	}

	private synchronized boolean isBehind() {
		return heard != received && !deleted;
	}

	private static long millisUntil(long time) {
		// rounded up, so that the time has come after waiting this long
		return TimeUnit.NANOSECONDS.toMillis(time - System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1) - 1);
	}

	private synchronized long untilSave() {
		final ReplicaState current = state;
		return file == null || current == null || current.isEdited() || version == savedVersion ? LAST_RETRY_MS
			: millisUntil(savedAt + TimeUnit.MILLISECONDS.toNanos(saveMs));
	}

	private synchronized long untilVerify() {
		return deleted || state == null || version == verifiedVersion || !ReplicaFile.isKnown(version.getProjectStateChecksum())
			? LAST_RETRY_MS
			: millisUntil(verifiedAt + TimeUnit.MILLISECONDS.toNanos(verifyMs));
	}

	/* called when the model has to be loaded or brought up to date */
	private synchronized void hear() {
		final long due = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(collectMs);
		if (!isBehind()) {
			updateAt = due;
		}
		// something new, so the server can be reached
		if (retryAt - due > 0) {
			retryAt = due;
		}
		heard++;
		notifyAll();
	}

	private void edited() {
		WorkspaceUtil.logException("The model of a replica was changed. It is loaded again.", //$NON-NLS-1$
			new IllegalStateException("A replica is read-only")); //$NON-NLS-1$
		hear();
	}

	/* Updating */

	private void update() throws ESException {
		updating.lock();
		try {
			if (deleted) {
				throw problem;
			}
			final long upTo;
			synchronized (this) {
				upTo = heard;
			}
			final ESReplicaChange change = receive();
			notAccepted = null;
			synchronized (this) {
				received = Math.max(received, upTo);
				lastCurrent = Instant.now();
				if (!deleted) {
					problem = null;
				}
				notifyAll();
			}
			if (change != null) {
				tell(() -> listener.changed(this, change));
				followWithSpare();
			}
		} catch (final InvalidProjectIdException ex) {
			projectDeleted(ex);
			throw ex;
		} catch (final ESException ex) {
			outOfDate(ex);
			throw ex;
		} catch (final RuntimeException ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: whatever it is, the replica is out of date because of it
			final ESException failure = failed(ex);
			outOfDate(failure);
			throw failure;
		} finally {
			updating.unlock();
		}
	}

	/* The next sign of life from the server must not make the replica current, so there has to be something to receive. */
	private synchronized void outOfDate(ESException reason) {
		problem = reason;
		if (!isBehind()) {
			hear();
		}
	}

	private static ESException failed(RuntimeException ex) {
		WorkspaceUtil.logException("Updating a replica failed", ex); //$NON-NLS-1$
		return new ESException(MessageFormat.format("Updating the replica failed: {0}", ex.getMessage()), ex); //$NON-NLS-1$
	}

	/* returns what changed, or null */
	private ESReplicaChange receive() throws ESException {
		followWithSpare();
		final PrimaryVersionSpec old = version;
		final PrimaryVersionSpec head = resolveHead(old);
		final ReplicaState current = state;
		if (current == null || current.isEdited() || head.getIdentifier() < old.getIdentifier()
			|| head.getIdentifier() == old.getIdentifier() && !isSameContent(head, old)) {
			return reload(head);
		}
		if (acceptedPackages != null && old.getIdentifier() == 0 && head.getIdentifier() > 0) {
			// the first version has no checksum, so the server can't tell that the project was upgraded since
			return reload(head);
		}
		if (head.getIdentifier() == old.getIdentifier()) {
			return null;
		}
		final List<AbstractChangePackage> newChanges;
		try {
			newChanges = call((server, id) -> server.getChanges(id, ModelUtil.clone(projectId), ModelUtil.clone(old),
				ModelUtil.clone(head)));
		} catch (final ESHistoryTrimmedException | ESDifferentBaseVersionException | InvalidVersionSpecException ex) {
			// the way from this version to the newest one isn't known any more
			return reload(head);
		}
		if (!isAccepted(newChanges)) {
			deleteFiles(newChanges);
			// the newest version can be without such elements again
			return reload(head);
		}
		if (twoCopies) {
			return applyToSpare(current, newChanges, head);
		}
		try {
			return apply(current, newChanges, head);
		} finally {
			deleteFiles(newChanges);
		}
	}

	private static void deleteFiles(List<AbstractChangePackage> changePackages) {
		for (final AbstractChangePackage changePackage : changePackages) {
			if (changePackage instanceof FileBasedChangePackage) {
				WireFormat.deleteFiles((FileBasedChangePackage) changePackage);
			}
		}
	}

	/* Two copies: readers go on with the current one until the other has the new version. */
	private ESReplicaChange applyToSpare(ReplicaState current, List<AbstractChangePackage> newChanges,
		PrimaryVersionSpec head) throws ESException {
		final ReplicaState next = spare;
		if (next == null) {
			// a reader changed the model just now
			deleteFiles(newChanges);
			return reload(head);
		}
		final ESReplicaChange change;
		next.close();
		try {
			change = next.apply(newChanges, head);
		} catch (final RuntimeException ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: only the copy that nobody reads is damaged
			WorkspaceUtil.logException("Changes could not be applied to a replica. It is loaded again.", ex); //$NON-NLS-1$
			deleteFiles(newChanges);
			spare = null;
			return reload(head);
		} finally {
			next.open();
		}
		next.setState(changes.changed(change.getChangedTypes()));
		setState(next);
		spare = current;
		missing = newChanges;
		return change;
	}

	/*
	 * Brings the second copy up to the version of the first, or creates it. Waits for readers that still use it, but
	 * nobody waits for this.
	 */
	private void followWithSpare() {
		if (missing != null) {
			final List<AbstractChangePackage> newChanges = missing;
			final ReplicaState late = spare;
			missing = null;
			late.close();
			try {
				late.apply(newChanges, version);
				late.setState(state.getState());
			} catch (final RuntimeException ex) {
				// SUPPRESS CHECKSTYLE IllegalCatch: the other copy is right
				WorkspaceUtil.logException("The second copy of a replica failed. It is made again.", ex); //$NON-NLS-1$
				spare = null;
			} finally {
				late.open();
				deleteFiles(newChanges);
			}
		}
		final ReplicaState current = state;
		if (isSpareNeeded()) {
			// reads only, so others can read meanwhile
			final ReplicaState copy = newState(ModelUtil.clone(current.getProject()), version);
			copy.setState(current.getState());
			// a reader can have changed it meanwhile; it is loaded again then
			spare = current.isEdited() ? null : copy;
		}
	}

	private boolean isSpareNeeded() {
		final ReplicaState current = state;
		final ReplicaState other = spare;
		return twoCopies && !closed && !deleted && current != null && !current.isEdited()
			&& (other == null || other.isEdited());
	}

	private void dropSpare() {
		spare = null;
		if (missing != null) {
			deleteFiles(missing);
			missing = null;
		}
	}

	private ESReplicaChange apply(ReplicaState current, List<AbstractChangePackage> newChanges, PrimaryVersionSpec head)
		throws ESException {
		current.close();
		try {
			final ESReplicaChange change = current.apply(newChanges, head);
			current.setState(changes.changed(change.getChangedTypes()));
			version = head;
			return change;
		} catch (final RuntimeException ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: the model is half changed; readers wait for another one
			WorkspaceUtil.logException("Changes could not be applied to a replica. It is loaded again.", ex); //$NON-NLS-1$
			try {
				return reload(head);
			} catch (final ESException failure) {
				useSavedModel();
				throw failure;
			}
		} finally {
			current.open();
		}
	}

	private void useSavedModel() {
		final ReplicaFile.Saved saved = loadSaved();
		setLoaded(saved == null ? null : newState(saved.project(), saved.version()));
	}

	private ESReplicaChange reload(PrimaryVersionSpec head) throws ESException {
		if (notAccepted != null && nextLoad - System.nanoTime() > 0) {
			throw notAccepted;
		}
		final PrimaryVersionSpec old = version;
		// frees the memory before the new model arrives
		dropSpare();
		setLoaded(load(head));
		return ReplicaState.Change.reloaded(old, head);
	}

	/* The model that the server has now, if the application can read it. The caller lets readers see it. */
	private ReplicaState load(PrimaryVersionSpec head) throws ESException {
		try {
			final Project project = loadProject(head);
			final Set<String> others = findNotAccepted(project.eAllContents());
			if (others.isEmpty()) {
				notAccepted = null;
				return newState(project, head);
			}
			notAccepted = new ESPackageNotAcceptedException(MessageFormat.format(
				"Version {0} of the project uses a metamodel that this application doesn''t accept: {1}", //$NON-NLS-1$
				String.valueOf(head.getIdentifier()), String.join(", ", others)), others); //$NON-NLS-1$
			nextLoad = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(NOT_ACCEPTED_RETRY_MS);
			throw notAccepted;
		} catch (final RuntimeException ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: for example because the application doesn't have the metamodel
			throw failed(ex);
		}
	}

	private ReplicaFile.Saved loadSaved() {
		final ReplicaFile.Saved saved = file == null ? null : file.load();
		return saved == null || !findNotAccepted(saved.project().eAllContents()).isEmpty() ? null : saved;
	}

	private Set<String> findNotAccepted(Iterator<EObject> elements) {
		final Set<String> others = new TreeSet<String>();
		if (acceptedPackages == null) {
			return others;
		}
		final Set<EPackage> seen = new HashSet<EPackage>();
		seen.add(EcorePackage.eINSTANCE);
		while (elements.hasNext()) {
			final EPackage ePackage = elements.next().eClass().getEPackage();
			if (seen.add(ePackage) && !acceptedPackages.test(ePackage)) {
				others.add(ePackage.getNsURI());
			}
		}
		return others;
	}

	/* whether all elements that the changes create are of accepted packages */
	private boolean isAccepted(List<AbstractChangePackage> newChanges) {
		if (acceptedPackages == null) {
			return true;
		}
		for (final AbstractChangePackage changePackage : newChanges) {
			final ESCloseableIterable<AbstractOperation> operations = changePackage.operations();
			try {
				for (final AbstractOperation operation : operations.iterable()) {
					for (final AbstractOperation leaf : operation.getLeafOperations()) {
						if (leaf instanceof final CreateDeleteOperation create && create.getModelElement() != null
							&& !isAccepted(create.getModelElement())) {
							return false;
						}
					}
				}
			} finally {
				operations.close();
			}
		}
		return true;
	}

	private boolean isAccepted(EObject tree) {
		return findNotAccepted(Collections.singleton(tree).iterator()).isEmpty()
			&& findNotAccepted(tree.eAllContents()).isEmpty();
	}

	private Project loadProject(PrimaryVersionSpec head) throws ESException {
		final Project project = call(
			(server, id) -> server.getProject(id, ModelUtil.clone(projectId), ModelUtil.clone(head)));
		if (project == null) {
			throw new ESException("The server returned no project"); //$NON-NLS-1$
		}
		return project;
	}

	private PrimaryVersionSpec resolveHead(PrimaryVersionSpec base) throws ESException {
		return call((server, id) -> server.resolveVersionSpec(id, ModelUtil.clone(projectId),
			Versions.createHEAD(base)));
	}

	private static boolean isSameContent(PrimaryVersionSpec one, PrimaryVersionSpec other) {
		final long first = one.getProjectStateChecksum();
		final long second = other.getProjectStateChecksum();
		return first == second || !ReplicaFile.isKnown(first) || !ReplicaFile.isKnown(second);
	}

	/* of the server's checksums, or null if it isn't known */
	private TimeZone getTimeZone() {
		final TimeZone told = ServerTimeZones.get(serverInfo);
		return told != null || file == null ? told : file.getTimeZone();
	}

	private void verify() throws ESException {
		final ReplicaState current = state;
		final PrimaryVersionSpec verified = version;
		boolean right;
		try {
			// reads only, so others can read meanwhile
			right = ReplicaFile.hasChecksum(current.getProject(), verified, getTimeZone());
			final ReplicaState other = spare;
			if (right && other != null && !other.isEdited()
				&& !ReplicaFile.hasChecksum(other.getProject(), verified, getTimeZone())) {
				WorkspaceUtil.logWarning(MessageFormat.format(
					"The second copy of version {0} of a replica has a wrong checksum. It is made again.", //$NON-NLS-1$
					verified.getIdentifier()), null);
				spare = null;
			}
		} catch (final SerializationException ex) {
			WorkspaceUtil.logException("The checksum of a replica could not be computed", ex); //$NON-NLS-1$
			right = true;
		}
		verifiedAt = System.nanoTime();
		verifiedVersion = verified;
		if (!right) {
			WorkspaceUtil.logWarning(MessageFormat.format(
				"Version {0} of a replica has a wrong checksum. It is loaded again.", verified.getIdentifier()), null); //$NON-NLS-1$
			try {
				final ESReplicaChange change = reload(resolveHead(verified));
				tell(() -> listener.changed(this, change));
			} catch (final ESException ex) {
				// not verified, so that it is tried again
				verifiedVersion = null;
				outOfDate(ex);
				throw ex;
			}
		}
	}

	private void save() throws IOException {
		final ReplicaState current = state;
		if (file == null || current == null || version == savedVersion || current.isEdited()) {
			return;
		}
		savedAt = System.nanoTime();
		file.save(current.getProject(), version, ServerTimeZones.get(serverInfo));
		savedVersion = version;
	}

	private void projectDeleted(ESException reason) {
		synchronized (this) {
			if (deleted) {
				return;
			}
			deleted = true;
			problem = reason;
			notifyAll();
		}
		watch.close();
		tell(() -> listener.projectDeleted(this));
	}

	private void tell(Runnable event) {
		if (listener == null) {
			return;
		}
		updating.lock();
		try {
			event.run();
		} catch (final RuntimeException ex) {
			// SUPPRESS CHECKSTYLE IllegalCatch: code of the application
			WorkspaceUtil.logException("A listener of a replica failed", ex); //$NON-NLS-1$
		} finally {
			updating.unlock();
		}
	}

	/* The session */

	private <T> T call(Call<T> call) throws ESException {
		final SessionId current = signIn();
		try {
			return call.run(connectionManager, current);
		} catch (final UnknownSessionException | SessionTimedOutException ex) {
			forget(current);
			return call.run(connectionManager, signIn());
		}
	}

	private void forget(SessionId lost) {
		signingIn.lock();
		try {
			if (session == lost) {
				session = null;
			}
		} finally {
			signingIn.unlock();
		}
	}

	/* so that the server doesn't count it as an active session any more */
	private void signOut() {
		final SessionId current = session;
		final ESException reason = problem;
		if (current == null || reason != null && !(reason instanceof ESPackageNotAcceptedException)) {
			return;
		}
		try {
			connectionManager.logout(current);
		} catch (final ESException ex) {
			// the session times out
			return;
		} finally {
			forget(current);
		}
	}

	private SessionId signIn() throws ESException {
		signingIn.lock();
		try {
			if (session != null) {
				return session;
			}
			if (refused != null && nextSignIn - System.nanoTime() > 0) {
				throw refused;
			}
			// encrypted each time, because the server's certificate can have been replaced
			session = connectionManager.logIn(user, KeyStoreManager.getInstance().encrypt(password, serverInfo),
				ModelUtil.clone(serverInfo), Configuration.getVersioningInfo().getClientVersion()).getSessionId();
			refused = null;
			signInRetry = FIRST_RETRY_MS;
			return session;
		} catch (final ESAccessDeniedException ex) {
			refused = ex;
			nextSignIn = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REFUSED_RETRY_MS);
			throw ex;
		} finally {
			signingIn.unlock();
		}
	}

	/** Connects the watch with this replica. */
	private final class Watched implements WatchedProject {

		public ConnectionManager getConnectionManager() {
			return connectionManager;
		}

		public ProjectId getProjectId() {
			return ModelUtil.clone(projectId);
		}

		public PrimaryVersionSpec getBaseVersion() {
			return version;
		}

		public SessionId getSession() {
			signingIn.lock();
			try {
				if (session == null && nextSignIn - System.nanoTime() > 0) {
					return null;
				}
				return signIn();
			} catch (final ESException ex) {
				problem = ex;
				if (refused == null) {
					nextSignIn = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(signInRetry);
					signInRetry = Math.min(LAST_RETRY_MS, 2 * signInRetry);
				}
				return null;
			} finally {
				signingIn.unlock();
			}
		}

		public void signInAgain(SessionId lost) {
			forget(lost);
		}

		@Override
		public boolean isSame(PrimaryVersionSpec head, PrimaryVersionSpec base) {
			return head.equals(base) && isSameContent(head, base);
		}

		public void newVersion(PrimaryVersionSpec newVersion, String author) {
			hear();
		}

		@Override
		public void contact() {
			synchronized (ReplicaImpl.this) {
				if (heard == received && !deleted) {
					lastCurrent = Instant.now();
					problem = null;
				}
			}
		}

		public void deleted() {
			projectDeleted(new ESProjectNotFoundException("The project was deleted on the server")); //$NON-NLS-1$
		}
	}
}
