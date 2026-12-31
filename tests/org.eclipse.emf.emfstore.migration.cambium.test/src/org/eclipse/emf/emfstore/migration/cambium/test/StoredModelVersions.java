/*
 * Copyright (c) 2026 Bindery contributors.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.emf.emfstore.migration.cambium.test;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.eclipse.emf.common.util.BasicMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.impl.EPackageRegistryImpl;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.emfstore.internal.server.model.versioning.impl.persistent.XmlTags;

import com.humanfactor.emf.emodel.EModel;
import com.humanfactor.emf.emodel.EModelEvolution;
import com.humanfactor.emf.emodel.EModelFactory;
import com.humanfactor.emf.emodel.DynamicEPackageDescriptor;
import com.humanfactor.emf.emodel.EPackageEvolution;
import com.humanfactor.emf.emodel.ResourceDescriptor;
import com.humanfactor.emf.emodel.packageevolution.factory.metadataextractor.MetadataExtractor;
import com.humanfactor.emf.emodel.registry.IMigrator;
import com.humanfactor.emf.emodel.upgrade.EModelEvolutionModelUpgrader;
import com.humanfactor.emf.emodel.upgrade.copier.CopierMigrator;
import com.humanfactor.emf.emodel.upgrade.copier.NameMatchingVersionCopier;
import com.humanfactor.emf.emodel.upgrade.copier.ValueCarryPolicy;
import com.humanfactor.emf.emodel.upgrade.copier.VersionCopier;
import com.humanfactor.emf.upgrade.VersionIdentifier;

/**
 * A trial of what the first incompatible change to EMFStore's own models takes. It treats all of them as one model with
 * versions: {@link #TODAY}, whose nsURIs are the ones without a version, {@link #NEXT}, in which some classes and
 * features have other names, and {@link #BEFORE}, which is like {@link #NEXT} but older, so that its files can be
 * upgraded to ones that EMFStore reads. The elements of applications in the same files keep their metamodel.
 */
@SuppressWarnings("nls")
final class StoredModelVersions implements AutoCloseable {

	static final String BEFORE = "0.9.0";
	static final String TODAY = "1.0.0";
	static final String NEXT = "2.0.0";

	/** The bundle that ships the models of version {@link #TODAY}. */
	static final String BASELINE = "platform:/plugin/org.eclipse.emf.emfstore.migration.cambium/model/" + TODAY + "/";
	static final List<String> FILES = List.of("common.ecore", "server.ecore", "client.ecore", "replica.ecore");

	private static final String EMFSTORE = "http://eclipse.org/emf/emfstore/";
	/** A package that applications use, which has a version of its own. */
	private static final String DIRECTORY = EMFSTORE + "client/directory/";
	private static final String REPLICA = EMFSTORE + "client/replica";
	private static final Pattern VERSIONED = Pattern.compile("(.*?)/?(\\d+\\.\\d+\\.\\d+)");

	/** Today's names, and those of the other versions. */
	private static final Map<String, String> CLASSES = Map.of("AttributeOperation", "ValueOperation", "Project",
			"ElementTree");
	private static final Map<String, Map<String, String>> FEATURES = Map.of( //
			"PrimaryVersionSpec", Map.of("projectStateChecksum", "checksum"), //
			"CreateDeleteOperation", Map.of("modelElement", "element", "eObjectToIdMap", "ids"), //
			"ProjectHistory", Map.of("versions", "history"), //
			"ProjectSpace", Map.of("baseVersion", "base"), //
			"Project", Map.of("modelElements", "roots"));

	private final Map<String, Map<String, EPackage>> packages = new LinkedHashMap<>();
	private final Map<String, EModel> models = new LinkedHashMap<>();
	private final EModelEvolution evolution = EModelFactory.eINSTANCE.createEModelEvolution();

	StoredModelVersions() throws Exception {
		evolution.setName("EMFStore");
		EPackageEvolution all = EModelFactory.eINSTANCE.createEPackageEvolution();
		all.setPackageId("EMFStore");
		evolution.getPackageEvolutions().add(all);
		for (String version : List.of(BEFORE, TODAY, NEXT)) {
			Map<String, EPackage> loaded = load(version);
			packages.put(version, loaded);
			EModel model = EModelFactory.eINSTANCE.createEModel();
			model.setVersionId(new VersionIdentifier(version));
			evolution.getModels().add(model);
			for (EPackage ePackage : loaded.values()) {
				DynamicEPackageDescriptor descriptor = EModelFactory.eINSTANCE.createDynamicEPackageDescriptor();
				descriptor.setVersionId(new VersionIdentifier(version));
				descriptor.setNsURI(ePackage.getNsURI());
				descriptor.setEPackage(ePackage);
				all.getDynamicEPackageDescriptors().add(descriptor);
				model.getDependentEPackages().add(descriptor);
			}
			ResourceDescriptor resource = EModelFactory.eINSTANCE.createDynamicResourceDescriptor();
			resource.setContentType(root(version));
			model.setResourceDescriptor(resource);
			models.put(version, model);
		}
		addStep(BEFORE, TODAY);
		addStep(TODAY, NEXT);
	}

