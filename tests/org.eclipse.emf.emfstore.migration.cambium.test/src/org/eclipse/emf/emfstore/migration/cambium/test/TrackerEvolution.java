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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.Iterator;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.ExtendedMetaData;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;

import com.humanfactor.emf.emodel.EModel;
import com.humanfactor.emf.emodel.EModelEvolution;
import com.humanfactor.emf.emodel.EPackageDescriptorType;
import com.humanfactor.emf.emodel.VersionedEPackageDescriptor;
import com.humanfactor.emf.emodel.epackage.util.VersionedEPackageException;
import com.humanfactor.emf.emodel.evolutionbuilder.BaseEvolutionBuilder;
import com.humanfactor.emf.emodel.evolutionbuilder.EModelEvolutionBuilderFactory;
import com.humanfactor.emf.emodel.packageevolution.factory.EPackageEvolutionFactoryException;
import com.humanfactor.emf.emodel.packageevolution.factory.directory.DynamicEPackageEvolutionBuilder;
import com.humanfactor.emf.emodel.packageevolution.factory.directory.EPackageEvolutionBuilderFactory;
import com.humanfactor.emf.emodel.packageevolution.factory.metadataextractor.BaseMetadataExtractor;
import com.humanfactor.emf.emodel.packageevolution.factory.metadataextractor.MetadataExtractor;
import com.humanfactor.emf.emodel.packageevolution.factory.metadataextractor.URISegmentMetadataExtractor;
import com.humanfactor.emf.emodel.upgrade.EModelEvolutionModelUpgrader;
import com.humanfactor.emf.emodel.upgrade.copier.CopierMigrator;
import com.humanfactor.emf.emodel.upgrade.copier.NameMatchingVersionCopier;
import com.humanfactor.emf.emodel.upgrade.copier.VersionCopier;
import com.humanfactor.emf.upgrade.ModelEvolutionException;
import com.humanfactor.emf.upgrade.VersionException;
import com.humanfactor.emf.upgrade.VersionIdentifier;

/**
 * A tracker metamodel in two versions, built into a real Cambium evolution. From 1.0.0 to 2.0.0 an {@code Issue}
 * becomes a {@code Ticket}, its {@code title} becomes {@code name}, and its {@code notes} are dropped. A board's
 * {@code issues} keep their name. An issue also has a feature map, {@code log}: its {@code comment} becomes
 * {@code remark}, its {@code children} become {@code subtasks}, and its {@code hint} is dropped.
 */
final class TrackerEvolution {

	static final String HOST = "http://emfstore.test/";
	static final String OLD = HOST + "Tracker/1.0.0";
	static final String NEW = HOST + "Tracker/2.0.0";

	private static TrackerEvolution instance;

	final EModelEvolution evolution;

	/** One version of the metamodel. */
	record Version(EClass board, EAttribute boardName, EReference issues, EClass issue, EAttribute title,
			EAttribute notes) {

		@SuppressWarnings("unchecked")
		EList<EObject> issuesOf(EObject board) {
			return (EList<EObject>) board.eGet(issues);
		}

		EObject newBoard(String name, String... titles) {
			EObject root = EcoreUtil.create(board);
			root.eSet(root.eClass().getEStructuralFeature("start"), new Date(0));
			root.eSet(boardName, name);
			for (String text : titles) {
				issuesOf(root).add(newIssue(text));
			}
			return root;
		}

		EObject newIssue(String text) {
			EObject issue = EcoreUtil.create(this.issue);
			issue.eSet(title, text);
			return issue;
		}

		/** What an issue refers to: {@code related} elements in any metamodel, or the issues it {@code blocks}. */
		@SuppressWarnings("unchecked")
		EList<EObject> links(EObject issue, String reference) {
			return (EList<EObject>) issue.eGet(issue.eClass().getEStructuralFeature(reference));
		}

		List<Object> titlesOf(EObject board) {
			return issuesOf(board).stream().map(child -> child.eGet(title)).toList();
		}
	}

	private TrackerEvolution() throws Exception {
		Path model = Files.createTempDirectory("emfstore-tracker").resolve("model");
		writeEcore(model, "1.0.0", "Issue", "title", true);
		writeEcore(model, "2.0.0", "Ticket", "name", false);
		evolution = new EModelEvolutionBuilderFactory(new Builder(URI.createFileURI(model.toString())))
				.createEModelEvolution();
		for (EModel eModel : evolution.getModels()) {
			for (VersionedEPackageDescriptor descriptor : eModel.getDependentEPackages()) {
				EPackage ePackage = descriptor.getEPackage();
				EPackage.Registry.INSTANCE.put(ePackage.getNsURI(), ePackage);
				Resource.Factory.Registry.INSTANCE.getContentTypeToFactoryMap().put(ePackage.getNsURI(),
						new XMIResourceFactoryImpl());
			}
		}
	}

