/*******************************************************************************
 * Copyright (c) 2011-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Edgar Mueller - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.common;

import java.util.Locale;

import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EFactory;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.xmi.impl.XMIHelperImpl;

/**
 * Specialized XML Helper that formats float and doubles across
 * different JVM versions alike.
 *
 *
 * @author emueller
 *
 */
public class EMFStoreResourceHelper extends XMIHelperImpl {

	// whether a reference within the resource is written as its fragment alone; null until the first one
	private Boolean isLocalReferenceFragment;

	/**
	 * Constructor.
	 *
	 * @param resource
	 *            the EMFStore resource for which to create the helper
	 */
	public EMFStoreResourceHelper(EMFStoreResource resource) {
		super(resource);
	}

	@Override
	public String convertToString(EFactory factory, EDataType dataType, Object value) {
		final Class<?> instanceClass = dataType.getInstanceClass();
		if (instanceClass == float.class
			|| instanceClass == Float.class) {
			return format((Float) value);
		} else if (instanceClass == double.class
			|| instanceClass == Double.class) {
			return format((Double) value);
		}

		return ChecksumTimeZone.convert(value, super.convertToString(factory, dataType, value));
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * A value in Java-serialization form is decoded through {@link SerializationFilter}, so loading data that
	 * came from another client or the server cannot create arbitrary classes.
	 */
	@Override
	protected Object createFromString(EFactory eFactory, EDataType eDataType, String value) {
		if (SerializationFilter.isSerialized(eDataType, value)) {
			return SerializationFilter.createFromString(eFactory, eDataType, value);
		}
		return super.createFromString(eFactory, eDataType, value);
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * For a reference within the resource, EMF builds the target's full URI, which it keeps in a global pool, and
	 * then makes it relative to the resource, which leaves the fragment. That was 40% of the time to save a project,
	 * so the fragment is written directly, once the first reference has shown that EMF gives the same.
	 */
	@Override
	public String getHREF(EObject obj) {
		if (uriHandler != null || roots != null || Boolean.FALSE.equals(isLocalReferenceFragment) || resource == null
			|| ((InternalEObject) obj).eIsProxy() || obj.eResource() != resource) {
			return super.getHREF(obj);
		}
		final String reference = "#" + getURIFragment(resource, obj); //$NON-NLS-1$
		if (isLocalReferenceFragment == null) {
			final String expected = super.getHREF(obj);
			isLocalReferenceFragment = Boolean.valueOf(reference.equals(expected));
			return expected;
		}
		return reference;
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Reads what {@link FeatureMapResource} writes for text in a feature map.
	 */
	@Override
	public void setValue(EObject object, EStructuralFeature feature, Object value, int position) {
		if (!FeatureMapResource.addEntry(object, feature, value)) {
			super.setValue(object, feature, value, position);
		}
	}

	private String format(Float value) {
		return String.format(Locale.US, "%f", value.floatValue()); //$NON-NLS-1$
	}

	private String format(Double value) {
		return String.format(Locale.US, "%f", value.doubleValue()); //$NON-NLS-1$
	}
}
