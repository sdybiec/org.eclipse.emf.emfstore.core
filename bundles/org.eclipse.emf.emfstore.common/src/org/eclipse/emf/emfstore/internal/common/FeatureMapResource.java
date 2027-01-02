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
package org.eclipse.emf.emfstore.internal.common;

import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.FeatureMap;
import org.eclipse.emf.ecore.xmi.XMLHelper;
import org.eclipse.emf.ecore.xmi.XMLSave;
import org.eclipse.emf.ecore.xmi.impl.XMIHelperImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.ecore.xmi.impl.XMISaveImpl;
import org.eclipse.emf.ecore.xml.type.XMLTypePackage;

/**
 * An XMI resource that keeps all entries of feature maps, and tells elements with the same keys apart.
 * <p>
 * Without extended meta data, which would change how all models are written, EMF reads neither the text between the
 * elements of a feature map nor values of attributes from other classes. Such entries are written as elements named
 * after the feature map instead, with the feature's name before the value.
 */
public class FeatureMapResource extends XMIResourceImpl {

	private static final char SEPARATOR = '|';

	/**
	 * Constructor.
	 *
	 * @param uri the URI of the resource
	 */
	public FeatureMapResource(URI uri) {
		super(uri);
	}

	/**
	 * Makes a resource set create resources of this class, whatever their URI.
	 *
	 * @param resourceSet the resource set
	 */
	public static void register(ResourceSet resourceSet) {
		resourceSet.setResourceFactoryRegistry(new ResourceFactoryRegistry() {
			@Override
			public Resource createResource(URI uri) {
				return new FeatureMapResource(uri);
			}
		});
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * In a list whose reference has {@link EReference#getEKeys() keys}, EMF names an element by the values of its keys.
	 * If two elements have the same or none yet, both names lead to the first one, and whatever is stored for the
	 * second, such as its id in an operation, is lost. So elements are named by their position, as without keys. EMF
	 * reads both forms.
	 */
	@Override
	public String getURIFragment(EObject eObject) {
		final String fragment = super.getURIFragment(eObject);
		return fragment.startsWith("/") && fragment.indexOf('[') != -1 ? getPositions(eObject) : fragment; //$NON-NLS-1$
	}

	private String getPositions(EObject eObject) {
		final StringBuilder path = new StringBuilder();
		InternalEObject element = (InternalEObject) eObject;
		while (element.eDirectResource() != this) {
			final InternalEObject container = element.eInternalContainer();
			if (container == null) {
				return super.getURIFragment(eObject);
			}
			final EStructuralFeature feature = element.eContainingFeature();
			if (feature instanceof EReference && feature.isMany() && !((EReference) feature).getEKeys().isEmpty()) {
				path.insert(0, "/@" + feature.getName() + "." + ((List<?>) container.eGet(feature, false)).indexOf(element)); //$NON-NLS-1$ //$NON-NLS-2$
			} else {
				path.insert(0, "/" + container.eURIFragmentSegment(feature, element)); //$NON-NLS-1$
			}
			element = container;
		}
		return "/" + getURIFragmentRootSegment(element) + path; //$NON-NLS-1$
	}

	@Override
	protected XMLHelper createXMLHelper() {
		return new XMIHelperImpl(this) {
			@Override
			public void setValue(EObject object, EStructuralFeature feature, Object value, int position) {
				if (!addEntry(object, feature, value)) {
					super.setValue(object, feature, value, position);
				}
			}
		};
	}

	@Override
	protected XMLSave createXMLSave() {
		return new Save(createXMLHelper());
	}

	/**
	 * Whether an entry has to be written by {@link #toText(EObject, FeatureMap.Entry)}.
	 *
	 * @param owner the element with the feature map
	 * @param entry the entry
	 * @return whether EMF could not read the entry again
	 */
	public static boolean isText(EObject owner, FeatureMap.Entry entry) {
		return entry.getEStructuralFeature() instanceof EAttribute && entry.getValue() != null
			&& owner.eClass().getFeatureID(entry.getEStructuralFeature()) == -1;
	}

	/**
	 * Writes an entry as text.
	 *
	 * @param owner the element with the feature map
	 * @param entry the entry
	 * @return the text, which {@link #addEntry(EObject, EStructuralFeature, Object)} reads
	 */
	public static String toText(EObject owner, FeatureMap.Entry entry) {
		return FeatureMaps.nameOf(owner.eClass(), entry.getEStructuralFeature()) + SEPARATOR
			+ ChecksumTimeZone.convert(entry.getValue(), EcoreUtil.convertToString(
				((EAttribute) entry.getEStructuralFeature()).getEAttributeType(), entry.getValue()));
	}

	/**
	 * Adds an entry that was written as text to its feature map.
	 *
	 * @param owner the element with the feature map
	 * @param feature the feature that was read
	 * @param value the value that was read
	 * @return {@code false} if this is not such an entry
	 */
	public static boolean addEntry(EObject owner, EStructuralFeature feature, Object value) {
		if (!(value instanceof String) || !FeatureMaps.isFeatureMap(feature)) {
			return false;
		}
		final String text = (String) value;
		final int separator = text.indexOf(SEPARATOR);
		final EStructuralFeature entryFeature = separator == -1 ? null
			: FeatureMaps.featureOf(owner.eClass(), text.substring(0, separator));
		if (!(entryFeature instanceof EAttribute)) {
			throw new IllegalArgumentException("Unknown feature in an entry of " + feature.getName()); //$NON-NLS-1$
		}
		final String content = text.substring(separator + 1);
		final EAttribute attribute = (EAttribute) entryFeature;
		((FeatureMap) owner.eGet(feature)).add(attribute,
			SerializationFilter.isSerialized(attribute.getEAttributeType(), content)
				? SerializationFilter.createFromString(
					attribute.getEAttributeType().getEPackage().getEFactoryInstance(), attribute.getEAttributeType(),
					content)
				: EcoreUtil.createFromString(attribute.getEAttributeType(), content));
		return true;
	}

	/** Writes feature maps so that all entries can be read again. */
	public static class Save extends XMISaveImpl {

		/**
		 * Constructor.
		 *
		 * @param helper the helper
		 */
		public Save(XMLHelper helper) {
			super(helper);
		}

		@Override
		protected boolean saveElementFeatureMap(EObject owner, EStructuralFeature map) {
			if (toDOM || extendedMetaData != null) {
				return super.saveElementFeatureMap(owner, map);
			}
			final FeatureMap entries = (FeatureMap) helper.getValue(owner, map);
			for (final FeatureMap.Entry entry : entries) {
				final EStructuralFeature feature = entry.getEStructuralFeature();
				if (isText(owner, entry)) {
					doc.saveDataValueElement(helper.getQName(map), getDatatypeValue(toText(owner, entry),
						XMLTypePackage.Literals.XML_TYPE_DOCUMENT_ROOT__CDATA, false));
				} else if (entry.getValue() == null) {
					saveNil(owner, feature);
				} else if (!(feature instanceof EReference)) {
					saveElement(owner, entry.getValue(), feature);
				} else if (((EReference) feature).isContainment()) {
					saveElement((InternalEObject) entry.getValue(), feature);
				} else {
					saveHref((EObject) entry.getValue(), feature);
				}
			}
			return !entries.isEmpty();
		}
	}
}