	static synchronized TrackerEvolution get() throws Exception {
		if (instance == null) {
			instance = new TrackerEvolution();
		}
		return instance;
	}

	/** A new upgrader over the evolution, as an application registers one. */
	EModelEvolutionModelUpgrader upgrader() {
		return new EModelEvolutionModelUpgrader(evolution);
	}

	Version version(String nsUri) throws ModelEvolutionException {
		EPackage ePackage = evolution.findEModel(nsUri).getRootEPackage().getEPackage();
		EClass board = (EClass) ePackage.getEClassifiers().get(0);
		EClass issue = (EClass) ePackage.getEClassifiers().get(1);
		return new Version(board, (EAttribute) board.getEStructuralFeature("name"),
				(EReference) board.getEStructuralFeature("issues"), issue,
				(EAttribute) issue.getEStructuralFeatures().get(0),
				(EAttribute) issue.getEStructuralFeature("notes"));
	}

	/** Writes {@code model/emfstore.test/Tracker/<version>/Tracker.ecore}, where the evolution builder looks. */
	private static void writeEcore(Path model, String version, String issueName, String titleName, boolean notes)
			throws IOException {
		EcoreFactory f = EcoreFactory.eINSTANCE;
		EPackage pkg = f.createEPackage();
		pkg.setName("tracker");
		pkg.setNsPrefix("tracker");
		pkg.setNsURI(HOST + "Tracker/" + version);
		EClass board = f.createEClass();
		board.setName("Board");
		EClass issue = f.createEClass();
		issue.setName(issueName);
		pkg.getEClassifiers().addAll(List.of(board, issue));
		EAttribute title = f.createEAttribute();
		title.setName(titleName);
		title.setEType(EcorePackage.Literals.ESTRING);
		issue.getEStructuralFeatures().add(title);
		if (notes) {
			EAttribute text = f.createEAttribute();
			text.setName("notes");
			text.setEType(EcorePackage.Literals.ESTRING);
			issue.getEStructuralFeatures().add(text);
		}
		EAttribute length = f.createEAttribute();
		length.setName("length");
		length.setEType(EcorePackage.Literals.EINT);
		if (!notes) {
			issue.getEStructuralFeatures().add(length);
		}
		EAttribute log = f.createEAttribute();
		log.setName("log");
		log.setEType(EcorePackage.Literals.EFEATURE_MAP_ENTRY);
		log.setUpperBound(-1);
		issue.getEStructuralFeatures().add(log);
		ExtendedMetaData.INSTANCE.setFeatureKind(log, ExtendedMetaData.GROUP_FEATURE);
		ExtendedMetaData.INSTANCE.setName(log, "log:group");
		EAttribute comment = f.createEAttribute();
		comment.setName(notes ? "comment" : "remark");
		comment.setEType(EcorePackage.Literals.ESTRING);
		EReference children = f.createEReference();
		children.setName(notes ? "children" : "subtasks");
		children.setEType(issue);
		children.setContainment(true);
		EAttribute hint = f.createEAttribute();
		hint.setName("hint");
		hint.setEType(EcorePackage.Literals.ESTRING);
		for (EStructuralFeature entry : notes ? List.of(comment, children, hint) : List.of(comment, children)) {
			entry.setUpperBound(-1);
			entry.setVolatile(true);
			entry.setTransient(true);
			entry.setDerived(true);
			issue.getEStructuralFeatures().add(entry);
			ExtendedMetaData.INSTANCE.setFeatureKind(entry, ExtendedMetaData.ELEMENT_FEATURE);
			ExtendedMetaData.INSTANCE.setName(entry, entry.getName());
			ExtendedMetaData.INSTANCE.setGroup(entry, log);
		}
		EReference related = f.createEReference();
		related.setName("related");
		related.setEType(EcorePackage.Literals.EOBJECT);
		related.setUpperBound(-1);
		issue.getEStructuralFeatures().add(related);
		EReference blocks = f.createEReference();
		EReference blockedBy = f.createEReference();
		blocks.setName("blocks");
		blockedBy.setName("blockedBy");
		blocks.setEOpposite(blockedBy);
		blockedBy.setEOpposite(blocks);
		for (EReference end : List.of(blocks, blockedBy)) {
			end.setEType(issue);
			end.setUpperBound(-1);
			issue.getEStructuralFeatures().add(end);
		}
		EAttribute name = f.createEAttribute();
		name.setName("name");
		name.setEType(EcorePackage.Literals.ESTRING);
		EReference issues = f.createEReference();
		issues.setName("issues");
		issues.setEType(issue);
		issues.setContainment(true);
		issues.setUpperBound(-1);
		EAttribute start = f.createEAttribute();
		start.setName("start");
		start.setEType(EcorePackage.Literals.EDATE);
		board.getEStructuralFeatures().addAll(List.of(name, issues, start));
		Path file = model.resolve("emfstore.test").resolve("Tracker").resolve(version).resolve("Tracker.ecore");
		Files.createDirectories(file.getParent());
		Resource resource = new XMIResourceImpl(URI.createFileURI(file.toString()));
		resource.getContents().add(pkg);
		resource.save(null);
	}

