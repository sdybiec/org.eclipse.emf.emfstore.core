/*
 * Copyright (c) 2026 Bindery contributors.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.emf.emfstore.migration.cambium;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.Monitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.impl.EPackageRegistryImpl;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ExtensibleURIConverterImpl;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.ExtendedMetaData;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.emfstore.internal.common.ChecksumTimeZone;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.Project;
import org.eclipse.emf.emfstore.internal.common.model.impl.NotifiableIdEObjectCollectionImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.AtomicFileGroup;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.common.model.util.SerializationException;
import org.eclipse.emf.emfstore.internal.migration.EMFStoreMigrator;
import org.eclipse.emf.emfstore.internal.server.model.ProjectHistory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.BranchInfo;
import org.eclipse.emf.emfstore.internal.server.model.versioning.ChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.FileBasedChangePackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.PrimaryVersionSpec;
import org.eclipse.emf.emfstore.internal.server.model.versioning.Version;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningFactory;
import org.eclipse.emf.emfstore.internal.server.model.versioning.VersioningPackage;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.FileBasedChangePackageImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.Direction;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.OperationFileWriter;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.SerializedOperationEmitter;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.XmlTags;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CompositeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.CreateDeleteOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureMapValue;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.FeatureOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.ReferenceOperation;

import com.humanfactor.emf.upgrade.ModelEvolutionException;
import com.humanfactor.emf.upgrade.ResourceLoadException;

/**
 * The stored files of one EMFStore project, upgraded together: a server's project folder ({@code projectstate-N.ups}, {@code changepackage-N.ucp} and {@code version-N.upv}) or a client's
 * local copy ({@code project.ecp}, {@code operations.eoc} and {@code projectspace.esp}).
 * <p>
 * Project states and the elements operations create go through Cambium, keeping element IDs. An element of an older
 * version can also be inside one that has no newer version, such as a folder of the project. Operations that name a
 * feature are mapped by the class of their element, which this looks up by element ID. The state checksums EMFStore
 * checks are worked out again for the upgraded states.
 */
final class ProjectFiles {

	private static final Pattern SERVER_STATE = Pattern.compile("projectstate-(\\d+)\\.ups");
	private static final Pattern SERVER_CHANGES = Pattern.compile("changepackage-(\\d+)\\.ucp");
	/** An operation of a change package that a server keeps in a file of its own. */
	private static final Pattern SERVER_OPERATION = Pattern.compile("changepackage-(\\d+)\\.ucp\\.1-(\\d+)\\.xmi");
	private static final String CLIENT_STATE = "project.ecp";
	private static final String CLIENT_CHANGES = "operations.eoc";
	private static final String CLIENT_PROJECT_SPACE = "projectspace.esp";
	/** What a read-only replica saves: its project in an object with the project's version, compressed. */
	private static final String REPLICA = "replica.xmi.gz";
	private static final Pattern NAMESPACE = Pattern.compile("xmlns:[\\w.\\-]+=\"([^\"]+)\"");
	private static final Pattern VERSION_NUMBER = Pattern.compile("(\\d+)(\\.\\w+)?$");
	private static final URI SCRATCH = URI.createURI("emfstore-migration.xmi");
	/** Stands for what isn't upgraded together with an element that refers to it; the fragment is the target's ID. */
	private static final URI OUTSIDE = URI.createURI("emfstore-migration:/outside.xmi");

	private final Path folder;
	private final CambiumUpgraders upgraders;
	private final ResourceSet resourceSet = new ResourceSetImpl();
	/** Stored states by version; a client's local copy is version 0. */
	private final Map<Integer, Project> states = new TreeMap<>();
	/** Change packages by the version they lead to; a client's uncommitted changes are version 1. */
	private final Map<Integer, ChangePackage> changes = new TreeMap<>();
	/** The resource of each operation that has a file of its own. */
	private final Map<AbstractOperation, Resource> operationFiles = new LinkedHashMap<>();
	/** Whether the uncommitted changes of a client's local copy were read from {@link #localOperations()}. */
	private boolean changesInFile;
	/** What a read-only replica saved, or {@code null}. */
	private EObject replica;
	/** Each element's class as stored, by element ID. */
	private final Map<String, EClass> classes = new HashMap<>();
	private final Map<String, CambiumUpgraders.Upgrade> upgrades = new HashMap<>();
	private final Map<String, NameMapping> mappings = new HashMap<>();

	ProjectFiles(Path folder, CambiumUpgraders upgraders) {
		this.folder = folder;
		this.upgraders = upgraders;
		EPackage.Registry packages = new EPackageRegistryImpl(EPackage.Registry.INSTANCE);
		upgraders.registerVersions(packages);
		resourceSet.setPackageRegistry(packages);
		resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap().put(Resource.Factory.Registry.DEFAULT_EXTENSION,
				new XMIResourceFactoryImpl());
		resourceSet.setURIConverter(new ExtensibleURIConverterImpl() {
			@Override
			public InputStream createInputStream(URI uri, Map<?, ?> options) throws IOException {
				return REPLICA.equals(uri.lastSegment()) ? open(Path.of(uri.toFileString()))
						: super.createInputStream(uri, options);
			}

			@Override
			public OutputStream createOutputStream(URI uri, Map<?, ?> options) throws IOException {
				OutputStream out = createFile(uri, options);
				return REPLICA.equals(uri.lastSegment()) ? new GZIPOutputStream(out) : out;
			}

			private OutputStream createFile(URI uri, Map<?, ?> options) throws IOException {
				if (uri.isFile()) {
					File file = new File(uri.toFileString());
					if (AtomicFileGroup.target(file) != file) {
						return AtomicFileGroup.openOutputStream(file);
					}
				}
				return super.createOutputStream(uri, options);
			}
		});
	}

