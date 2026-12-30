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
package org.eclipse.emf.emfstore.client.directory;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESLocalProject;
import org.eclipse.emf.emfstore.client.util.RunESCommand;
import org.eclipse.emf.emfstore.common.model.ESModelElementId;
import org.eclipse.emf.emfstore.common.model.ESObjectContainer;

/**
 * The folder API: reads and changes a project's folder tree.
 * <p>
 * The tree is part of the project's model: the {@link ProjectDirectory root} is a top-level model element,
 * directories contain directories and {@link Element elements}, and each element contains one model element,
 * such as a document. EMFStore records, syncs and merges folder changes like any other change, offline
 * included.
 * </p>
 * <p>
 * Changes run as EMFStore commands and reads run through {@link RunESCommand#runReadOnly(Callable)}, so the
 * API can be used with and without a transactional editing domain. A refused change throws
 * {@link DirectoryException} and changes nothing.
 * </p>
 * <p>
 * Paths are absolute and use {@code /}, such as {@code /reports/2026}. A name must not be empty, must not
 * contain {@code /} and must not be {@code .} or {@code ..}; names are unique within a directory and compared
 * exactly, including case.
 * </p>
 */
public final class ProjectDirectories {

	private static final String SEPARATOR = "/"; //$NON-NLS-1$

	private ProjectDirectories() {
	}

	/**
	 * Returns the project's root directory.
	 * <p>
	 * If two clients each created a root before syncing, the project has two; this returns the same one on every
	 * client, the one with the lowest model element id.
	 * </p>
	 *
	 * @param project the project
	 * @return the root, or {@code null} if the project has none yet
	 */
	public static ProjectDirectory getRoot(final ESLocalProject project) {
		return RunESCommand.runReadOnly(new Callable<ProjectDirectory>() {
			public ProjectDirectory call() {
				return root(project);
			}
		});
	}

	/**
	 * Returns the project's root directory, creating it if the project has none.
	 * <p>
	 * Create the root before sharing a project, so that it is part of the first version and every client gets
	 * the same one.
	 * </p>
	 *
	 * @param project the project
	 * @return the root
	 */
	public static ProjectDirectory ensureRoot(final ESLocalProject project) {
		final ProjectDirectory existing = getRoot(project);
		if (existing != null) {
			return existing;
		}
		return RunESCommand.runWithResult(new Callable<ProjectDirectory>() {
			public ProjectDirectory call() {
				final ProjectDirectory current = root(project);
				if (current != null) {
					return current;
				}
				final ProjectDirectory root = DirectoryFactory.eINSTANCE.createProjectDirectory();
				project.getModelElements().add(root);
				return root;
			}
		});
	}

	/**
	 * Returns the top-level model elements that are not in the folder tree.
	 *
	 * @param project the project
	 * @return the elements, in the project's order
	 */
	public static List<EObject> getUnfiled(final ESLocalProject project) {
		return RunESCommand.runReadOnly(new Callable<List<EObject>>() {
			public List<EObject> call() {
				final List<EObject> unfiled = new ArrayList<EObject>();
				for (final EObject element : project.getModelElements()) {
					if (!(element instanceof ProjectDirectory)) {
						unfiled.add(element);
					}
				}
				return unfiled;
			}
		});
	}

	/**
	 * Finds the entry at a path.
	 *
	 * @param project the project
	 * @param path an absolute path; {@code /} is the root
	 * @return the entry, or {@code null} if there is none or the project has no root
	 */
	public static Node find(final ESLocalProject project, final String path) {
		return RunESCommand.runReadOnly(new Callable<Node>() {
			public Node call() {
				final ProjectDirectory root = root(project);
				return root == null ? null : resolve(root, segments(path));
			}
		});
	}

	/**
	 * Finds the {@link Element} that contains a model element.
	 *
	 * @param content a model element
	 * @return the element entry, or {@code null} if the model element is not filed
	 */
	public static Element findElement(final EObject content) {
		return RunESCommand.runReadOnly(new Callable<Element>() {
			public Element call() {
				return content.eContainer() instanceof Element ? (Element) content.eContainer() : null;
			}
		});
	}