	private static final class Builder extends BaseEvolutionBuilder {

		private final URI modelDirectory;

		Builder(URI modelDirectory) {
			this.modelDirectory = modelDirectory;
		}

		@Override
		public EPackageEvolutionBuilderFactory getPackageEvolutionBuilderFactory() {
			return packageId -> List.of(new DynamicEPackageEvolutionBuilder(modelDirectory,
					new String[] { "Tracker.ecore" }, new NsUriMetadataExtractor()));
		}

		@Override
		protected String[] getPackageIds() {
			return new String[] { "Tracker" };
		}

		@Override
		public String getNSURIRegExPattern() {
			return "http://emfstore\\.test/Tracker/\\d+\\.\\d+\\.\\d+$";
		}

		@Override
		protected String getFileExtension(VersionedEPackageDescriptor descriptor) {
			return "xmi";
		}

		@Override
		public void buildEModels() throws VersionedEPackageException {
			try {
				EModel next = createEModel("Tracker", new VersionIdentifier(2, 0, 0), EPackageDescriptorType.DYNAMIC);
				eModelEvolution.getModels().add(next);
				eModelEvolution.getModels().add(
						createEModel("Tracker", new VersionIdentifier(1, 0, 0), EPackageDescriptorType.DYNAMIC, next));
			} catch (VersionException e) {
				throw new IllegalStateException(e);
			}
			autoWireScannedMigrators(List.of(new TrackerMigrator()));
		}
	}

	/** Version and package ID from the ecore's own nsURI, {@code http://emfstore.test/<id>/<version>}. */
	private static final class NsUriMetadataExtractor extends BaseMetadataExtractor {

		@Override
		public VersionIdentifier extractVersion(URI ecoreFileURI) throws EPackageEvolutionFactoryException {
			URI ns = URI.createURI(getNsURI(ecoreFileURI));
			try {
				return new VersionIdentifier(ns.segment(ns.segmentCount() - 1));
			} catch (VersionException e) {
				throw new EPackageEvolutionFactoryException(e);
			}
		}

		@Override
		public String extractPackageId(URI ecoreFileURI) throws EPackageEvolutionFactoryException {
			URI ns = URI.createURI(getNsURI(ecoreFileURI));
			return ns.segment(ns.segmentCount() - 2);
		}

		@Override
		public String extractNsURISchemeAndHostName(URI ecoreFileURI) throws EPackageEvolutionFactoryException {
			URI ns = URI.createURI(getNsURI(ecoreFileURI));
			return ns.scheme() + "://" + ns.host();
		}
	}

	/** Tracker 1.0.0 to 2.0.0. */
	public static final class TrackerMigrator extends CopierMigrator {

		public TrackerMigrator() {
			super(OLD, NEW);
		}

		@Override
		public VersionCopier createCopier(EModel targetEModel) {
			return new TrackerCopier(targetEModel);
		}
	}

	/** Whether the step to 2.0.0 also computes a ticket's {@code length} from its name. */
	static volatile boolean computing;

	static final class TrackerCopier extends NameMatchingVersionCopier {

		private static final long serialVersionUID = 1L;

		TrackerCopier(EModel targetEModel) {
			super(targetEModel);
			declareClassRename("Issue", "Ticket");
			declareFeatureRename("Issue", "title", "name");
			declareFeatureRename("Issue", "comment", "remark");
			declareFeatureRename("Issue", "children", "subtasks");
		}

		@Override
		protected MetadataExtractor getMetadataExtractor() {
			// nsURI shape http://<host>/<packageId>/<version>.
			return new URISegmentMetadataExtractor(0, 0, 1, "http");
		}

		@Override
		public void finalize(EObject sourceEObject, EObject copiedEObject) {
			for (Iterator<EObject> all = copiedEObject.eAllContents(); computing && all.hasNext();) {
				EObject element = all.next();
				EStructuralFeature length = element.eClass().getEStructuralFeature("length");
				Object name = element.eGet(element.eClass().getEStructuralFeature("name"));
				if (length != null && name != null) {
					element.eSet(length, name.toString().length());
				}
			}
		}
	}
}
