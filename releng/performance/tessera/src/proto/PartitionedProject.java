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

import com.humanfactor.emf.partitioning.core.*;
import java.util.*;
import java.util.function.Function;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.*;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.xmi.*;
import org.eclipse.emf.ecore.xmi.impl.*;
import org.eclipse.emf.emfstore.internal.common.model.*;
import org.eclipse.emf.emfstore.internal.common.model.impl.ProjectImpl;

/** An EMFStore project whose elements are looked up in Tessera's parts, so that EMFStore's operations apply to it unchanged. */
final class PartitionedProject extends ProjectImpl {
	/** Elements that belong to the project but have no parent at the moment. Keeps their ids when they move on. */
	static final class Staging extends XMIResourceImpl { @Override protected boolean useUUIDs() { return true; } }

	final DefaultPartitionManager manager; final com.humanfactor.emf.partitioning.uri.DefaultPartitionUriResolver uris; final Ids index; final Staging staging = new Staging();
	private final Map<EObject, String> allocated = new IdentityHashMap<>();

	PartitionedProject(DefaultPartitionManager manager, URI base, Ids index) { this.manager = manager; this.uris = new com.humanfactor.emf.partitioning.uri.DefaultPartitionUriResolver(base); this.index = index; }

	static String idOf(EObject o) {
		if (o.eIsProxy()) { return ((InternalEObject) o).eProxyURI().fragment(); }
		final Resource r = o.eResource(); return r == null ? null : ((XMLResource) r).getID(o);
	}
	@Override public EObject getModelElement(ModelElementId id) {
		if (id == null) { return null; }
		final EObject waiting = staging.getEObject(id.getId());
		if (waiting != null) { return waiting; }
		final String part = index.partOf(id.getId());
		return part == null ? null : manager.resolve(uris.proxyUri(part, id.getId()));
	}
	@Override public boolean contains(ModelElementId id) { return getModelElement(id) != null; }
	@Override public ModelElementId getModelElementId(EObject o) {
		final String id = idOf(o); if (id == null) { return null; }
		final ModelElementId r = org.eclipse.emf.emfstore.internal.common.model.ModelFactory.eINSTANCE.createModelElementId(); r.setId(id); return r;
	}
	@Override public ModelElementId getDeletedModelElementId(EObject o) { return getModelElementId(o); }
	@Override public EObject getDeletedModelElement(ModelElementId id) { return null; }
	@Override public void allocateModelElementIds(Map<EObject, ModelElementId> ids) { ids.forEach((o, id) -> allocated.put(o, id.getId())); }
	@Override public void clearAllocatedCaches(Set<ModelElementId> ids) { }
	@Override public void addModelElement(EObject o) {
		staging.getContents().add(o);
		final String own = allocated.remove(o); if (own != null) { staging.setID(o, own); }
		for (final Iterator<EObject> i = o.eAllContents(); i.hasNext();) { final EObject c = i.next(); final String id = allocated.remove(c); if (id != null) { staging.setID(c, id); } }
	}
	/** After the operations: what is left over was deleted. */
	void finish() {
		for (final EObject o : staging.getContents()) {
			index.set(idOf(o), null); o.eAllContents().forEachRemaining(c -> index.set(idOf(c), null));
		}
		staging.getContents().clear(); allocated.clear();
	}
}