	/**
	 * Returns the directory at a path, creating it and any missing parents. Creates the root if needed.
	 *
	 * @param project the project
	 * @param path an absolute path
	 * @return the directory
	 * @throws DirectoryException if a name is invalid or an entry on the path is an element
	 */
	public static Directory mkdirs(final ESLocalProject project, final String path) throws DirectoryException {
		final List<String> names = segments(path);
		for (final String name : names) {
			checkName(name);
		}
		final ProjectDirectory root = ensureRoot(project);
		return RunESCommand.WithException.runWithResult(DirectoryException.class, new Callable<Directory>() {
			public Directory call() throws DirectoryException {
				Directory current = root;
				for (final String name : names) {
					final Node child = current.getChild(name);
					if (child == null) {
						break;
					}
					if (!(child instanceof Directory)) {
						throw new DirectoryException(MessageFormat.format(
							Messages.NOT_A_DIRECTORY, child.getPath()));
					}
					current = (Directory) child;
				}
				current = root;
				for (final String name : names) {
					Node child = current.getChild(name);
					if (child == null) {
						final Directory created = DirectoryFactory.eINSTANCE.createDirectory();
						created.setName(name);
						current.getChildren().add(created);
						child = created;
					}
					current = (Directory) child;
				}
				return current;
			}
		});
	}

	/**
	 * Files a model element in a directory, under a new {@link Element}. The model element is moved out of its
	 * current container, for example the project's top level.
	 *
	 * @param project the project
	 * @param directory a directory of the project's tree
	 * @param name the entry's name
	 * @param content the model element: not a folder-tree object, and not already filed
	 * @return the new element entry
	 * @throws DirectoryException if the name is invalid or taken, or the content cannot be filed
	 */
	public static Element add(final ESLocalProject project, final Directory directory, final String name,
		final EObject content) throws DirectoryException {
		checkName(name);
		return RunESCommand.WithException.runWithResult(DirectoryException.class, new Callable<Element>() {
			public Element call() throws DirectoryException {
				checkInTree(project, directory);
				if (content instanceof Node) {
					throw new DirectoryException(Messages.CONTENT_IS_NODE);
				}
				if (content.eContainer() instanceof Element) {
					throw new DirectoryException(MessageFormat.format(Messages.ALREADY_FILED,
						((Element) content.eContainer()).getPath()));
				}
				checkFree(directory, name, null);
				final Element element = DirectoryFactory.eINSTANCE.createElement();
				element.setName(name);
				directory.getChildren().add(element);
				element.setContent(content);
				return element;
			}
		});
	}

	/**
	 * Moves an entry to another directory, optionally renaming it. The entry keeps its model element id.
	 *
	 * @param project the project
	 * @param node the entry to move; not the root
	 * @param target the new parent directory; not the entry itself or one of its subdirectories
	 * @param newName the new name, or {@code null} to keep the current one
	 * @throws DirectoryException if the move would create a cycle or the name is invalid or taken
	 */
	public static void move(final ESLocalProject project, final Node node, final Directory target,
		final String newName) throws DirectoryException {
		if (newName != null) {
			checkName(newName);
		}
		RunESCommand.WithException.run(DirectoryException.class, new Callable<Void>() {
			public Void call() throws DirectoryException {
				checkInTree(project, node);
				checkInTree(project, target);
				if (node instanceof ProjectDirectory) {
					throw new DirectoryException(Messages.ROOT_IMMUTABLE);
				}
				for (Node ancestor = target; ancestor != null; ancestor = ancestor.getParent()) {
					if (ancestor == node) {
						throw new DirectoryException(MessageFormat.format(Messages.CYCLE, node.getPath(),
							target.getPath()));
					}
				}
				final String name = newName == null ? node.getName() : newName;
				checkFree(target, name, node);
				if (!name.equals(node.getName())) {
					node.setName(name);
				}
				if (node.getParent() != target) {
					target.getChildren().add(node);
				}
				return null;
			}
		});
	}

