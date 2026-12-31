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

import java.util.*;
import org.eclipse.emf.common.util.*;
import org.eclipse.emf.ecore.*;
import org.eclipse.emf.ecore.util.*;

/** A dynamic metamodel with links, two-way links, nested elements and a feature map; ids and content follow from numbers. */
final class Model {
	static final EPackage PKG = EcoreFactory.eINSTANCE.createEPackage();
	static final EClass STORE = cls("Store"), DOC = cls("Doc"), ITEM = cls("Item");
	static final EReference CONTENTS = ref(STORE, "contents", DOC, -1, true);
	static final EReference ITEMS = ref(DOC, "items", ITEM, -1, true);
	static final EReference CHILDREN = ref(ITEM, "children", ITEM, -1, true);
	static final EReference LINKS = ref(ITEM, "links", ITEM, -1, false);
	static final EReference PARTNER = ref(ITEM, "partner", ITEM, 1, false);
	static final EReference PARTNER_OF = ref(ITEM, "partnerOf", ITEM, -1, false);
	static final EAttribute DOC_NAME = attr(DOC, "name", EcorePackage.Literals.ESTRING, 1);
	static final EAttribute NAME = attr(ITEM, "name", EcorePackage.Literals.ESTRING, 1);
	static final EAttribute TEXT = attr(ITEM, "text", EcorePackage.Literals.ESTRING, 1);
	static final EAttribute NUMBER = attr(ITEM, "number", EcorePackage.Literals.EINT, 1);
	static final EAttribute PARTS = attr(ITEM, "parts", EcorePackage.Literals.EFEATURE_MAP_ENTRY, -1);
	static final EAttribute PARA = attr(ITEM, "para", EcorePackage.Literals.ESTRING, -1);
	static final EReference NOTE = ref(ITEM, "note", ITEM, -1, true);
	static final EReference SEE = ref(ITEM, "see", ITEM, -1, false);
	static {
		PKG.setName("scale"); PKG.setNsPrefix("scale"); PKG.setNsURI("http://proto/scale");
		PARTNER.setEOpposite(PARTNER_OF); PARTNER_OF.setEOpposite(PARTNER);
		final ExtendedMetaData meta = ExtendedMetaData.INSTANCE;
		meta.setFeatureKind(PARTS, ExtendedMetaData.GROUP_FEATURE); meta.setName(PARTS, "parts:0");
		for (final EStructuralFeature f : List.of(PARA, NOTE, SEE)) {
			meta.setFeatureKind(f, ExtendedMetaData.ELEMENT_FEATURE); meta.setGroup(f, PARTS);
			f.setVolatile(true); f.setTransient(true); f.setDerived(true);
		}
		EPackage.Registry.INSTANCE.put(PKG.getNsURI(), PKG);
	}

	static final int CHILDREN_PER_ITEM = 9;
	final int docs, items;

	Model(int docs, int items) { this.docs = docs; this.items = items; }

	private static EClass cls(String n) {
		final EClass c = EcoreFactory.eINSTANCE.createEClass(); c.setName(n); PKG.getEClassifiers().add(c); return c;
	}
	private static EReference ref(EClass o, String n, EClass t, int upper, boolean containment) {
		final EReference r = EcoreFactory.eINSTANCE.createEReference();
		r.setName(n); r.setEType(t); r.setUpperBound(upper); r.setContainment(containment);
		o.getEStructuralFeatures().add(r); return r;
	}
	private static EAttribute attr(EClass o, String n, EDataType t, int upper) {
		final EAttribute a = EcoreFactory.eINSTANCE.createEAttribute();
		a.setName(n); a.setEType(t); a.setUpperBound(upper); if (upper == -1) { a.setUnique(false); }
		o.getEStructuralFeatures().add(a); return a;
	}

	static long mix(long z) {
		z += 0x9E3779B97F4A7C15L; z = (z ^ z >>> 30) * 0xBF58476D1CE4E5B9L; z = (z ^ z >>> 27) * 0x94D049BB133111EBL;
		return z ^ z >>> 31;
	}
	/** An id of the same form as EMF's: an underscore and 22 characters for 128 bits. */
	static String id(int doc, int item) {
		final long k = (long) doc << 32 | item & 0xffffffffL;
		return Ids.text(mix(k), mix(k + 0x1234567));
	}

	EObject doc(int d, Map<EObject, String> ids) {
		final EObject doc = EcoreUtil.create(DOC);
		doc.eSet(DOC_NAME, "Document " + d); ids.put(doc, id(d, -1));
		EObject top = null;
		for (int i = 0; i < items; i++) {
			final EObject it = item(d, i);
			ids.put(it, id(d, i));
			if (i % (CHILDREN_PER_ITEM + 1) == 0) { top = it; list(doc, ITEMS).add(it); } else { list(top, CHILDREN).add(it); }
			if (i % 20 == 5) {
				final FeatureMap map = (FeatureMap) it.eGet(PARTS);
				map.add(PARA, "Paragraph one of " + i);
				final EObject note = item(d, 500000 + i); ids.put(note, id(d, 500000 + i));
				map.add(NOTE, note);
				map.add(PARA, "Paragraph two of " + i);
			}
		}
		return doc;
	}
	static EObject item(int d, int i) {
		final EObject it = EcoreUtil.create(ITEM);
		final long r = mix((long) d * 1000003 + i);
		it.eSet(NAME, "Item " + d + "/" + i); it.eSet(NUMBER, (int) (r >>> 40));
		it.eSet(TEXT, "A description of ordinary length, as people write it, with the number " + Long.toHexString(r));
		return it;
	}
	/** Links: some within the document, some to another one, some two-way. */
	void link(java.util.function.BiFunction<Integer, Integer, EObject> element) {
		for (int d = 0; d < docs; d++) {
			for (int i = 0; i < items; i++) {
				final long r = mix((long) d * 7919 + i * 31L);
				final int other = (int) Long.remainderUnsigned(r >>> 8, docs), at = (int) Long.remainderUnsigned(r >>> 20, items);
				final EObject it = element.apply(d, i);
				if (i % 4 == 0) { list(it, LINKS).add(element.apply(d, at)); }
				if (i % 10 == 3) { list(it, LINKS).add(element.apply(other, at)); }
				if (i % 25 == 7) { it.eSet(PARTNER, element.apply(other, at)); }
				if (Boolean.getBoolean("see") && i % 20 == 5) { ((FeatureMap) it.eGet(PARTS)).add(SEE, element.apply(other, at)); }
			}
		}
	}
	@SuppressWarnings("unchecked")
	static EList<EObject> list(EObject o, EStructuralFeature f) { return (EList<EObject>) o.eGet(f); }
}
