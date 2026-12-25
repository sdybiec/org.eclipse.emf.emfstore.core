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
package org.eclipse.emf.emfstore.internal.server.admin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.emfstore.internal.admin.BackupArchive;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.ServerConfiguration;
import org.eclipse.emf.emfstore.internal.server.core.MonitorProvider;
import org.eclipse.emf.emfstore.internal.server.core.subinterfaces.FileTransferSubInterfaceImpl;
import org.eclipse.emf.emfstore.internal.server.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.ServerSpace;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.ACOrgUnit;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.Role;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.RolesFactory;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.RolesPackage;
import org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.ServerAdmin;

/**
 * Keeps deleted projects for a while. Each has a folder of its own with its files and a note with its name, when it was
 * deleted and who had which role. Folders are only renamed, so that a crash at any moment leaves the project either on the
 * server or in the trash; {@link #recover()} finishes what was interrupted.
 * <p>
 * Whoever deletes, replaces or restores a project holds the monitor for file transfers and the main one.
 */
public final class Trash {

	static final String FOLDER = "trash"; //$NON-NLS-1$
	private static final String NOTE = "deleted.json"; //$NON-NLS-1$
	private static final String TEMPORARY = "."; //$NON-NLS-1$
	private static final String ID = "id"; //$NON-NLS-1$
	private static final String NAME = "name"; //$NON-NLS-1$
	private static final String DELETED = "deleted"; //$NON-NLS-1$
	private static final String ROLES = "roles"; //$NON-NLS-1$
	private static final String ROLE = "role"; //$NON-NLS-1$
	private static final String ATTACHMENTS_STAY = "attachmentsStay"; //$NON-NLS-1$
	private static final int NOT_FOUND = 404;
	private static final int CONFLICT = 409;

	private final Path home;
	private final Path folder;
	private final ServerSpace serverSpace;

	/**
	 * @param home the server's folder
	 * @param serverSpace the server's projects
	 */
	public Trash(Path home, ServerSpace serverSpace) {
		this.home = home.toAbsolutePath().normalize();
		this.serverSpace = serverSpace;
		folder = this.home.resolve(FOLDER);
	}

	/**
	 * Returns whether deleted projects are kept: unless it is turned off, or the data isn't in files.
	 *
	 * @return true if they go to the trash
	 */
	public boolean isUsed() {
		return getKeepDays() > 0 && Backups.isInFiles(serverSpace.eResource());
	}

	/* how long a deleted project is kept; 0 if not at all */
	static long getKeepDays() {
		final String value = ServerConfiguration.getAdminSetting(ServerConfiguration.TRASH_KEEP_DAYS,
			ServerConfiguration.TRASH_KEEP_DAYS_DEFAULT);
		try {
			final long days = Long.parseLong(value);
			if (days >= 0) {
				return days;
			}
		} catch (final NumberFormatException ex) {
			// reported below
		}
		ModelUtil.logWarning(ServerConfiguration.TRASH_KEEP_DAYS + " has to be a number of days, not " + value); //$NON-NLS-1$
		return Long.parseLong(ServerConfiguration.TRASH_KEEP_DAYS_DEFAULT);
	}

	static boolean isTemporary(Path home, Path file) {
		return file.startsWith(home.resolve(FOLDER)) && file.getNameCount() > home.getNameCount() + 1
			&& file.getName(home.getNameCount() + 1).toString().startsWith(TEMPORARY);
	}

	/* A folder on the same disk as the server's data. The next start deletes it if the caller can't. */
	Path createWorkFolder() throws IOException {
		final Path result = folder.resolve(TEMPORARY + UUID.randomUUID());
		Files.createDirectories(result);
		BackupArchive.restrict(folder, true);
		BackupArchive.restrict(result, true);
		return result;
	}

	// ---- to the trash