	/**
	 * Renames an entry in place.
	 *
	 * @param project the project
	 * @param node the entry; not the root
	 * @param newName the new name
	 * @throws DirectoryException if the name is invalid or taken
	 */
	public static void rename(ESLocalProject project, Node node, String newName) throws DirectoryException {
		final Directory parent = getParentOf(node);
		if (parent == null) {
			throw new DirectoryException(Messages.ROOT_IMMUTABLE);
		}
		move(project, node, parent, newName);
	}

	/**
	 * Deletes an entry: a directory with everything below it, or an element with its model element.
	 *
	 * @param project the project
	 * @param node the entry; not the root
	 * @throws DirectoryException if the entry is the root or not in the project's tree
	 */
	public static void delete(final ESLocalProject project, final Node node) throws DirectoryException {
		RunESCommand.WithException.run(DirectoryException.class, new Callable<Void>() {
			public Void call() throws DirectoryException {
				checkInTree(project, node);
				if (node instanceof ProjectDirectory) {
					throw new DirectoryException(Messages.ROOT_IMMUTABLE);
				}
				node.getParent().getChildren().remove(node);
				return null;
			}
		});
	}

	/**
	 * Repairs what concurrent offline changes can leave behind after a merge: folds extra roots into the root
	 * {@link #getRoot} picks, puts entries that lost their directory into the root, and renames entries whose names clash within a directory. In each clash the entry
	 * with the lowest model element id keeps the name; the others get the first free name of the form
	 * {@code name (2)}, {@code name (3)} and so on, in id order.
	 * <p>
	 * The result depends only on the model, so every client computes the same repair. The fork calls this during
	 * sync, under the project lease, right after updating to head, so the repair is committed once and other
	 * clients receive it rather than repairing on their own. Calling it outside a sync can make two clients
	 * commit the same repair and conflict.
	 * </p>
	 *
	 * @param project the project
	 * @return the number of changes made; {@code 0} if the tree was consistent or the project has no root
	 */
	public static int repair(final ESLocalProject project) {
		final int needed = RunESCommand.runReadOnly(new Callable<Integer>() {
			public Integer call() {
				return Integer.valueOf(repairTree(project, false));
			}
		}).intValue();
		if (needed == 0) {
			return 0;
		}
		return RunESCommand.runWithResult(new Callable<Integer>() {
			public Integer call() {
				return Integer.valueOf(repairTree(project, true));
			}
		}).intValue();
	}

	/**
	 * Renames entries whose names clash within a directory, but only those that uncommitted local changes added, renamed
	 * or moved. An entry that others have too keeps its name, so this can't conflict with a repair by another client. Among
	 * several local entries the one with the lowest model element id keeps the name if it is free. EMFStore calls this after
	 * an update that is not part of a sync.
	 *
	 * @param project the project
	 * @return the number of entries renamed
	 * @since 2.13
	 */
	public static int renameUncommitted(final ESLocalProject project) {
		final int needed = RunESCommand.runReadOnly(new Callable<Integer>() {
			public Integer call() {
				return Integer.valueOf(renameUncommitted(project, false));
			}
		}).intValue();
		if (needed == 0) {
			return 0;
		}
		return RunESCommand.runWithResult(new Callable<Integer>() {
			public Integer call() {
				return Integer.valueOf(renameUncommitted(project, true));
			}
		}).intValue();
	}

	private static int renameUncommitted(ESLocalProject project, boolean apply) {
		if (repairAllNames(project, null, false) == 0) {
			return 0;
		}
		// this copies the project, but clashes are rare
		final ESObjectContainer<ESModelElementId> committed = project.getCommittedState();
		final Set<String> placed = new HashSet<String>();
		for (final EObject element : project.getAllModelElements()) {
			if (element instanceof Node && isPlacedLocally(project, (Node) element, committed)) {
				placed.add(idOf(project, element));
			}
		}
		return repairAllNames(project, placed, apply);
	}