	/** @return the project folder that {@code file} belongs to */
	static Path projectFolder(Path file) {
		Path parent = file.getParent();
		String name = parent.getFileName().toString();
		return name.endsWith(EMFStoreMigrator.OPERATIONS_FOLDER_SUFFIX) ? parent.resolveSibling(
				name.substring(0, name.length() - EMFStoreMigrator.OPERATIONS_FOLDER_SUFFIX.length())) : parent;
	}

	/** Opens a file, and reads it uncompressed. */
	private static InputStream open(Path file) throws IOException {
		InputStream in = Files.newInputStream(file);
		if (!REPLICA.equals(file.getFileName().toString())) {
			return in;
		}
		try {
			return new GZIPInputStream(in);
		} catch (IOException e) {
			in.close();
			throw e;
		}
	}

	/** @return whether {@code name} is a file this migrates: a project state or a change package */
	static boolean isMigrated(String name) {
		return SERVER_STATE.matcher(name).matches() || SERVER_CHANGES.matcher(name).matches()
				|| SERVER_OPERATION.matcher(name).matches() || CLIENT_STATE.equals(name) || CLIENT_CHANGES.equals(name)
				|| REPLICA.equals(name);
	}

	/**
	 * @return whether a project state in the folder is stored under a version older than an upgrader's newest, read
	 *         from the namespaces its root element declares, or a local copy's uncommitted changes are
	 */
	boolean needsUpgrade() throws IOException {
		for (Path state : stateFiles()) {
			if (olderNamespace(state)) {
				return true;
			}
		}
		// If everything was deleted since the last commit, only the changes have elements.
		return olderNamespaceAnywhere(folder.resolve(CLIENT_CHANGES)) || olderNamespaceAnywhere(localOperations());
	}

