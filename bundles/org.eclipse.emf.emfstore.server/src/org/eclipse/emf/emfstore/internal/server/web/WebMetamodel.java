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
package org.eclipse.emf.emfstore.internal.server.web;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EGenericType;
import org.eclipse.emf.ecore.EModelElement;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.util.FeatureMapUtil;
import org.eclipse.emf.ecore.xmi.XMLResource;
import org.eclipse.emf.ecore.xmi.impl.URIHandlerImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.emfstore.internal.admin.Json;
import org.eclipse.emf.emfstore.internal.common.model.Project;

/**
 * Finds the metamodels of a project and writes them as <code>.ecore</code> documents, which refer to each other by the
 * packages' namespace URIs.
 */
final class WebMetamodel {

	private WebMetamodel() {
	}

	/**
	 * @param element a class or feature
	 * @return the namespace URI of its package and its place there, however the package was loaded
	 */
	static String getAddress(EModelElement element) {
		EObject container = element;
		while (!(container instanceof EPackage)) {
			container = container.eContainer();
		}
		final EPackage ePackage = (EPackage) container;
		// within a package, both parts are what EMF uses in documents
		return ePackage.getNsURI() + "#//" + EcoreUtil.getRelativeURIFragmentPath(ePackage, element); //$NON-NLS-1$
	}

	/**
	 * @param project a project
	 * @return the outermost packages whose classes the project uses, and those that they refer to, without Ecore itself
	 */
	static List<EPackage> getPackages(Project project) {
		final Set<EPackage> found = new LinkedHashSet<EPackage>();
		final Deque<EPackage> waiting = new ArrayDeque<EPackage>();
		final Set<EObject> classes = new LinkedHashSet<EObject>();
		final TreeIterator<EObject> contents = project.eAllContents();
		while (contents.hasNext()) {
			final EObject element = contents.next();
			classes.add(element.eClass());
			addWildcards(element, classes);
		}
		for (final EObject each : classes) {
			add(each, found, waiting);
		}
		while (!waiting.isEmpty()) {
			final TreeIterator<EObject> metaobjects = waiting.remove().eAllContents();
			while (metaobjects.hasNext()) {
				final EObject metaobject = metaobjects.next();
				for (final EObject target : metaobject.eCrossReferences()) {
					if (target instanceof EClassifier || metaobject instanceof EGenericType) {
						add(target, found, waiting);
					}
				}
			}
		}
		return new ArrayList<EPackage>(found);
	}

	/* features of other packages, which a wildcard lets into a feature map */
	private static void addWildcards(EObject element, Set<EObject> classes) {
		element.eClass().getEAllAttributes().stream()
			.filter(attribute -> FeatureMapUtil.isFeatureMap(attribute) && element.eIsSet(attribute))
			.forEach(attribute -> {
				for (final FeatureMap.Entry entry : (FeatureMap) element.eGet(attribute)) {
					classes.add(entry.getEStructuralFeature().getEContainingClass());
				}
			});
	}

	private static void add(EObject metaobject, Set<EPackage> found, Deque<EPackage> waiting) {
		final EObject root = EcoreUtil.getRootContainer(metaobject);
		if (root instanceof EPackage && root != EcorePackage.eINSTANCE
			&& found.add((EPackage) root)) {
			waiting.add((EPackage) root);
		}
	}

	/**
	 * @param packages the packages, with all others that they refer to
	 * @return the documents by the namespace URIs of the packages, as pairs
	 * @throws IOException if a package can't be written
	 */
	static List<Object> write(Collection<EPackage> packages) throws IOException {
		// copies, because each has to be alone in a document that is named after it
		final EcoreUtil.Copier copier = new EcoreUtil.Copier();
		final Map<EPackage, XMLResource> documents = new HashMap<EPackage, XMLResource>();
		for (final EPackage ePackage : packages) {
			final XMLResource document = new XMIResourceImpl(URI.createURI(ePackage.getNsURI()));
			document.getContents().add(copier.copy(ePackage));
			documents.put(ePackage, document);
		}
		copier.copyReferences();
		final Map<Object, Object> options = new HashMap<Object, Object>();
		options.put(XMLResource.OPTION_ENCODING, "UTF-8"); //$NON-NLS-1$
		options.put(XMLResource.OPTION_URI_HANDLER, new URIHandlerImpl() {
			@Override
			public URI deresolve(URI uri) {
				// only references within the document lose their address
				return uri.trimFragment().equals(baseURI) ? URI.createURI('#' + uri.fragment()) : uri;
			}
		});
		final List<Object> result = new ArrayList<Object>();
		for (final EPackage ePackage : packages) {
			final StringWriter text = new StringWriter();
			documents.get(ePackage).save(text, options);
			result.add(Json.object("nsURI", ePackage.getNsURI(), //$NON-NLS-1$
				"ecore", text.toString())); //$NON-NLS-1$
		}
		return result;
	}
}