	/** @return whether the entry is new, or has another name or directory than in the last version */
	private static boolean isPlacedLocally(ESLocalProject project, Node node,
		ESObjectContainer<ESModelElementId> committed) {
		final Node before = (Node) committed.getModelElement(project.getModelElementId(node));
		if (before == null || !Objects.equals(before.getName(), node.getName())) {
			return true;
		}
		final ESModelElementId parentBefore = before.getParent() == null ? null
			: committed.getModelElementId(before.getParent());
		final ESModelElementId parent = node.getParent() == null ? null : project.getModelElementId(node.getParent());
		return !Objects.equals(parentBefore, parent);
	}

	private static int repairAllNames(ESLocalProject project, Set<String> movable, boolean apply) {
		int changes = 0;
		for (final EObject element : new ArrayList<EObject>(project.getModelElements())) {
			if (element instanceof ProjectDirectory) {
				changes += repairNames(project, (Directory) element, movable, apply);
			}
		}
		return changes;
	}

	static int repairTree(ESLocalProject project, boolean apply) {
		final List<ProjectDirectory> roots = new ArrayList<ProjectDirectory>();
		// a merge puts an entry moved into a directory that another user deleted at the project's top level
		final List<Node> strays = new ArrayList<Node>();
		for (final EObject element : project.getModelElements()) {
			if (element instanceof ProjectDirectory) {
				roots.add((ProjectDirectory) element);
			} else if (element instanceof Node) {
				strays.add((Node) element);
			}
		}
		if (roots.isEmpty()) {
			return 0;
		}
		sortById(project, roots);
		sortById(project, strays);
		final ProjectDirectory root = roots.get(0);
		int changes = 0;
		for (final ProjectDirectory extra : roots.subList(1, roots.size())) {
			changes += 1 + extra.getChildren().size();
			if (apply) {
				final List<Node> moved = new ArrayList<Node>(extra.getChildren());
				root.getChildren().addAll(moved);
				project.getModelElements().remove(extra);
			}
		}
		changes += strays.size();
		if (apply) {
			root.getChildren().addAll(strays);
		}
		if (!apply && changes > 0) {
			return changes;
		}
		return changes + repairNames(project, root, null, apply);
	}

	/** @param movable the ids of the entries that may be renamed, or {@code null} for all */
	private static int repairNames(ESLocalProject project, Directory directory, Set<String> movable, boolean apply) {
		int changes = 0;
		final Map<String, List<Node>> byName = new LinkedHashMap<String, List<Node>>();
		final Set<String> taken = new HashSet<String>();
		for (final Node child : directory.getChildren()) {
			if (child.getName() == null) {
				continue;
			}
			taken.add(child.getName());
			List<Node> sameName = byName.get(child.getName());
			if (sameName == null) {
				sameName = new ArrayList<Node>();
				byName.put(child.getName(), sameName);
			}
			sameName.add(child);
		}
		for (final Map.Entry<String, List<Node>> entry : byName.entrySet()) {
			final List<Node> sameName = entry.getValue();
			if (sameName.size() < 2) {
				continue;
			}
			sortById(project, sameName);
			for (final Node clash : toRename(project, sameName, movable)) {
				changes++;
				if (apply) {
					final String free = freeName(entry.getKey(), taken);
					taken.add(free);
					clash.setName(free);
				}
			}
		}
		for (final Node child : new ArrayList<Node>(directory.getChildren())) {
			if (child instanceof Directory) {
				changes += repairNames(project, (Directory) child, movable, apply);
			}
		}
		return changes;
	}

	private static List<Node> toRename(ESLocalProject project, List<Node> sameName, Set<String> movable) {
		if (movable == null) {
			return sameName.subList(1, sameName.size());
		}
		final List<Node> result = new ArrayList<Node>();
		for (final Node node : sameName) {
			if (movable.contains(idOf(project, node))) {
				result.add(node);
			}
		}
		return result.size() == sameName.size() ? result.subList(1, result.size()) : result;
	}

	private static String freeName(String name, Set<String> taken) {
		for (int suffix = 2;; suffix++) {
			final String candidate = name + " (" + suffix + ")"; //$NON-NLS-1$ //$NON-NLS-2$
			if (!taken.contains(candidate)) {
				return candidate;
			}
		}
	}