	private boolean olderNamespaceAnywhere(Path file) throws IOException {
		if (!Files.exists(file)) {
			return false;
		}
		Set<String> current = new HashSet<>();
		try (BufferedReader reader = Files.newBufferedReader(file)) {
			for (String line = reader.readLine(); line != null; line = reader.readLine()) {
				Matcher matcher = NAMESPACE.matcher(line);
				while (matcher.find()) {
					if (current.add(matcher.group(1)) && upgraders.find(matcher.group(1)) != null) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/**
	 * Upgrades the project's files in place.
	 *
	 * @return whether anything was older, and so upgraded
	 * @throws IOException             if a file can't be read or written
	 * @throws ModelEvolutionException if Cambium fails, or has no path to the newest version
	 * @throws ResourceLoadException   if Cambium can't read an element it's given
	 */
	boolean migrate(Monitor monitor) throws IOException, ModelEvolutionException, ResourceLoadException {
		load();
		indexClasses();
		boolean older = false;
		for (Project state : states.values()) {
			older |= !outermostOlder(state.getModelElements()).isEmpty();
		}
		for (ChangePackage changePackage : changes.values()) {
			for (CreateDeleteOperation creation : creations(changePackage.getOperations())) {
				older |= !outermostOlder(created(creation)).isEmpty();
			}
		}
		if (!older) {
			return false;
		}
		for (ChangePackage changePackage : changes.values()) {
			mapOperations(changePackage.getOperations());
			for (CreateDeleteOperation creation : creations(changePackage.getOperations())) {
				upgradeCreated(creation, monitor);
			}
		}
		for (Project state : states.values()) {
			upgradeState(state, monitor);
		}
		Map<Resource, Boolean> changed = new LinkedHashMap<>();
		states.values().forEach(state -> changed.put(state.eResource(), true));
		changes.values().stream().filter(changePackage -> changePackage.eResource() != null)
				.forEach(changePackage -> changed.put(changePackage.eResource(), true));
		changed.putAll(checksums());
		save(changed.keySet());
		return true;
	}

	/** Replaces all files or none. Operations with files of their own are only in copies the server made. */
	private void save(Collection<Resource> resources) throws IOException {
		try (AtomicFileGroup files = AtomicFileGroup.begin(folder.toFile())) {
			for (Resource resource : resources) {
				resource.save(ModelUtil.getResourceSaveOptions());
			}
			if (changesInFile) {
				saveLocalOperations();
			}
			files.commit();
		}
		for (Map.Entry<AbstractOperation, Resource> entry : operationFiles.entrySet()) {
			Resource resource = entry.getValue();
			if (entry.getKey().eContainer() == null) {
				// The upgrade dropped it, which a missing file tells the server.
				Files.delete(Path.of(resource.getURI().toFileString()));
			} else {
				resource.getContents().add(EcoreUtil.copy(entry.getKey()));
				resource.save(ModelUtil.getResourceSaveOptions());
			}
		}
	}

	private void saveLocalOperations() throws IOException {
		Path file = localOperations();
		// The client replaces the working copy when it opens the project, but the old version shouldn't stay there.
		for (Path target : List.of(file, Path.of(file + FileBasedChangePackageImpl.TEMP_SUFFIX))) {
			try (OutputStream out = new BufferedOutputStream(AtomicFileGroup.openOutputStream(target.toFile()))) {
				out.write((XmlTags.XML_HEADER + XmlTags.CHANGE_PACKAGE_START_WITH_NEWLINE).getBytes(StandardCharsets.UTF_8));
				for (AbstractOperation operation : changes.get(1).getOperations()) {
					OperationFileWriter.writeOperation(out, EcoreUtil.copy(operation));
				}
				out.write(XmlTags.CHANGE_PACKAGE_END.getBytes(StandardCharsets.UTF_8));
			}
		}
	}

	// --- Reading ---

	/** @return where a client keeps the operations of a local copy, unless it keeps them in memory */
	private Path localOperations() {
		return folder.resolve(CLIENT_CHANGES + FileBasedChangePackageImpl.FILE_OP_INDEX);
	}

	private List<Path> stateFiles() throws IOException {
		List<Path> found = new ArrayList<>();
		try (var files = Files.list(folder)) {
			for (Path file : (Iterable<Path>) files::iterator) {
				String name = file.getFileName().toString();
				if (SERVER_STATE.matcher(name).matches() || CLIENT_STATE.equals(name) || REPLICA.equals(name)) {
					found.add(file);
				}
			}
		}
		return found;
	}

	private boolean olderNamespace(Path state) throws IOException {
		String head;
		try (InputStream in = open(state)) {
			head = new String(in.readNBytes(8192), StandardCharsets.UTF_8);
		}
		int end = head.indexOf('>', head.indexOf("<", head.indexOf("?>") + 2) + 1);
		Matcher matcher = NAMESPACE.matcher(end < 0 ? head : head.substring(0, end));
		while (matcher.find()) {
			if (upgraders.find(matcher.group(1)) != null) {
				return true;
			}
		}
		return false;
	}

	private void load() throws IOException {
		AtomicFileGroup.recover(folder.toFile());
		try (var files = Files.list(folder)) {
			for (Path file : (Iterable<Path>) files::iterator) {
				String name = file.getFileName().toString();
				Matcher state = SERVER_STATE.matcher(name);
				Matcher changePackage = SERVER_CHANGES.matcher(name);
				if (state.matches()) {
					states.put(Integer.valueOf(state.group(1)), (Project) root(file));
				} else if (CLIENT_STATE.equals(name)) {
					states.put(0, (Project) root(file));
				} else if (REPLICA.equals(name)) {
					replica = root(file);
					states.put(0, (Project) replica.eGet(replica.eClass().getEStructuralFeature("project")));
				} else if (changePackage.matches()) {
					loadChanges(Integer.parseInt(changePackage.group(1)), file);
				} else if (CLIENT_CHANGES.equals(name)) {
					loadChanges(1, file);
				}
			}
		}
		loadOperations();
	}

	private void loadChanges(int version, Path file) throws IOException {
		EObject root = root(file);
		if (root instanceof ChangePackage changePackage) {
			changes.put(version, changePackage);
		} else if (CLIENT_CHANGES.equals(file.getFileName().toString())
				&& root instanceof FileBasedChangePackage changePackage) {
			loadLocalOperations(changePackage);
		}
		// The operations of a server's are in the files next to the project's folder.
	}

	/** Reads the uncommitted changes that a client keeps in a file, as they were at the last save. */
	private void loadLocalOperations(FileBasedChangePackage stored) throws IOException {
		Path file = localOperations();
		if (!Files.exists(file) && stored.getFilePath() != null) {
			// Like the client, which prefers the file next to the project.
			file = Path.of(stored.getFilePath());
		}
		if (!Files.exists(file)) {
			return;
		}
		ChangePackage changePackage = VersioningFactory.eINSTANCE.createChangePackage();
		SerializedOperationEmitter emitter = new SerializedOperationEmitter(Direction.Forward, file.toFile());
		try {
			for (var operation = emitter.tryEmit(); operation.isPresent(); operation = emitter.tryEmit()) {
				Resource resource = resourceSet.createResource(URI.createFileURI(
						file + "-" + changePackage.getOperations().size() + ".xmi"));
				resource.load(new ByteArrayInputStream(("<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + operation.get())
						.getBytes(StandardCharsets.UTF_8)), ModelUtil.getResourceLoadOptions());
				changePackage.getOperations().add((AbstractOperation) resource.getContents().get(0));
			}
		} finally {
			emitter.close();
		}
		changes.put(1, changePackage);
		changesInFile = true;
	}

	/** Reads operations that have files of their own, in their order. */
	private void loadOperations() throws IOException {
		Path operations = folder.resolveSibling(folder.getFileName() + EMFStoreMigrator.OPERATIONS_FOLDER_SUFFIX);
		if (!Files.isDirectory(operations)) {
			return;
		}
		Map<Integer, Map<Integer, Path>> found = new TreeMap<>();
		try (var files = Files.list(operations)) {
			for (Path file : (Iterable<Path>) files::iterator) {
				Matcher matcher = SERVER_OPERATION.matcher(file.getFileName().toString());
				if (matcher.matches()) {
					found.computeIfAbsent(Integer.valueOf(matcher.group(1)), version -> new TreeMap<>())
							.put(Integer.valueOf(matcher.group(2)), file);
				}
			}
		}
		for (Map.Entry<Integer, Map<Integer, Path>> version : found.entrySet()) {
			ChangePackage changePackage = VersioningFactory.eINSTANCE.createChangePackage();
			for (Path file : version.getValue().values()) {
				AbstractOperation operation = (AbstractOperation) root(file);
				operationFiles.put(operation, operation.eResource());
				changePackage.getOperations().add(operation);
			}
			changes.put(version.getKey(), changePackage);
		}
	}

	private EObject root(Path file) throws IOException {
		Resource resource = resourceSet.createResource(URI.createFileURI(file.toString()));
		resource.load(ModelUtil.getResourceLoadOptions());
		if (resource.getContents().isEmpty()) {
			throw new IOException(file + " is empty");
		}
		return resource.getContents().get(0);
	}

	/** Records each element's stored class by its ID: those in project states and those operations create. */
	private void indexClasses() {
		for (Project state : states.values()) {
			XMIResource resource = (XMIResource) state.eResource();
			for (Iterator<EObject> all = EcoreUtil.getAllContents(state.getModelElements()); all.hasNext();) {
				EObject element = all.next();
				String id = resource.getID(element);
				if (id != null) {
					classes.putIfAbsent(id, element.eClass());
				}
			}
		}
		for (ChangePackage changePackage : changes.values()) {
			for (CreateDeleteOperation creation : creations(changePackage.getOperations())) {
				creation.getEObjectToIdMap()
						.forEach(entry -> classes.putIfAbsent(entry.getValue().getId(), entry.getKey().eClass()));
			}
		}
	}

	// --- Operations ---

	/** @return every operation that creates or deletes an element, nested ones included */
	private static List<CreateDeleteOperation> creations(List<? extends AbstractOperation> operations) {
		List<CreateDeleteOperation> found = new ArrayList<>();
		for (AbstractOperation operation : operations) {
			if (operation instanceof CreateDeleteOperation creation) {
				found.add(creation);
			} else if (operation instanceof CompositeOperation composite) {
				found.addAll(creations(composite.getSubOperations()));
			}
		}
		return found;
	}

	/**
	 * Maps the feature each operation names to the newest version, and removes operations on a feature that a step
	 * drops.
	 */
	private void mapOperations(EList<? extends AbstractOperation> operations) throws ModelEvolutionException {
		for (Iterator<? extends AbstractOperation> it = operations.iterator(); it.hasNext();) {
			AbstractOperation operation = it.next();
			if (operation instanceof CompositeOperation composite) {
				mapOperations(composite.getSubOperations());
				if (composite.getMainOperation() != null
						&& !composite.getSubOperations().contains(composite.getMainOperation())) {
					composite.setMainOperation(null);
				}
			} else if (operation instanceof CreateDeleteOperation creation) {
				mapOperations(creation.getSubOperations());
			}
			if (operation instanceof FeatureOperation featureOperation && !mapFeature(featureOperation)) {
				it.remove();
			}
		}
	}

	/** @return {@code false} if the newest version has no feature the operation's feature becomes */
	private boolean mapFeature(FeatureOperation operation) throws ModelEvolutionException {
		ModelElementId id = operation.getModelElementId();
		EClass stored = id == null ? null : classes.get(id.getId());
		NameMapping mapping = stored == null ? null : mapping(stored.getEPackage().getNsURI());
		EStructuralFeature feature = stored == null ? null : stored.getEStructuralFeature(operation.getFeatureName());
		if (mapping == null || feature == null) {
			return true; // not older, or not this application's to judge
		}
		EStructuralFeature mapped = mapping.map(feature);
		if (mapped == null) {
			return false;
		}
		operation.setFeatureName(mapped.getName());
		if (operation instanceof ReferenceOperation reference && reference.getOppositeFeatureName() != null) {
			EReference opposite = mapped instanceof EReference mappedReference ? mappedReference.getEOpposite() : null;
			reference.setOppositeFeatureName(opposite == null ? null : opposite.getName());
			reference.setBidirectional(opposite != null);
		}
		if (operation instanceof FeatureMapOperation featureMap) {
			EClass owner = mapping.map(stored);
			mapEntries(featureMap.getOldValues(), stored, owner);
			mapEntries(featureMap.getNewValues(), stored, owner);
			return !featureMap.getOldValues().isEmpty() || !featureMap.getNewValues().isEmpty();
		}
		return true;
	}

	/** Maps the feature that each entry of a feature map names, and removes entries whose feature a step drops. */
	private void mapEntries(List<FeatureMapValue> values, EClass stored, EClass owner) throws ModelEvolutionException {
		for (Iterator<FeatureMapValue> it = values.iterator(); it.hasNext();) {
			FeatureMapValue value = it.next();
			EStructuralFeature feature = entryFeature(stored, value.getEntryFeature());
			NameMapping mapping = feature == null ? null
					: mapping(feature.getEContainingClass().getEPackage().getNsURI());
			if (mapping == null) {
				continue; // not older, or not this application's to judge
			}
			EStructuralFeature mapped = mapping.map(feature);
			if (mapped == null) {
				it.remove();
			} else {
				value.setEntryFeature(FeatureMaps.nameOf(owner, mapped));
			}
		}
	}

	/** Like {@link FeatureMaps#featureOf}, but knows the packages of older versions. */
	private EStructuralFeature entryFeature(EClass owner, String name) {
		int hash = name.lastIndexOf('#');
		if (hash == -1) {
			return owner.getEStructuralFeature(name);
		}
		int slash = name.indexOf('/', hash);
		EPackage ePackage = resourceSet.getPackageRegistry().getEPackage(name.substring(0, hash));
		return ePackage != null && ePackage.getEClassifier(name.substring(hash + 1, slash)) instanceof EClass eClass
				? eClass.getEStructuralFeature(name.substring(slash + 1))
				: null;
	}

	/** @return the mapping from {@code nsURI} to the newest version, or {@code null} if {@code nsURI} isn't older */
	private NameMapping mapping(String nsURI) throws ModelEvolutionException {
		if (mappings.containsKey(nsURI)) {
			return mappings.get(nsURI);
		}
		CambiumUpgraders.Upgrade upgrade = upgrade(nsURI);
		NameMapping mapping = null;
		if (upgrade != null) {
			EPackage newest = resourceSet.getPackageRegistry().getEPackage(upgrade.to());
			if (newest == null) {
				throw new ModelEvolutionException("The newest version, " + upgrade.to() + ", is not registered");
			}
			mapping = NameMapping.of(upgrade.upgrader(), nsURI, newest);
		}
		mappings.put(nsURI, mapping);
		return mapping;
	}

	// --- Upgrading elements ---

	private CambiumUpgraders.Upgrade upgrade(String nsURI) {
		return upgrades.computeIfAbsent(nsURI, upgraders::find);
	}

	private boolean isOlder(EObject element) {
		return upgrade(element.eClass().getEPackage().getNsURI()) != null;
	}

	/** @return the element an operation creates or deletes, if it has one */
	private static List<EObject> created(CreateDeleteOperation creation) {
		return creation.getModelElement() == null ? List.of() : List.of(creation.getModelElement());
	}

	/** @return the older elements among {@code elements} and their contents, without those inside another older one */
	private List<EObject> outermostOlder(Collection<EObject> elements) throws ModelEvolutionException {
		List<EObject> found = new ArrayList<>();
		for (EObject element : elements) {
			if (!isOlder(element)) {
				found.addAll(outermostOlder(element.eContents()));
			} else if (fits(element)) {
				found.add(element);
			}
		}
		return found;
	}

	/** @return whether the feature that contains an older element can hold the newest version of it, too */
	private boolean fits(EObject element) throws ModelEvolutionException {
		EClass newest = mapping(element.eClass().getEPackage().getNsURI()).map(element.eClass());
		return newest == null || accepts(element.eContainmentFeature(), newest);
	}

	private static boolean accepts(EReference reference, EClass type) {
		return reference.getEReferenceType() == EcorePackage.Literals.EOBJECT
				|| reference.getEReferenceType().isSuperTypeOf(type);
	}

	/** Upgrades the older elements in what an operation creates or deletes, and records the elements' IDs again. */
	private void upgradeCreated(CreateDeleteOperation creation, Monitor monitor)
			throws IOException, ModelEvolutionException, ResourceLoadException {
		Map<EObject, String> ids = new LinkedHashMap<>();
		creation.getEObjectToIdMap().forEach(entry -> ids.put(entry.getKey(), entry.getValue().getId()));
		Map<EObject, String> upgraded = upgradeIn(() -> created(creation), ids, monitor);
		if (upgraded.isEmpty()) {
			return;
		}
		ids.keySet().removeIf(element -> !EcoreUtil.isAncestor(creation, element));
		ids.putAll(upgraded);
		creation.getEObjectToIdMap().clear();
		ids.forEach((object, id) -> {
			ModelElementId elementId = ModelFactory.eINSTANCE.createModelElementId();
			elementId.setId(id);
			creation.getEObjectToIdMap().put(object, elementId);
		});
	}

	/** Upgrades the older elements of a project state in place, keeping their IDs. */
	private void upgradeState(Project state, Monitor monitor) throws IOException, ModelEvolutionException, ResourceLoadException {
		XMIResource resource = (XMIResource) state.eResource();
		Map<EObject, String> ids = new HashMap<>();
		for (Iterator<EObject> all = EcoreUtil.getAllContents(state.getModelElements()); all.hasNext();) {
			EObject element = all.next();
			String id = resource.getID(element);
			if (id != null) {
				ids.put(element, id);
			}
		}
		upgradeIn(state::getModelElements, ids, monitor).forEach(resource::setID);
	}

	/**
	 * Replaces the older elements in {@code elements} and their contents by upgraded ones. References to and from them
	 * lead to the elements with the same IDs as before.
	 *
	 * @param elements returns the elements as they are now
	 * @param ids      the IDs before the upgrade
	 * @return the upgraded elements with their IDs; empty if nothing was older
	 */
	private Map<EObject, String> upgradeIn(Supplier<? extends Collection<EObject>> elements, Map<EObject, String> ids,
			Monitor monitor) throws IOException, ModelEvolutionException, ResourceLoadException {
		Map<EObject, String> upgradedIds = new LinkedHashMap<>();
		Set<EObject> replaced = new HashSet<>();
		for (EObject old : outermostOlder(elements.get())) {
			replaced.add(old);
			old.eAllContents().forEachRemaining(replaced::add);
			// One by one: Cambium upgrades only the first element of a document.
			Upgraded upgraded = upgrade(old, ids, monitor);
			EcoreUtil.replace(old, upgraded.root());
			upgradedIds.putAll(upgraded.ids());
		}
		if (replaced.isEmpty()) {
			return upgradedIds;
		}
		Map<String, EObject> byId = new HashMap<>();
		ids.forEach((element, id) -> {
			if (!replaced.contains(element)) {
				byId.put(id, element);
			}
		});
		upgradedIds.forEach((element, id) -> byId.put(id, element));
		for (Iterator<EObject> all = EcoreUtil.getAllContents(elements.get()); all.hasNext();) {
			redirect(all.next(), target -> {
				if (replaced.contains(target)) {
					return byId.get(ids.get(target));
				}
				URI proxy = ((InternalEObject) target).eProxyURI();
				return proxy != null && OUTSIDE.equals(proxy.trimFragment()) ? byId.get(proxy.fragment()) : target;
			});
		}
		return upgradedIds;
	}

	/** @return the references that can lead out of an element and its contents */
	private static List<EReference> crossReferences(EObject element) {
		return element.eClass().getEAllReferences().stream()
				.filter(reference -> !reference.isContainment() && !reference.isContainer() && reference.isChangeable()
						&& (!reference.isDerived() || ExtendedMetaData.INSTANCE.getGroup(reference) != null))
				.toList();
	}

	/**
	 * Replaces the elements that {@code element} refers to, other than those it contains.
	 *
	 * @param targets returns what to refer to instead: the same element to change nothing, {@code null} for none
	 */
	private static void redirect(EObject element, UnaryOperator<EObject> targets) throws ModelEvolutionException {
		for (EReference reference : crossReferences(element)) {
			if (reference.isMany()) {
				InternalEList<EObject> values = (InternalEList<EObject>) element.eGet(reference, false);
				for (int i = values.size() - 1; i >= 0; i--) {
					EObject value = values.basicGet(i);
					EObject target = targets.apply(value);
					int added = target == null || target == value || !reference.isUnique() ? -1
							: values.basicIndexOf(target);
					if (target == null) {
						values.remove(i);
					} else if (added >= 0) {
						// The other end of a two-way reference was replaced first, which added it here.
						values.remove(i);
						values.move(Math.min(i, values.size() - 1), added > i ? added - 1 : added);
					} else if (target != value) {
						values.set(i, checked(element, reference, target));
					}
				}
			} else if (element.eGet(reference, false) instanceof EObject value) {
				EObject target = targets.apply(value);
				if (target != value) {
					element.eSet(reference, target == null ? null : checked(element, reference, target));
				}
			}
		}
	}

	private static EObject checked(EObject element, EReference reference, EObject target) throws ModelEvolutionException {
		if (!accepts(reference, target.eClass())) {
			throw new ModelEvolutionException("The reference '" + reference.getName() + "' of "
					+ element.eClass().getName() + " in " + element.eClass().getEPackage().getNsURI()
					+ " can't refer to a " + target.eClass().getName() + " in "
					+ target.eClass().getEPackage().getNsURI());
		}
		return target;
	}

	/**
	 * Lets the copy of an element refer to a proxy for each element that isn't copied with it.
	 *
	 * @param copies the copies made together
	 * @param ids    the IDs of the project's elements
	 * @param known  a class that the upgrade steps know
	 */
	private static void referOutside(EObject element, Map<EObject, EObject> copies, Map<EObject, String> ids,
			EClass known) {
		EObject copy = copies.get(element);
		for (EReference reference : crossReferences(element)) {
			if (!reference.isMany()) {
				if (element.eGet(reference, false) instanceof EObject target && !copies.containsKey(target)
						&& ids.containsKey(target)) {
					copy.eSet(reference, outside(reference, target, ids.get(target), known));
				}
				continue;
			}
			InternalEList<EObject> targets = (InternalEList<EObject>) element.eGet(reference, false);
			InternalEList<EObject> copied = (InternalEList<EObject>) copy.eGet(reference, false);
			for (int i = 0; i < targets.size(); i++) {
				EObject target = targets.basicGet(i);
				if (copies.containsKey(target) || !ids.containsKey(target)) {
					continue;
				}
				EObject proxy = outside(reference, target, ids.get(target), known);
				if (reference.getEOpposite() == null) {
					copied.set(i, proxy);
				} else {
					copied.add(Math.min(i, copied.size()), proxy); // the copier leaves these out
				}
			}
		}
	}

	private static EObject outside(EReference reference, EObject target, String id, EClass known) {
		// Cambium maps the class of a proxy too, and fails for one that isn't in the model it upgrades.
		EObject proxy = EcoreUtil.create(accepts(reference, known) ? known : target.eClass());
		((InternalEObject) proxy).eSetProxyURI(OUTSIDE.appendFragment(id));
		return proxy;
	}

	private record Upgraded(EObject root, Map<EObject, String> ids) {
	}

	/**
	 * Upgrades {@code root} and its contents with Cambium, through a scratch XMI document that carries their IDs as
	 * {@code xmi:id}s. Proxies stand for the elements outside it that it refers to.
	 */
	private Upgraded upgrade(EObject root, Map<EObject, String> elementIds, Monitor monitor)
			throws IOException, ModelEvolutionException, ResourceLoadException {
		CambiumUpgraders.Upgrade upgrade = upgrade(root.eClass().getEPackage().getNsURI());
		EcoreUtil.Copier copier = new EcoreUtil.Copier();
		EObject copy = copier.copy(root);
		copier.copyReferences();
		for (EObject element : List.copyOf(copier.keySet())) {
			referOutside(element, copier, elementIds, root.eClass());
		}
		XMIResource scratch = new XMIResourceImpl(SCRATCH);
		scratch.getContents().add(copy);
		for (Map.Entry<EObject, EObject> copied : copier.entrySet()) {
			String id = elementIds.get(copied.getKey());
			if (id != null) {
				scratch.setID(copied.getValue(), id);
			}
		}
		ByteArrayOutputStream xmi = new ByteArrayOutputStream();
		// Without type information, a reference that allows any element would lose the class of its proxy.
		scratch.save(xmi, Map.of(XMLResource.OPTION_ENCODING, StandardCharsets.UTF_8.name(),
				XMLResource.OPTION_SAVE_TYPE_INFORMATION, true));
		XMIResource result = new XMIResourceImpl(SCRATCH);
		ResourceSet loading = new ResourceSetImpl();
		loading.setPackageRegistry(resourceSet.getPackageRegistry());
		loading.getResources().add(result);
		try (InputStream in = upgrade.upgrader().upgradeModel(new ByteArrayInputStream(xmi.toByteArray()), SCRATCH,
				upgrade.from(), upgrade.to(), monitor)) {
			result.load(in, null);
		}
		if (result.getContents().size() != 1) {
			throw new ModelEvolutionException("Cambium returned " + result.getContents().size() + " elements for one");
		}
		EObject upgraded = result.getContents().get(0);
		Map<EObject, String> ids = new LinkedHashMap<>();
		for (Iterator<EObject> all = EcoreUtil.getAllContents(List.of(upgraded)); all.hasNext();) {
			EObject object = all.next();
			String id = result.getID(object);
			if (id != null) {
				ids.put(object, id);
			}
		}
		// Detached from the scratch document, it can be contained where the original was.
		result.getContents().clear();
		return new Upgraded(upgraded, ids);
	}

	// --- Checksums ---

	/**
	 * Works out again the checksums EMFStore compares after an update or commit: on a server, each version's; for
	 * a local copy, its base version's, the copy with its uncommitted changes undone.
	 *
	 * @return the resources changed
	 */
	private Map<Resource, Boolean> checksums() throws IOException {
		Map<Resource, Boolean> changed = new LinkedHashMap<>();
		if (replica != null) {
			EStructuralFeature checksum = replica.eClass().getEStructuralFeature("checksum");
			long stored = (Long) replica.eGet(checksum);
			if (stored != 0 && stored != ModelUtil.NO_CHECKSUM) {
				replica.eSet(checksum, checksum(states.get(0)));
				changed.put(replica.eResource(), true);
			}
			return changed;
		}
		Path projectSpace = folder.resolve(CLIENT_PROJECT_SPACE);
		if (Files.exists(projectSpace) && states.containsKey(0)) {
			Project base = copy(states.get(0));
			ChangePackage uncommitted = changes.get(1);
			if (uncommitted != null) {
				for (AbstractOperation operation : uncommitted.reverse().getOperations()) {
					operation.apply(base);
				}
			}
			Resource resource = resourceSet.getResource(URI.createFileURI(projectSpace.toString()), true);
			EObject space = resource.getContents().get(0);
			EStructuralFeature baseVersion = space.eClass().getEStructuralFeature("baseVersion");
			if (baseVersion != null && space.eGet(baseVersion) instanceof PrimaryVersionSpec spec
					&& hasChecksum(spec)) {
				spec.setProjectStateChecksum(checksum(base));
				changed.put(resource, true);
			}
			return changed;
		}
		Map<Integer, Path> versions = new TreeMap<>();
		Pattern versionFile = Pattern.compile("version-(\\d+)\\.upv");
		try (var files = Files.list(folder)) {
			for (Path file : (Iterable<Path>) files::iterator) {
				Matcher matcher = versionFile.matcher(file.getFileName().toString());
				if (matcher.matches()) {
					versions.put(Integer.valueOf(matcher.group(1)), file);
				}
			}
		}
		Map<Integer, Version> stored = new TreeMap<>();
		Map<Integer, Integer> lastUse = new HashMap<>();
		for (Map.Entry<Integer, Path> entry : versions.entrySet()) {
			Resource resource = resourceSet.getResource(URI.createFileURI(entry.getValue().toString()), true);
			if (resource.getContents().get(0) instanceof Version version) {
				stored.put(entry.getKey(), version);
				Integer before = before(version);
				if (before != null) {
					lastUse.merge(before, entry.getKey(), Math::max);
				}
			}
		}
		// The project at each version that a later one is worked out from.
		Map<Integer, Project> live = new HashMap<>();
		List<Integer> outOfStep = new ArrayList<>();
		for (Map.Entry<Integer, Version> entry : stored.entrySet()) {
			int number = entry.getKey();
			Project current = replay(number, before(entry.getValue()), live, lastUse);
			PrimaryVersionSpec spec = entry.getValue().getPrimarySpec();
			if (states.containsKey(number)) {
				if (current != null && checksum(current) != checksum(states.get(number))) {
					outOfStep.add(number);
				}
				current = copy(states.get(number));
			}
			if (current == null) {
				continue; // The content of the version was deleted.
			}
			if (hasChecksum(spec)) {
				spec.setProjectStateChecksum(checksum(current));
				changed.put(entry.getValue().eResource(), true);
			}
			if (lastUse.containsKey(number)) {
				live.put(number, current);
			}
		}
		updateHistory(stored, changed);
		if (!outOfStep.isEmpty()) {
			ModelUtil.logWarning("The upgraded history in " + folder.getFileName() + " doesn't lead to the upgraded state of"
					+ " versions " + outOfStep + ". This happens if an upgrade step computes values. Local copies that are"
					+ " older than these versions will report a checksum error when they are updated, so check the project"
					+ " out again there.");
		}
		return changed;
	}

	/** @return the project as the operations that lead to a version make it, or {@code null} if that isn't known */
	private Project replay(int number, Integer before, Map<Integer, Project> live, Map<Integer, Integer> lastUse) {
		if (before == null) {
			return null;
		}
		Project base = lastUse.get(before) == number ? live.remove(before) : live.get(before);
		if (base == null || !changes.containsKey(number)) {
			return null;
		}
		Project current = lastUse.get(before) == number ? base : copy(base);
		for (AbstractOperation operation : EcoreUtil.copyAll(changes.get(number).getOperations())) {
			operation.apply(current);
		}
		return current;
	}

	/** @return the number of the version whose project the operations of {@code version} change, on any branch */
	private static Integer before(Version version) {
		for (EReference reference : List.of(VersioningPackage.Literals.VERSION__PREVIOUS_VERSION,
				VersioningPackage.Literals.VERSION__ANCESTOR_VERSION)) {
			if (version.eGet(reference, false) instanceof InternalEObject before) {
				URI uri = before.eIsProxy() ? before.eProxyURI() : EcoreUtil.getURI(before);
				Matcher matcher = VERSION_NUMBER.matcher(uri.trimFragment().lastSegment());
				return matcher.find() ? Integer.valueOf(matcher.group(1)) : null;
			}
		}
		return null;
	}

	/** The project's history has the newest version of each branch, and the server sends clients the checksum there. */
	private void updateHistory(Map<Integer, Version> stored, Map<Resource, Boolean> changed) throws IOException {
		try (var files = Files.newDirectoryStream(folder, "*.uph")) {
			for (Path file : files) {
				if (root(file) instanceof ProjectHistory history) {
					for (BranchInfo branch : history.getBranches()) {
						update(branch.getHead(), stored);
						update(branch.getSource(), stored);
					}
					changed.put(history.eResource(), true);
				}
			}
		}
	}

	private static void update(PrimaryVersionSpec spec, Map<Integer, Version> stored) {
		if (hasChecksum(spec) && stored.containsKey(spec.getIdentifier())) {
			spec.setProjectStateChecksum(stored.get(spec.getIdentifier()).getPrimarySpec().getProjectStateChecksum());
		}
	}

	/**
	 * Versions have no checksum if the server doesn't work them out. EMFStore gives the first version of a project none
	 * either (0), but an upgrade does: by that, the server tells upgraded copies from others.
	 */
	private static boolean hasChecksum(PrimaryVersionSpec spec) {
		return spec != null && spec.getProjectStateChecksum() != ModelUtil.NO_CHECKSUM
				&& (spec.getProjectStateChecksum() != 0 || spec.getIdentifier() == 0);
	}

	private static Project copy(Project state) {
		return (Project) ((NotifiableIdEObjectCollectionImpl) state).copy();
	}

	private long checksum(Project state) throws IOException {
		try {
			return ModelUtil.computeChecksum(state, ChecksumTimeZone.read(folder));
		} catch (SerializationException e) {
			throw new IOException("The upgraded state's checksum can't be worked out: " + e.getMessage(), e);
		}
	}
}
