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
package proto;

import java.util.function.Function;
import org.eclipse.emf.ecore.*;
import org.eclipse.emf.ecore.util.*;
import org.eclipse.emf.ecore.util.FeatureMapUtil;

/** A checksum of one part that needs no other part: ids of linked elements count, not their content. */
final class PartChecksum {
	static long of(EObject root, Function<EObject, String> id) { return element(root, id, 17); }

	private static long element(EObject o, Function<EObject, String> id, long h) {
		h = add(add(h, id.apply(o)), o.eClass().getName());
		for (final EStructuralFeature f : o.eClass().getEAllStructuralFeatures()) {
			if (f.isDerived() || !o.eIsSet(f)) { continue; }
			h = add(h, f.getName());
			if (FeatureMapUtil.isFeatureMap(f)) {
				final FeatureMap map = (FeatureMap) o.eGet(f);
				for (int i = 0; i < map.size(); i++) {
					final FeatureMap.Entry v = (FeatureMap.Entry) ((InternalEList<?>) map).basicGet(i);
					final EStructuralFeature g = v.getEStructuralFeature();
					h = add(h, g.getName());
					h = value(g, v.getValue(), id, h);
				}
			} else if (f.isMany()) {
				if (f instanceof EReference) {
					final InternalEList<?> l = (InternalEList<?>) o.eGet(f);
					for (int i = 0; i < l.size(); i++) { h = value(f, l.basicGet(i), id, h); }
				} else { h = add(h, String.valueOf(o.eGet(f))); }
			} else { h = value(f, o.eGet(f, false), id, h); }
		}
		return h * 31 + 7;
	}
	private static long value(EStructuralFeature f, Object v, Function<EObject, String> id, long h) {
		if (f instanceof EReference) {
			return ((EReference) f).isContainment() ? element((EObject) v, id, h) : add(h, id.apply((EObject) v));
		}
		return add(h, String.valueOf(v));
	}
	private static long add(long h, String s) { for (int i = 0; i < s.length(); i++) { h = h * 1099511628211L + s.charAt(i); } return h * 31 + 1; }
}