	private static <T extends EObject> void sortById(final ESLocalProject project, List<T> nodes) {
		Collections.sort(nodes, new Comparator<T>() {
			public int compare(T first, T second) {
				final String firstId = idOf(project, first);
				final String secondId = idOf(project, second);
				if (firstId == null) {
					return secondId == null ? 0 : 1;
				}
				return secondId == null ? -1 : firstId.compareTo(secondId);
			}
		});
	}

	private static Directory getParentOf(final Node node) {
		return RunESCommand.runReadOnly(new Callable<Directory>() {
			public Directory call() {
				return node.getParent();
			}
		});
	}

	static ProjectDirectory root(ESLocalProject project) {
		ProjectDirectory result = null;
		String resultId = null;
		for (final EObject element : project.getModelElements()) {
			if (element instanceof ProjectDirectory) {
				final String id = idOf(project, element);
				if (result == null || id != null && (resultId == null || id.compareTo(resultId) < 0)) {
					result = (ProjectDirectory) element;
					resultId = id;
				}
			}
		}
		return result;
	}

	private static String idOf(ESLocalProject project, EObject element) {
		final ESModelElementId id = project.getModelElementId(element);
		return id == null ? null : id.getId();
	}

	private static void checkInTree(ESLocalProject project, Node node) throws DirectoryException {
		Node top = node;
		while (top.getParent() != null) {
			top = top.getParent();
		}
		if (!(top instanceof ProjectDirectory) || !project.getModelElements().contains(top)) {
			throw new DirectoryException(MessageFormat.format(Messages.NOT_IN_TREE, node));
		}
	}

	private static void checkFree(Directory directory, String name, Node ignored) throws DirectoryException {
		final Node existing = directory.getChild(name);
		if (existing != null && existing != ignored) {
			throw new DirectoryException(MessageFormat.format(Messages.NAME_TAKEN, existing.getPath()));
		}
	}

	private static void checkName(String name) throws DirectoryException {
		if (name == null || name.isEmpty() || name.contains(SEPARATOR) || ".".equals(name) //$NON-NLS-1$
			|| "..".equals(name)) { //$NON-NLS-1$
			throw new DirectoryException(MessageFormat.format(Messages.INVALID_NAME, name));
		}
	}

	private static List<String> segments(String path) {
		if (path == null || !path.startsWith(SEPARATOR)) {
			throw new IllegalArgumentException(MessageFormat.format(Messages.NOT_ABSOLUTE, path));
		}
		final List<String> names = new ArrayList<String>();
		for (final String segment : path.split(SEPARATOR)) {
			if (!segment.isEmpty()) {
				names.add(segment);
			}
		}
		return names;
	}

	private static Node resolve(Directory root, List<String> names) {
		Node current = root;
		for (final String name : names) {
			if (!(current instanceof Directory)) {
				return null;
			}
			current = ((Directory) current).getChild(name);
			if (current == null) {
				return null;
			}
		}
		return current;
	}

	/**
	 * Messages of refused changes.
	 */
	private static final class Messages {
		static final String NOT_A_DIRECTORY = "{0} is an element, not a directory."; //$NON-NLS-1$
		static final String CONTENT_IS_NODE = "A folder-tree object cannot be filed as an element''s content."; //$NON-NLS-1$
		static final String ALREADY_FILED = "The model element is already filed at {0}."; //$NON-NLS-1$
		static final String ROOT_IMMUTABLE = "The root directory cannot be moved, renamed or deleted."; //$NON-NLS-1$
		static final String CYCLE = "{0} cannot be moved into {1}, which is inside it."; //$NON-NLS-1$
		static final String NOT_IN_TREE = "{0} is not in the folder tree of this project."; //$NON-NLS-1$
		static final String NAME_TAKEN = "{0} already exists."; //$NON-NLS-1$
		static final String INVALID_NAME = "''{0}'' is not a valid name: it must not be empty, contain ''/'' or be ''.'' or ''..''."; //$NON-NLS-1$
		static final String NOT_ABSOLUTE = "''{0}'' is not an absolute path."; //$NON-NLS-1$

		private Messages() {
		}
	}
}
