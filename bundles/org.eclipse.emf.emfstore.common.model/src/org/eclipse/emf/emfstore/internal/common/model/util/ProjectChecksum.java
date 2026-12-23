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
package org.eclipse.emf.emfstore.internal.common.model.util;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.emfstore.internal.common.CommonUtil;
import org.eclipse.emf.emfstore.internal.common.EMFStoreResource;
import org.eclipse.emf.emfstore.internal.common.EMFStoreResourceHelper;
import org.eclipse.emf.emfstore.internal.common.FeatureMapResource;
import org.eclipse.emf.emfstore.internal.common.ResourceFactoryRegistry;
import org.eclipse.emf.emfstore.internal.common.model.ModelPackage;
import org.eclipse.emf.emfstore.internal.common.model.impl.IdEObjectCollectionImpl;

/**
 * Computes a project's checksum from the project itself. The checksum is defined as that of the text EMF writes for a
 * copy of the project, with its top-level elements sorted by id; copying took more than half of the time. This class
 * has EMF write the same text without the copy: ids and references come from the project's ids, and the top-level
 * elements are sorted on the side.
 * <p>
 * Where the copy could differ from the project, there is no result, and the caller must make the copy: when an
 * element refers to one outside the project, is or holds a proxy, lies in a resource of its own, has no id or shares
 * one, or when its class has a persistent feature that EMF does not copy.
 * </p>
 */
final class ProjectChecksum {

	private ProjectChecksum() {
	}

	/**
	 * Computes the checksum of a project.
	 *
	 * @param project the project
	 * @param sort whether to sort the top-level elements by id
	 * @param options the save options that define the text
	 * @return the checksum, or {@code null} if it takes a copy of the project to compute it
	 * @throws SerializationException if the project cannot be written
	 */
	static Long compute(IdEObjectCollectionImpl project, boolean sort, Map<?, ?> options)
		throws SerializationException {
		final Resource resource = project.eResource();
		if (!project.hasUniqueCachedIds() || resource != null && !(resource instanceof XMLResource)) {
			return null;
		}
		final ResourceSetImpl resourceSet = new ResourceSetImpl();
		resourceSet.setResourceFactoryRegistry(new ResourceFactoryRegistry());
		final EMFStoreResource target = (EMFStoreResource) resourceSet.createResource(ModelUtil.VIRTUAL_URI);
		target.setEncoding(CommonUtil.getEncoding());
		final ChecksumCalculatorWriter writer = new ChecksumCalculatorWriter();
		try {
			new Save(new Helper(target, (XMLResource) resource, project), project, sort).save(target, writer, options);
		} catch (final CopyNeededException ex) {
			return null;
		} catch (final IOException ex) {
			throw new SerializationException(ex);
		}
		return Long.valueOf(writer.getChecksum());
	}

	/** Thrown where the text of the copy could differ from that of the project. */
	private static final class CopyNeededException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		CopyNeededException() {
			super(null, null, false, false);
		}
	}

	/** Takes ids and references from the project instead of from the resource written to. */
	private static final class Helper extends EMFStoreResourceHelper {
		private final XMLResource projectResource;
		private final IdEObjectCollectionImpl project;
		private String referencePrefix;

		Helper(EMFStoreResource target, XMLResource projectResource, IdEObjectCollectionImpl project) {
			super(target);
			this.projectResource = projectResource;
			this.project = project;
		}

		/** The resource the elements are in, which tells EMF that references between them are internal. */
		@Override
		public XMLResource getResource() {
			return projectResource == null ? super.getResource() : projectResource;
		}

		@Override
		public String getID(EObject element) {
			return element == project ? null : idOf(element);
		}

		@Override
		public String getIDREF(EObject element) {
			return idOf(element);
		}

		@Override
		public String getHREF(EObject element) {
			final String id = idOf(element);
			if (referencePrefix == null) {
				final String reference = deresolve(resource.getURI().appendFragment(id)).toString();
				referencePrefix = reference.substring(0, reference.length() - id.length());
			}
			return referencePrefix + id;
		}

		private String idOf(EObject element) {
			final String id = project.getCachedId(element);
			if (id == null) {
				throw new CopyNeededException();
			}
			return id;
		}
	}

	/** Writes the project although it is not in the resource written to. */
	private static final class Save extends FeatureMapResource.Save {
		private final IdEObjectCollectionImpl project;
		private final boolean sort;
		// the references that entries of feature maps are for, which are written as links
		private final Set<EStructuralFeature> entryReferences = new HashSet<EStructuralFeature>();
		private final Set<EClass> checkedClasses = new HashSet<EClass>();

		Save(Helper helper, IdEObjectCollectionImpl project, boolean sort) {
			super(helper);
			this.project = project;
			this.sort = sort;
		}

		@Override
		public void traverse(List<? extends EObject> contents) {
			super.traverse(Collections.singletonList(project));
		}

		@Override
		protected void writeTopAttributes(EObject top) {
			// nothing about the project's container: a copy has none
		}

		@Override
		protected boolean writeTopElements(EObject top) {
			return false;
		}

		@Override
		protected void saveContainedMany(EObject element, EStructuralFeature feature) {
			if (!sort || element != project || feature != ModelPackage.Literals.PROJECT__MODEL_ELEMENTS) {
				super.saveContainedMany(element, feature);
				return;
			}
			final List<EObject> sorted = new ArrayList<EObject>(project.getModelElements());
			for (final EObject child : sorted) {
				helper.getID(child);
			}
			Collections.sort(sorted, new Comparator<EObject>() {
				public int compare(EObject first, EObject second) {
					return helper.getID(first).compareTo(helper.getID(second));
				}
			});
			for (final EObject child : sorted) {
				saveElement((InternalEObject) child, feature);
			}
		}

		@Override
		protected void saveElementID(EObject element) {
			final EClass eClass = element.eClass();
			if (checkedClasses.add(eClass)) {
				for (final EStructuralFeature feature : eClass.getEAllStructuralFeatures()) {
					final boolean isCopied = feature.isChangeable() && !feature.isDerived();
					final boolean isContainer = feature instanceof EReference && ((EReference) feature).isContainer();
					if (!isCopied && !feature.isTransient() && !isContainer) {
						throw new CopyNeededException();
					}
				}
			}
			super.saveElementID(element);
		}

		@Override
		protected boolean saveElementFeatureMap(EObject owner, EStructuralFeature map) {
			for (final FeatureMap.Entry entry : (FeatureMap) owner.eGet(map)) {
				if (entry.getEStructuralFeature() instanceof EReference
					&& !((EReference) entry.getEStructuralFeature()).isContainment()) {
					entryReferences.add(entry.getEStructuralFeature());
				}
			}
			return super.saveElementFeatureMap(owner, map);
		}

		@Override
		protected void saveHref(EObject remote, EStructuralFeature feature) {
			if (!entryReferences.contains(feature)) {
				// a proxy or an element in a resource of its own
				throw new CopyNeededException();
			}
			super.saveHref(remote, feature);
		}
	}
}