	private String root(String version) {
		return packages.get(version).values().iterator().next().getNsURI();
	}

	private void addStep(String from, String to) {
		models.get(from).setMigrator(EModelFactory.eINSTANCE.createMigrator());
		models.get(from).getMigrator().setNextEModel(models.get(to));
		IMigrator.Registry.INSTANCE.put(root(from), new Step(from, to));
	}

	@Override
	public void close() {
		IMigrator.Registry.INSTANCE.remove(root(BEFORE));
		IMigrator.Registry.INSTANCE.remove(root(TODAY));
	}

	// --- The versions ---

	/** @return the nsURI of the same package in a version: only new packages have one with a version from the start */
	static String nsUri(String nsUri, String version) {
		Matcher matcher = VERSIONED.matcher(nsUri);
		String name = matcher.matches() ? matcher.group(1) : nsUri;
		boolean unversioned = TODAY.equals(version) && !name.equals(REPLICA);
		if (name.equals(EMFSTORE + "server/model/versioning/events/server") || name.endsWith("/events/server/")) {
			// the only one that ends with a slash
			name = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
			return unversioned ? name + "/" : name + "/" + version;
		}
		return unversioned ? name : name + "/" + version;
	}

	static boolean isStoredModel(String nsUri) {
		return nsUri != null && nsUri.startsWith(EMFSTORE) && !nsUri.startsWith(DIRECTORY);
	}

	/** @return the packages of a version by their nsURIs */
	static Map<String, EPackage> load(String version) throws IOException {
		ResourceSet resourceSet = new ResourceSetImpl();
		resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap().put("ecore", new XMIResourceFactoryImpl());
		Map<String, EPackage> result = new LinkedHashMap<>();
		for (String name : FILES) {
			Resource resource = resourceSet.getResource(URI.createURI(BASELINE + name), true);
			collect((EPackage) resource.getContents().get(0), result);
		}
		EcoreUtil.resolveAll(resourceSet);
		if (TODAY.equals(version)) {
			return result;
		}
		Map<String, EPackage> changed = new LinkedHashMap<>();
		for (EPackage ePackage : result.values()) {
			for (EClass eClass : ePackage.getEClassifiers().stream().filter(EClass.class::isInstance)
					.map(EClass.class::cast).toList()) {
				Map<String, String> names = FEATURES.getOrDefault(eClass.getName(), Map.of());
				for (EStructuralFeature feature : eClass.getEStructuralFeatures()) {
					feature.setName(names.getOrDefault(feature.getName(), feature.getName()));
				}
				eClass.setName(CLASSES.getOrDefault(eClass.getName(), eClass.getName()));
			}
			ePackage.setNsURI(nsUri(ePackage.getNsURI(), version));
			changed.put(ePackage.getNsURI(), ePackage);
		}
		return changed;
	}

	private static void collect(EPackage ePackage, Map<String, EPackage> result) {
		result.put(ePackage.getNsURI(), ePackage);
		ePackage.getESubpackages().forEach(child -> collect(child, result));
	}

	/** One step, for a file whose root is of any of the packages. */
	private final class Step extends CopierMigrator {

		private final String from;
		private final String to;

		Step(String from, String to) {
			super(root(from), root(to));
			this.from = from;
			this.to = to;
		}

		@Override
		protected boolean canMigrate(EObject source) {
			return packages.get(from).containsKey(source.eClass().getEPackage().getNsURI());
		}

		@Override
		public VersionCopier createCopier(EModel target) {
			return new Copier(target, to);
		}
	}

	/** Copies EMFStore's objects to the other version, and what applications put into them as it is. */
	private final class Copier extends NameMatchingVersionCopier {

		private static final long serialVersionUID = 1L;
		private final String to;

		Copier(EModel target, String to) {
			super(target);
			this.to = to;
			boolean forward = NEXT.equals(to);
			CLASSES.forEach((today, other) -> declareClassRename(forward ? today : other, forward ? other : today));
			FEATURES.forEach((eClass, names) -> names.forEach((today, other) -> declareFeatureRename(
					forward ? eClass : CLASSES.getOrDefault(eClass, eClass), forward ? today : other,
					forward ? other : today)));
		}

		@Override
		protected EClass getTarget(EClass source) {
			return isStoredModel(source.getEPackage().getNsURI()) ? super.getTarget(source) : source;
		}

		@Override
		protected EStructuralFeature getTarget(EStructuralFeature source) {
			return isStoredModel(source.getEContainingClass().getEPackage().getNsURI()) ? super.getTarget(source)
					: source;
		}

		@Override
		protected EPackage getTargetEPackage(EClass source) {
			return packages.get(to).get(nsUri(source.getEPackage().getNsURI(), to));
		}

		@Override
		protected MetadataExtractor getMetadataExtractor() {
			return null; // only getTargetEPackage would need it
		}

		@Override
		public void finalize(EObject source, EObject copy) {
			// the names are all that differs
		}
	}

	// --- Files ---