	/**
	 * Notes that a project is going to be deleted. Its files stay where they are until {@link #fill(String)}.
	 *
	 * @param project the project, with its roles
	 * @param attachmentsStay whether the attachments stay in the server's folder
	 * @return the name of the entry
	 * @throws IOException if the note can't be written
	 */
	public String prepare(ProjectHistory project, boolean attachmentsStay) throws IOException {
		final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		final String id = project.getProjectId().getId();
		final String entry = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC).format(now) //$NON-NLS-1$
			+ '-' + id;
		final Path written = createWorkFolder();
		final Path note = written.resolve(NOTE);
		Files.writeString(note, Json.write(Json.object(NAME, project.getProjectName(), ID, id, DELETED,
			now, ATTACHMENTS_STAY, attachmentsStay, ROLES, getRoles(serverSpace, id))));
		BackupArchive.restrict(note, false);
		Files.move(written, folder.resolve(entry), StandardCopyOption.ATOMIC_MOVE);
		return entry;
	}

	/**
	 * Moves the files of a project that the server no longer lists.
	 *
	 * @param entry the name of the entry
	 * @throws IOException if they can't be moved; the next start tries again
	 */
	public void fill(String entry) throws IOException {
		final Map<String, Object> note = readNote(entry);
		final String id = (String) note.get(ID);
		detach(id);
		final Path source = getProjectFolder(id);
		final Path target = folder.resolve(entry).resolve(source.getFileName());
		if (!Files.exists(target)) {
			Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
		}
		final Path attachments = target.resolve(FileTransferSubInterfaceImpl.ATTACHMENT_FOLDER);
		if (Boolean.TRUE.equals(note.get(ATTACHMENTS_STAY)) && Files.exists(attachments)) {
			Files.createDirectories(source);
			Files.move(attachments, source.resolve(attachments.getFileName()), StandardCopyOption.ATOMIC_MOVE);
			ModelUtil.logInfo("The attachments of the deleted project stay in " + source); //$NON-NLS-1$
		}
	}

	/**
	 * Forgets an entry without files, because the project was not deleted after all.
	 *
	 * @param entry the name of the entry
	 */
	public void discard(String entry) {
		try {
			delete(entry);
		} catch (final IOException ex) {
			// the next start does it
			ModelUtil.logException("Could not delete " + folder.resolve(entry), ex); //$NON-NLS-1$
		}
	}

	private Path getProjectFolder(String id) {
		return home.resolve(StorageFolder.getFolderName(id));
	}

	/* The running server forgets the files, but doesn't delete them. */
	private void detach(String id) {
		final ResourceSet resourceSet = serverSpace.eResource().getResourceSet();
		final Path projectFolder = getProjectFolder(id);
		for (final Resource resource : new ArrayList<Resource>(resourceSet.getResources())) {
			final URI uri = resourceSet.getURIConverter().normalize(resource.getURI());
			if (uri.isFile() && Path.of(uri.toFileString()).toAbsolutePath().normalize().startsWith(projectFolder)) {
				resourceSet.getResources().remove(resource);
			}
		}
	}

	// ---- back from the trash

	/* Puts a project back as it was, with the roles of users and groups who still exist. */
	Map<String, Object> restore(String entry) throws AdminException, IOException {
		checkExists(entry);
		final Map<String, Object> note = readNote(entry);
		final String id = (String) note.get(ID);
		if (find(id) != null) {
			throw new AdminException(CONFLICT, "The server has a project with this id. " //$NON-NLS-1$
				+ "Delete that one first; it goes to the trash, too."); //$NON-NLS-1$
		}
		final StorageFolder stored = new StorageFolder(folder.resolve(entry));
		final Path source = stored.getProjectFolder(id);
		final ProjectHistory history = stored.getProject(id);
		if (history.getLastVersion().getProjectState() == null) {
			throw new AdminException(CONFLICT, "The project can't be read. The log says why. If the model has been " //$NON-NLS-1$
				+ "upgraded since, start a server with the old version of the model."); //$NON-NLS-1$
		}
		final Path target = getProjectFolder(id);
		if (Boolean.TRUE.equals(note.get(ATTACHMENTS_STAY)) && Files.exists(target)) {
			final Path attachments = target.resolve(FileTransferSubInterfaceImpl.ATTACHMENT_FOLDER);
			if (Files.exists(attachments)) {
				Files.move(attachments, source.resolve(attachments.getFileName()), StandardCopyOption.ATOMIC_MOVE);
			}
			Files.delete(target);
		}
		install(source, id, toMaps(note.get(ROLES)));
		discard(entry);
		return Json.object("restored", id, NAME, note.get(NAME), "version", //$NON-NLS-1$ //$NON-NLS-2$
			history.getLastVersion().getPrimarySpec().getIdentifier());
	}

	/* Adds a project that the server doesn't have yet. */
	void install(Path source, String id, List<Map<?, ?>> roles) throws AdminException, IOException {
		final Path target = getProjectFolder(id);
		if (Files.exists(target)) {
			throw new AdminException(CONFLICT, "Files of a deleted project are in the way. Move them away first: " //$NON-NLS-1$
				+ target);
		}
		Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
		ProjectHistory project = null;
		try {
			project = load(id);
			serverSpace.getProjects().add(project);
			addRoles(id, roles);
			serverSpace.save();
		} catch (final IOException ex) {
			serverSpace.getProjects().remove(project);
			removeRoles(id);
			detach(id);
			Files.move(target, source, StandardCopyOption.ATOMIC_MOVE);
			throw ex;
		}
	}

	/* Exchanges the files of a project. The server goes on listing it, so its roles stay. Returns the entry of the old one. */
	String replace(ProjectHistory current, Path source) throws IOException {
		final String id = current.getProjectId().getId();
		final Path target = getProjectFolder(id);
		final String entry = prepare(current, false);
		final Path old = folder.resolve(entry).resolve(target.getFileName());
		Files.move(target, old, StandardCopyOption.ATOMIC_MOVE);
		final int index = serverSpace.getProjects().indexOf(current);
		final List<Resource> before = new ArrayList<Resource>(serverSpace.eResource().getResourceSet().getResources());
		boolean moved = false;
		try {
			Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
			moved = true;
			detach(id);
			serverSpace.getProjects().set(index, load(id));
			return entry;
		} catch (final IOException ex) {
			if (moved) {
				Files.move(target, source, StandardCopyOption.ATOMIC_MOVE);
			}
			Files.move(old, target, StandardCopyOption.ATOMIC_MOVE);
			final List<Resource> resources = serverSpace.eResource().getResourceSet().getResources();
			before.removeAll(resources);
			resources.addAll(before);
			discard(entry);
			throw ex;
		}
	}

	private ProjectHistory load(String id) throws IOException {
		return (ProjectHistory) StorageFolder.load(serverSpace.eResource().getResourceSet(),
			StorageFolder.getHistoryURI(id));
	}

	private ProjectHistory find(String id) {
		for (final ProjectHistory project : serverSpace.getProjects()) {
			if (project.getProjectId().getId().equals(id)) {
				return project;
			}
		}
		return null;
	}

	// ---- roles

	private static List<ACOrgUnit<?>> getUnits(ServerSpace space) {
		final List<ACOrgUnit<?>> result = new ArrayList<ACOrgUnit<?>>(space.getUsers());
		result.addAll(space.getGroups());
		return result;
	}

	/* who has which role in a project */
	static List<Object> getRoles(ServerSpace space, String projectId) {
		final List<Object> result = new ArrayList<Object>();
		for (final ACOrgUnit<?> unit : getUnits(space)) {
			for (final Role role : unit.getRoles()) {
				if (!(role instanceof ServerAdmin)
					&& role.getProjects().stream().anyMatch(project -> project.getId().equals(projectId))) {
					result.add(Json.object(ID, unit.getId().getId(), NAME, unit.getName(), ROLE,
						role.eClass().getName()));
				}
			}
		}
		return result;
	}

	static List<Map<?, ?>> toMaps(Object list) {
		final List<Map<?, ?>> result = new ArrayList<Map<?, ?>>();
		for (final Object item : (List<?>) list) {
			result.add((Map<?, ?>) item);
		}
		return result;
	}

	private void addRoles(String projectId, List<Map<?, ?>> roles) {
		for (final Map<?, ?> stored : roles) {
			final EClassifier type = RolesPackage.eINSTANCE.getEClassifier((String) stored.get(ROLE));
			for (final ACOrgUnit<?> unit : getUnits(serverSpace)) {
				// a server administrator has every right already
				if (!unit.getId().getId().equals(stored.get(ID)) || !(type instanceof EClass)
					|| unit.getRoles().stream().anyMatch(ServerAdmin.class::isInstance)) {
					continue;
				}
				final ProjectId id = ModelFactory.eINSTANCE.createProjectId();
				id.setId(projectId);
				unit.getRoles().stream().filter(role -> role.eClass() == type).findFirst().orElseGet(() -> {
					final Role created = (Role) RolesFactory.eINSTANCE.create((EClass) type);
					unit.getRoles().add(created);
					return created;
				}).getProjects().add(id);
			}
		}
	}

	private void removeRoles(String projectId) {
		for (final ACOrgUnit<?> unit : getUnits(serverSpace)) {
			for (final Role role : new ArrayList<Role>(unit.getRoles())) {
				if (role.getProjects().removeIf(project -> project.getId().equals(projectId))
					&& role.getProjects().isEmpty() && !(role instanceof ServerAdmin)) {
					unit.getRoles().remove(role);
				}
			}
		}
	}

	// ---- what is in it

	private List<String> getEntries() throws IOException {
		if (!Files.isDirectory(folder)) {
			return Collections.emptyList();
		}
		try (Stream<Path> files = Files.list(folder)) {
			return files.filter(Files::isDirectory).map(file -> file.getFileName().toString())
				.filter(name -> !name.startsWith(TEMPORARY)).sorted(Collections.reverseOrder()).toList();
		}
	}

	private Map<String, Object> readNote(String entry) throws IOException {
		final Path note = folder.resolve(entry).resolve(NOTE);
		try {
			final Map<String, Object> result = Json.parseObject(Files.readString(note));
			if (result.get(ID) instanceof String && result.get(ROLES) instanceof List) {
				Instant.parse(String.valueOf(result.get(DELETED)));
				return result;
			}
		} catch (final IllegalArgumentException | java.time.DateTimeException ex) {
			throw new IOException(note + " is damaged.", ex); //$NON-NLS-1$
		}
		throw new IOException(note + " is damaged."); //$NON-NLS-1$
	}

	private void checkExists(String entry) throws AdminException, IOException {
		// the name comes from outside, so it must not become a path
		if (!getEntries().contains(entry)) {
			throw new AdminException(NOT_FOUND, "There is nothing called " + entry + " in the trash."); //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	List<Object> list() throws IOException {
		final long days = getKeepDays();
		final List<Object> result = new ArrayList<Object>();
		for (final String entry : getEntries()) {
			final Map<String, Object> note;
			try {
				note = readNote(entry);
			} catch (final IOException ex) {
				if (!Files.exists(folder.resolve(entry))) {
					// purged meanwhile
					continue;
				}
				// purging it still works
				ModelUtil.logException("Could not read the trash", ex); //$NON-NLS-1$
				result.add(Json.object(NAME, "(damaged)", DELETED, null, "until", null, "bytes", getBytes(entry), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					"entry", entry)); //$NON-NLS-1$
				continue;
			}
			final Instant deleted = Instant.parse((String) note.get(DELETED)).truncatedTo(ChronoUnit.SECONDS);
			result.add(Json.object(NAME, note.get(NAME), DELETED, deleted,
				"until", days == 0 ? null : deleted.plus(Duration.ofDays(days)), "bytes", getBytes(entry), //$NON-NLS-1$ //$NON-NLS-2$
				"entry", entry)); //$NON-NLS-1$
		}
		return result;
	}

	private long getBytes(String entry) throws IOException {
		long result = 0;
		try (Stream<Path> files = Files.walk(folder.resolve(entry))) {
			for (final Path file : files.filter(Files::isRegularFile).toList()) {
				result += Files.size(file);
			}
		} catch (final java.io.UncheckedIOException | java.nio.file.NoSuchFileException ex) {
			// purged or restored meanwhile
			return result;
		}
		return result;
	}

	// ---- for good

	/* deletes one entry, or all */
	List<Object> purge(String entry) throws AdminException, IOException {
		if (entry != null) {
			checkExists(entry);
		}
		final List<Object> result = new ArrayList<Object>();
		for (final String name : entry == null ? getEntries() : Collections.singletonList(entry)) {
			delete(name);
			result.add(name);
		}
		return result;
	}

	/**
	 * Deletes the projects that have been in the trash for long enough.
	 */
	public void purgeExpired() {
		final long days = getKeepDays();
		if (days == 0) {
			return;
		}
		try {
			final Instant limit = Instant.now().minus(Duration.ofDays(days));
			for (final String entry : getEntries()) {
				try {
					final Map<String, Object> note = readNote(entry);
					if (Instant.parse((String) note.get(DELETED)).isBefore(limit)) {
						delete(entry);
						ModelUtil.logInfo("Deleted project " + note.get(NAME) + " from the trash after " + days //$NON-NLS-1$ //$NON-NLS-2$
							+ " days"); //$NON-NLS-1$
					}
				} catch (final IOException ex) {
					ModelUtil.logException("Could not empty the trash", ex); //$NON-NLS-1$
				}
			}
		} catch (final IOException ex) {
			ModelUtil.logException("Could not empty the trash", ex); //$NON-NLS-1$
		}
	}

	private void delete(String entry) throws IOException {
		final Path temporary = folder.resolve(TEMPORARY + entry);
		// no backup may have half of it
		synchronized (MonitorProvider.getInstance().getMonitor()) {
			Files.move(folder.resolve(entry), temporary, StandardCopyOption.ATOMIC_MOVE);
		}
		BackupArchive.clear(temporary, true);
	}

	/**
	 * Finishes or undoes what a crash interrupted. To be called before the server accepts calls.
	 *
	 * @throws IOException if the trash can't be read
	 */
	public void recover() throws IOException {
		if (!Files.isDirectory(folder) || !Backups.isInFiles(serverSpace.eResource())) {
			return;
		}
		try (Stream<Path> files = Files.list(folder)) {
			for (final Path file : files.filter(name -> name.getFileName().toString().startsWith(TEMPORARY)).toList()) {
				BackupArchive.clear(file, true);
			}
		}
		for (final String entry : getEntries()) {
			try {
				recover(entry);
			} catch (final IOException ex) {
				ModelUtil.logException("Could not finish moving " + entry + " to the trash", ex); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
	}

	private void recover(String entry) throws IOException {
		final Map<String, Object> note = readNote(entry);
		final String id = (String) note.get(ID);
		final Path live = getProjectFolder(id);
		final Path kept = folder.resolve(entry).resolve(live.getFileName());
		boolean listed = false;
		// without loading them, because the files may be missing now
		for (final ProjectHistory project : ((InternalEList<ProjectHistory>) serverSpace.getProjects()).basicList()) {
			listed |= isProject(project, id);
		}
		if (listed && Files.exists(kept) && !Files.exists(live)) {
			// it was being replaced
			Files.move(kept, live, StandardCopyOption.ATOMIC_MOVE);
			delete(entry);
		} else if (!Files.exists(kept) && (listed || !Files.exists(live))) {
			// not deleted yet, or restored
			delete(entry);
		} else if (!listed) {
			fill(entry);
		}
	}

	private static boolean isProject(ProjectHistory project, String id) {
		return project.eIsProxy() ? ((InternalEObject) project).eProxyURI().trimFragment()
			.equals(StorageFolder.getHistoryURI(id)) : project.getProjectId().getId().equals(id);
	}
}