	/** Upgrades every file of EMFStore's in a folder and its subfolders; returns the files. */
	List<Path> upgrade(Path folder, String from, String to) throws Exception {
		List<Path> upgraded = new ArrayList<>();
		for (Path file : files(folder)) {
			String text = text(file);
			if (!text.contains("\"" + EMFSTORE)) {
				continue;
			}
			if (text.startsWith(XmlTags.XML_HEADER)) {
				upgradeOperations(file, text, from, to);
			} else {
				save(file, upgrade(resource(text, from), from, to));
			}
			upgraded.add(file);
		}
		return upgraded;
	}

	/** Gives files the nsURIs of another version with the same content. */
	static void relabel(Path folder, String from, String to) throws IOException {
		Pattern nsUris = Pattern.compile("\"(" + Pattern.quote(EMFSTORE) + "[^\"]*/)" + Pattern.quote(from) + "\"");
		for (Path file : files(folder)) {
			String text = text(file);
			if (text.contains("\"" + EMFSTORE)) {
				write(file, nsUris.matcher(text).replaceAll("\"$1" + to + "\""));
			}
		}
	}

	private static List<Path> files(Path folder) throws IOException {
		try (Stream<Path> files = Files.walk(folder)) {
			return files.filter(Files::isRegularFile).sorted().toList();
		}
	}

	private static String text(Path file) throws IOException {
		try (InputStream in = Files.newInputStream(file);
				InputStream content = isCompressed(file) ? new GZIPInputStream(in) : in) {
			return new String(content.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	private static boolean isCompressed(Path file) {
		return file.toString().endsWith(".xmi.gz");
	}

	private static void write(Path file, String text) throws IOException {
		try (OutputStream out = Files.newOutputStream(file);
				OutputStream content = isCompressed(file) ? new GZIPOutputStream(out) : out) {
			content.write(text.getBytes(StandardCharsets.UTF_8));
		}
	}

	private XMIResource resource(String text, String version) throws IOException {
		ResourceSet resourceSet = new ResourceSetImpl();
		EPackage.Registry registry = new EPackageRegistryImpl(EPackage.Registry.INSTANCE);
		registry.putAll(packages.get(version));
		resourceSet.setPackageRegistry(registry);
		XMIResource resource = new XMIResourceImpl(URI.createURI("stored.xmi"));
		resourceSet.getResources().add(resource);
		resource.load(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)),
				Map.of(XMLResource.OPTION_DEFER_IDREF_RESOLUTION, true));
		return resource;
	}

	private XMIResource upgrade(XMIResource source, String from, String to) throws Exception {
		XMIResource result = new XMIResourceImpl(source.getURI());
		result.setEncoding("UTF-8");
		for (EObject root : List.copyOf(source.getContents())) {
			EModelEvolutionModelUpgrader upgrader = new EModelEvolutionModelUpgrader(evolution);
			upgrader.setValueCarryPolicy(ValueCarryPolicy.STRICT);
			EObject upgraded = upgrader.upgrade(root, models.get(from),
					models.get(to), new BasicMonitor());
			XMIResource step = (XMIResource) upgraded.eResource();
			Map<EObject, String> ids = new LinkedHashMap<>();
			for (Iterator<EObject> all = EcoreUtil.getAllProperContents(step, false); all.hasNext();) {
				EObject object = all.next();
				if (step.getID(object) != null) {
					ids.put(object, step.getID(object));
				}
			}
			result.getContents().add(upgraded);
			ids.forEach(result::setID);
		}
		return result;
	}

	private static void save(Path file, XMIResource resource) throws IOException {
		write(file, toString(resource, Map.of()));
	}

	private static String toString(XMIResource resource, Map<?, ?> options) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		resource.save(out, options);
		return out.toString(StandardCharsets.UTF_8);
	}

	/** The operations of a file-based change package, each a document of its own between two tags. */
	private void upgradeOperations(Path file, String text, String from, String to) throws Exception {
		StringBuilder result = new StringBuilder();
		StringBuilder operation = null;
		try (BufferedReader lines = new BufferedReader(new StringReader(text))) {
			for (String line = lines.readLine(); line != null; line = lines.readLine()) {
				if ("<operations>".equals(line.trim())) {
					operation = new StringBuilder();
				} else if ("</operations>".equals(line.trim())) {
					XMIResource upgraded = upgrade(resource(operation.toString(), from), from, to);
					result.append("<operations>\n")
							.append(toString(upgraded, Map.of(XMLResource.OPTION_DECLARE_XML, false)).trim())
							.append("\n</operations>\n");
					operation = null;
				} else if (operation != null) {
					operation.append(line).append('\n');
				} else {
					result.append(withVersion(line, to)).append('\n');
				}
			}
		}
		write(file, result.toString().trim());
	}

	/** Changes the nsURIs in the tags around the operations, which EMFStore writes as text. */
	private static String withVersion(String line, String version) {
		return Pattern.compile("\"(" + Pattern.quote(EMFSTORE) + "[^\"]*)\"").matcher(line)
				.replaceAll(nsUri -> "\"" + nsUri(nsUri.group(1), version) + "\"");
	}
}
