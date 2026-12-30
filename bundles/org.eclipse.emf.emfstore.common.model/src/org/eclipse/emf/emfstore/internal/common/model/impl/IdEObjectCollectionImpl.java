/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Maximilian Koegel, Edgar Mueller - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.common.model.impl;

import java.io.IOException;
import java.text.MessageFormat;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature.Setting;
import org.eclipse.emf.ecore.impl.EObjectImpl;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil.Copier;
import org.eclipse.emf.ecore.util.EcoreUtil.UsageCrossReferencer;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionElement;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPoint;
import org.eclipse.emf.emfstore.common.model.ESModelElementIdGenerator;
import org.eclipse.emf.emfstore.internal.common.ESDisposable;
import org.eclipse.emf.emfstore.internal.common.FeatureMaps;
import org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection;
import org.eclipse.emf.emfstore.internal.common.model.ModelElementId;
import org.eclipse.emf.emfstore.internal.common.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;

/**
 * Implementation of an ID based storage mechanism for {@link EObject}s.
 *
 * @author emueller
 * @author mkoegel
 */
public abstract class IdEObjectCollectionImpl extends EObjectImpl implements IdEObjectCollection, ESDisposable {

	/**
	 * The extension point id to configure the {@link ESModelElementIdGenerator}.
	 */
	public static final String MODELELEMENTID_GENERATOR_EXTENSIONPOINT = "org.eclipse.emf.emfstore.common.model.modelelementIdGenerator"; //$NON-NLS-1$

	/**
	 * The extension point id to configure the {@link ESModelElementIdGenerator}.
	 */
	public static final String MATERIALIZED_MODELELEMENTID_GENERATOR_EXTENSIONPOINT = "org.eclipse.emf.emfstore.common.model.materializedModelElementIdGenerator"; //$NON-NLS-1$

	/**
	 * The attribute identifying the class of the {@link ESModelElementIdGenerator} extension point.
	 */
	public static final String MODELELEMENTID_GENERATOR_CLASS_ATTRIBUTE = "class"; //$NON-NLS-1$

	// Caches
	// Each element holds its own id (ModelElementIdAdapter). The cache only maps ids to the elements in the
	// collection. For a moment two elements may hold the same id, as when an undo has put a copy in an element's
	// place and the original is put back before the copy is removed: the map finds the latest, and the others are
	// kept here so that they still count as in the collection.
	private boolean linksToOtherResourcesAllowed;
	private final Map<EObject, String> shadowedEObjects = new LinkedHashMap<EObject, String>();
	private final Set<EObject> eObjectsView = new AbstractSet<EObject>() {
		@Override
		public Iterator<EObject> iterator() {
			final Iterator<EObject> mapped = idToEObjectMap.values().iterator();
			final Iterator<EObject> shadowed = shadowedEObjects.keySet().iterator();
			return new Iterator<EObject>() {
				private Iterator<EObject> current = mapped;

				public boolean hasNext() {
					if (current == mapped && !mapped.hasNext()) {
						current = shadowed;
					}
					return current.hasNext();
				}

				public EObject next() {
					hasNext();
					return current.next();
				}

				public void remove() {
					throw new UnsupportedOperationException();
				}
			};
		}

		@Override
		public int size() {
			return idToEObjectMap.size() + shadowedEObjects.size();
		}

		@Override
		public boolean contains(Object object) {
			return object instanceof EObject && getCachedId((EObject) object) != null;
		}
	};
	private Map<String, EObject> idToEObjectMap;

	// Elements that are not in the collection but whose ids are held for them: ids allocated for elements an
	// operation is about to add, and the ids of elements removed during the current command, in case the command
	// restores them. Each element also holds its id itself; this map only says which ids are held, and finds the
	// element by its id. An element removed in an earlier command keeps the id it holds, so that an undo or redo
	// that puts it back can give it the same id again.
	private final Map<String, EObject> allocatedIdToEObjectMap;
	// which marks on elements are current: ending a command releases every held id at once by moving it on
	private long holdGeneration;

	// how deep this thread is in undoing or redoing commands
	private static final ThreadLocal<int[]> RESTORING = new ThreadLocal<int[]>() {
		@Override
		protected int[] initialValue() {
			return new int[1];
		}
	};

	private boolean cachesInitialized;

	// moves on with every change to the contents or their ids, see getModificationCount
	private volatile long modificationCount;

	/**
	 * A {@link ESModelElementIdGenerator} for other plugins to register a special ID generation.
	 */
	private ESModelElementIdGenerator<ModelElementId> modelElementIdGenerator;

	/**
	 * Constructor.
	 */
	public IdEObjectCollectionImpl() {
		idToEObjectMap = new LinkedHashMap<String, EObject>();

		allocatedIdToEObjectMap = new LinkedHashMap<String, EObject>();

		initModelElementIdGenerator();
	}

	@SuppressWarnings("unchecked")
	private void initModelElementIdGenerator() {
		final ESExtensionElement element = new ESExtensionPoint(MODELELEMENTID_GENERATOR_EXTENSIONPOINT)
			.getElementWithHighestPriority();

		if (element != null) {
			modelElementIdGenerator = element.getClass(
				MODELELEMENTID_GENERATOR_CLASS_ATTRIBUTE,
				ESModelElementIdGenerator.class);
		}
	}

	/**
	 * Constructor. Adds the contents of the given {@link XMIResource} as model
	 * elements to the collection. If the {@link XMIResource} also has XMI IDs
	 * assigned to the {@link EObject}s it contains, they will be used for
	 * creating the {@link ModelElementId}s within the project, if not, the {@link ModelElementId}s will get created on
	 * the fly.
	 *
	 * @param xmiResource
	 *            a {@link XMIResource}
	 * @throws IOException
	 *             if the given {@link XMIResource} could not be loaded
	 */
	public IdEObjectCollectionImpl(XMIResource xmiResource) throws IOException {
		this();
		boolean resourceHasIds = false;
		try {
			if (!xmiResource.isLoaded()) {
				ModelUtil.loadResource(xmiResource, ModelUtil.getResourceLogger());
			}
		} catch (final IOException e) {
			ModelUtil.logException(
				String.format(Messages.IdEObjectCollectionImpl_XMIResourceNotLoaded, xmiResource.getURI()), e);
			throw e;
		}
		final TreeIterator<EObject> it = xmiResource.getAllContents();
		while (it.hasNext()) {
			final EObject eObject = it.next();

			final String id = xmiResource.getID(eObject);
			final ModelElementId eObjectId = getNewModelElementID(eObject);

			if (id != null) {
				eObjectId.setId(id);
				resourceHasIds = true;
			} else {
				xmiResource.setID(eObject, eObjectId.getId());
			}

			putIntoCaches(eObject, eObjectId.getId());
		}

		if (resourceHasIds) {
			cachesInitialized = true;
		}

		final EList<EObject> contents = xmiResource.getContents();
		setModelElements(contents);

		if (!resourceHasIds) {
			// save, in order to write IDs back into resource
			ModelUtil.saveResource(xmiResource, ModelUtil.getResourceLogger());
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#getModelElements()
	 */
	public abstract EList<EObject> getModelElements();

	/**
	 * Sets the model elements of this collection.
	 *
	 * @param modelElements
	 *            the new list of model elements the collection should hold
	 */
	protected abstract void setModelElements(EList<EObject> modelElements);

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#addModelElement(org.eclipse.emf.ecore.EObject)
	 */
	public void addModelElement(EObject eObject) {
		getModelElements().add(eObject);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#contains(org.eclipse.emf.ecore.EObject)
	 */
	public boolean contains(EObject modelElement) {
		return getEObjectsCache().contains(modelElement);
	}

	/**
	 * Whether an element of another resource stays there when an element of this collection links to it.
	 *
	 * @return {@code false}, the default, if its containment tree is moved into the collection
	 */
	public boolean isLinksToOtherResourcesAllowed() {
		return linksToOtherResourcesAllowed;
	}

	/**
	 * Sets whether an element of another resource stays there when an element of this collection links to it.
	 *
	 * @param allowed {@code false} to move its containment tree into the collection
	 */
	public void setLinksToOtherResourcesAllowed(boolean allowed) {
		linksToOtherResourcesAllowed = allowed;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#contains(org.eclipse.emf.emfstore.internal.common.model.ModelElementId)
	 */
	public boolean contains(ModelElementId id) {
		if (!isCacheInitialized()) {
			initMapping();
		}
		return getIdToEObjectCache().containsKey(id);
	}

	/**
	 * Returns the ID of a deleted model element.
	 * <b>NOTE</b>: If commands are used, IDs of deleted model elements are only available during command execution.
	 * If commands aren't used IDs of deleted model elements remain as long available until either a share,
	 * a commit or an update happens.
	 *
	 * @param deletedModelElement
	 *            the model element that has been deleted
	 * @return the ID of the deleted model element or {@code null} if no such ID exists
	 */
	public ModelElementId getDeletedModelElementId(EObject deletedModelElement) {

		final String id = getHeldIdOfRemoved(deletedModelElement);

		if (id != null) {
			final ModelElementId modelElementId = ModelFactory.eINSTANCE.createModelElementId();
			modelElementId.setId(id);
			return modelElementId;
		}

		return ModelUtil.getSingletonModelElementId(deletedModelElement);
	}

	/**
	 * Returns the deleted model element by means of an ID.
	 * <b>NOTE</b>: If commands are used, deleted model elements are only available during command execution.
	 * If commands aren't used IDs of deleted model elements remain as long available until either a share,
	 * a commit or an update happens.
	 *
	 * @param deletedModelElementId
	 *            the ID of an already deleted model element
	 * @return the deleted model element or {@code null} if no such element exists
	 */
	public EObject getDeletedModelElement(ModelElementId deletedModelElementId) {

		if (deletedModelElementId == null) {
			return null;
		}

		// A removed element is not returned. The lookup here used to compare an id object with the held id strings
		// and so never matched; operations rely on that, since a reference set to a removed element would dangle.
		return ModelUtil.getSingleton(deletedModelElementId);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#getModelElementId(org.eclipse.emf.ecore.EObject)
	 */
	public ModelElementId getModelElementId(EObject eObject) {

		// EObject _is_ project -> assign magic ModelElementId
		if (this == eObject) {
			final ModelElementId modelElementId = getNewModelElementID(eObject);
			modelElementId.setId("001"); //$NON-NLS-1$
			return modelElementId;
		}

		if (!isCacheInitialized() && ModelElementIdAdapter.getId(eObject) != null) {
			// read from the resource before the cache was built
			final ModelElementId modelElementId = getNewModelElementID(eObject);
			modelElementId.setId(ModelElementIdAdapter.getId(eObject));
			return modelElementId;
		}

		if (!isCacheInitialized()) {

			// EObject contained in project, load ID from resource
			try {
				final Resource resource = eObject.eResource();

				// EM: is this a potential error case we have to consider?
				if (!(resource instanceof XMIResource)) {
					return null;
				}

				final XMIResource xmiResource = (XMIResource) resource;
				ModelUtil.loadResource(xmiResource, ModelUtil.getResourceLogger());
				final ModelElementId modelElementId = getNewModelElementID(eObject);
				final String id = xmiResource.getID(eObject);

				if (id != null) {
					// change generated ID if one has been found in the resource
					modelElementId.setId(id);
				} else {
					final EObject container = eObject.eContainer();
					final ModelElementId containerId = container == null || container == this ? null
						: getModelElementId(container);
					return getIdForUnsavedId(eObject, containerId == null ? null : containerId.getId());
				}

				ModelElementIdAdapter.setId(eObject, modelElementId.getId());
				return modelElementId;

			} catch (final IOException e) {
				throw new RuntimeException(Messages.IdEObjectCollectionImpl_CouldNotLoadElementResource + eObject);
			}
		}

		// the element holds its own id; the cache only says whether it is in this collection
		final String id = getCachedId(eObject);
		final ModelElementId modelElementId = getNewModelElementID(eObject);
		modelElementId.setId(id);

		return id != null ? modelElementId : ModelUtil.getSingletonModelElementId(eObject);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#getModelElement(org.eclipse.emf.emfstore.internal.common.model.ModelElementId)
	 */
	public EObject getModelElement(ModelElementId modelElementId) {

		if (modelElementId == null) {
			return null;
		}

		if (!isCacheInitialized()) {
			initMapping();
		}

		final EObject eObject = getIdToEObjectCache().get(modelElementId.getId());
		if (eObject != null) {
			ModelElementIdAdapter.verify(eObject, modelElementId.getId());
		}

		return eObject != null ? eObject : ModelUtil.getSingleton(modelElementId);
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#deleteModelElement(org.eclipse.emf.ecore.EObject)
	 */
	public void deleteModelElement(final EObject modelElement) {
		if (!this.contains(modelElement)) {
			throw new IllegalArgumentException(Messages.IdEObjectCollectionImpl_ElementNotContainedInProject);
		}

		// remove cross references
		ModelUtil.deleteOutgoingCrossReferences(this, modelElement);
		final Collection<Setting> crossReferences = UsageCrossReferencer.find(modelElement, this);
		ModelUtil.deleteIncomingCrossReferencesToElement(modelElement, crossReferences, new LinkedHashSet<EObject>());

		// remove containment
		final EObject containerModelElement = ModelUtil.getContainerModelElement(modelElement);
		if (containerModelElement == null) {
			// removeModelElementAndChildrenFromCache(modelElement);
			// getEobjectsIdMap().remove(modelElement);
			getModelElements().remove(modelElement);
		} else {
			final EReference containmentFeature = modelElement.eContainmentFeature();
			if (containmentFeature.isMany()) {
				final EList<?> containmentList = (EList<?>) containerModelElement.eGet(containmentFeature);
				containmentList.remove(modelElement);
			} else {
				containerModelElement.eSet(containmentFeature, null);
			}

			removeModelElementAndChildrenFromResource(modelElement);
		}
	}

	/**
	 * Removes the the given {@link EObject} and all its contained children from
	 * their respective {@link XMIResource}s.
	 *
	 * @param eObject
	 *            the {@link EObject} to remove
	 */
	public void removeModelElementAndChildrenFromResource(EObject eObject) {
		final Set<EObject> children = ModelUtil.getAllContainedModelElements(eObject, false);
		for (final EObject child : children) {
			removeModelElementFromResource(child);
		}
		removeModelElementFromResource(eObject);

	}

	/**
	 * Removes the the given {@link EObject} from its {@link XMIResource}.
	 *
	 * @param xmiResource
	 *            the {@link EObject}'s resource
	 * @param eObject
	 *            the {@link EObject} to remove
	 */
	private void removeModelElementFromResource(EObject eObject) {

		if (!(eObject.eResource() instanceof XMIResource)) {
			return;
		}

		final XMIResource xmiResource = (XMIResource) eObject.eResource();

		if (xmiResource.getURI() == null) {
			return;
		}

		xmiResource.setID(eObject, null);

		try {
			ModelUtil.saveResource(xmiResource, ModelUtil.getResourceLogger());
		} catch (final IOException e) {
			throw new RuntimeException(
				MessageFormat.format(
					Messages.IdEObjectCollectionImpl_ResourceCouldNotBeSaved,
					eObject,
					e.getMessage()));
		}
	}

	/**
	 * Returns the {@link ModelElementId} for the given model element. If no
	 * such ID exists, a new one will be created.
	 *
	 * @param modelElement
	 *            a model element to fetch a {@link ModelElementId} for
	 * @return the {@link ModelElementId} for the given model element
	 */
	private ModelElementId getIdForModelElement(EObject modelElement) {

		final Resource resource = modelElement.eResource();

		if (resource != null && resource instanceof XMIResource) {
			// resource available, read ID
			final XMIResource xmiResource = (XMIResource) resource;
			try {
				ModelUtil.loadResource(xmiResource, ModelUtil.getResourceLogger());
			} catch (final IOException e) {
				throw new RuntimeException(
					MessageFormat.format(Messages.IdEObjectCollectionImpl_ResoruceCouldNotBeLoaded,
						modelElement));
			}
			final String id = xmiResource.getID(modelElement);
			if (id != null) {
				final ModelElementId objId = getNewModelElementID(modelElement);
				objId.setId(id);
				return objId;
			}
			final EObject container = modelElement.eContainer();
			return getIdForUnsavedId(modelElement,
				container == null || container == this ? null : ModelElementIdAdapter.getId(container));
		}

		// create new ID
		return getNewModelElementID(modelElement);
	}

	private ModelElementId getIdForUnsavedId(EObject modelElement, String containerId) {
		final ModelElementId modelElementId = getNewModelElementID(modelElement);
		if (containerId != null && modelElementIdGenerator == null) {
			final String id = ModelUtil.deriveUnsavedId(modelElement, containerId);
			final EObject holder = idToEObjectMap.get(id);
			if (holder == null || holder == modelElement) {
				modelElementId.setId(id);
			}
		}
		ModelElementIdAdapter.setId(modelElement, modelElementId.getId());
		return modelElementId;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#getAllModelElements()
	 */
	public Set<EObject> getAllModelElements() {
		if (!isCacheInitialized()) {
			initMapping();
		}

		return Collections.unmodifiableSet(eObjectsView);
	}

	/**
	 * Gets all model elements by class.
	 *
	 * @param modelElementClass the EClass
	 * @param list the list of model elements
	 * @return the model elements matching the class
	 *
	 * @param <T> type
	 */
	public <T extends EObject> EList<T> getAllModelElementsByClass(EClass modelElementClass, EList<T> list) {
		return getAllModelElementsByClass(modelElementClass, list, true);
	}

	/**
	 * Gets all model elements by class.
	 *
	 * @param modelElementClass the EClass
	 * @param list the list of model elements
	 * @return the model elements matching the class
	 *
	 * @param <T> type
	 */
	// cast below is guarded by sanity check
	@SuppressWarnings("unchecked")
	public <T extends EObject> EList<T> getModelElementsByClass(EClass modelElementClass, EList<T> list) {

		for (final EObject modelElement : getModelElements()) {
			if (modelElementClass.isInstance(modelElement)) {
				list.add((T) modelElement);
			}
		}
		return list;
	}

	/**
	 * Gets all model elements by class.
	 *
	 * @param modelElementClass the EClass
	 * @param list the list of model elements
	 * @param subclasses whether to use subclasses
	 * @return the model elements matching the class
	 *
	 * @param <T> type
	 */
	// two casts below are guarded by initial sanity check and if statement
	@SuppressWarnings("unchecked")
	public <T extends EObject> EList<T> getAllModelElementsByClass(EClass modelElementClass, EList<T> list,
		Boolean subclasses) {

		if (subclasses) {
			for (final EObject modelElement : getAllModelElements()) {
				if (modelElementClass.isInstance(modelElement)) {
					list.add((T) modelElement);
				}
			}
		} else {
			for (final EObject modelElement : getAllModelElements()) {
				if (modelElement.eClass() == modelElementClass) {
					list.add((T) modelElement);
				}
			}
		}

		return list;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#getAllModelElementsByClass(java.lang.Class)
	 */
	public <T extends EObject> Set<T> getAllModelElementsByClass(Class<T> modelElementClass) {
		return getAllModelElementsByClass(modelElementClass, true);
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESObjectContainer#getAllModelElementsByClass(java.lang.Class,
	 *      java.lang.Boolean)
	 */
	@SuppressWarnings("unchecked")
	public <T extends EObject> Set<T> getAllModelElementsByClass(Class<T> modelElementClass,
		Boolean includeSubclasses) {
		final LinkedHashSet<T> result = new LinkedHashSet<T>();
		if (includeSubclasses) {
			for (final EObject modelElement : getAllModelElements()) {
				if (modelElementClass.isInstance(modelElement)) {
					result.add((T) modelElement);
				}
			}
		} else {
			for (final EObject modelElement : getAllModelElements()) {
				if (modelElement.getClass() == modelElementClass) {
					result.add((T) modelElement);
				}
			}
		}
		return result;
	}

	/**
	 * Whether the cache has been initialized.
	 *
	 * @return true, if the cache is initialized, false otherwise
	 */
	protected boolean isCacheInitialized() {
		return cachesInitialized;
	}

	/**
	 * Returns the cache that maps {@link ModelElementId} to model elements.
	 *
	 * @return a map containing mappings from {@link ModelElementId}s to model
	 *         element
	 */
	protected Map<String, EObject> getIdToEObjectCache() {
		if (!isCacheInitialized()) {
			initMapping();
		}

		return idToEObjectMap;
	}

	/**
	 * Returns the model element cache.
	 *
	 * @return a set containing all model elements
	 */
	protected Set<EObject> getEObjectsCache() {
		if (!isCacheInitialized()) {
			initMapping();
		}

		return eObjectsView;
	}

	/**
	 * Returns whether the id cache is there and no two elements in it have the same id.
	 *
	 * @return whether each id in the cache belongs to one element
	 */
	public boolean hasUniqueCachedIds() {
		return isCacheInitialized() && shadowedEObjects.isEmpty();
	}

	/**
	 * Returns the id of an element in the collection: the id it holds, if the cache has the element under it.
	 *
	 * @param element an element
	 * @return its id, or {@code null} if the element is not in the cache
	 */
	public String getCachedId(EObject element) {
		final String id = ModelElementIdAdapter.getId(element);
		if (id == null) {
			return null;
		}
		if (idToEObjectMap.get(id) == element) {
			return id;
		}
		return id.equals(shadowedEObjects.get(element)) ? id : null;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#initMapping()
	 */
	public void initMapping() {

		if (isCacheInitialized()) {
			return;
		}

		for (final EObject modelElement : getModelElements()) {
			putModelElementIntoCache(modelElement);
		}

		cachesInitialized = true;
		shareIdsWith(eResource());
	}

	/**
	 * Makes a resource that contains this collection use the collection's ids, which it needs for saving, instead of
	 * maps of its own.
	 *
	 * @param resource the resource, may be {@code null}
	 * @return whether the resource uses the ids; if not, they have to be set on it one by one
	 */
	public boolean shareIdsWith(Resource resource) {
		return resource != null && resource == eResource() && isCacheInitialized()
			&& SharedResourceIds.share(resource, this);
	}

	/**
	 * Puts the given model element into the collections' caches.
	 *
	 * @param modelElement
	 *            the model element which should be added to the caches
	 */
	protected void putModelElementIntoCache(EObject modelElement) {

		// put model element into cache
		final ModelElementId modelElementId = getIdForModelElement(modelElement);
		putIntoCaches(modelElement, modelElementId.getId());

		// put children of model element into cache
		final TreeIterator<EObject> it = modelElement.eAllContents();

		while (it.hasNext()) {
			final EObject obj = it.next();
			final ModelElementId id = getIdForModelElement(obj);
			putIntoCaches(obj, id.getId());
		}
	}

	/**
	 * Adds a model element and all its children to the caches.
	 *
	 * @param modelElement
	 *            the model element, that should get added to the caches
	 */
	protected void addModelElementAndChildrenToCache(EObject modelElement) {

		final HashSet<String> removableIds = new LinkedHashSet<String>();

		final Set<EObject> containedModelElements = ModelUtil.getAllContainedModelElements(modelElement, false);
		containedModelElements.add(modelElement);

		for (final EObject child : containedModelElements) {

			// first check whether ID should be reassigned
			String childId = getHeldIdOfRemoved(child);

			if (childId != null) {
				removableIds.add(childId);
			} else {
				// an undo or redo gives an element it puts back the id the element still holds
				childId = RESTORING.get()[0] > 0 ? ModelElementIdAdapter.getId(child) : null;
				if (childId == null || isCacheInitialized() && idToEObjectMap.containsKey(childId)) {
					// if not, or if another element has the id now, create a new ID
					childId = getNewModelElementID(child).getId();
				}
			}

			if (isCacheInitialized()) {
				putIntoCaches(child, childId);
			}
		}

		// the ids are in use now
		for (final String id : removableIds) {
			release(allocatedIdToEObjectMap.remove(id));
		}
		for (final EObject child : containedModelElements) {
			ModelElementIdAdapter.release(child);
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#initMapping(java.util.Map, java.util.Map)
	 */
	public void initMapping(Map<EObject, String> eObjectToIdMap, Map<String, EObject> idToEObjectMap) {
		cachesInitialized = true;
		modified();
		this.idToEObjectMap = idToEObjectMap;
		shadowedEObjects.clear();
		for (final Map.Entry<EObject, String> entry : eObjectToIdMap.entrySet()) {
			ModelElementIdAdapter.setId(entry.getKey(), entry.getValue());
		}
		shareIdsWith(eResource());
	}

	/**
	 * Creates a mapping for the given model element and the given {@link ModelElementId} within the cache.
	 *
	 * @param modelElement
	 *            a model element
	 * @param modelElementId
	 *            a {@link ModelElementId}
	 */
	protected void putIntoCaches(EObject modelElement, String modelElementId) {
		// never overwrite existing IDs
		if (getCachedId(modelElement) == null) {
			final EObject previous = idToEObjectMap.put(modelElementId, modelElement);
			if (previous != null && previous != modelElement) {
				shadowedEObjects.put(previous, modelElementId);
			}
			ModelElementIdAdapter.setId(modelElement, modelElementId);
			modified();
		}
	}

	/**
	 * Notes that the contents of this collection or their ids changed.
	 */
	public void modified() {
		modificationCount++;
	}

	/**
	 * Returns a number that changes whenever the contents of this collection or their ids do, so that a caller can
	 * tell whether what it derived from them is still current. It may also change when nothing did. It covers every
	 * change EMF notifies about, whether or not the observers of this collection are told, as long as the collection
	 * is observed; see {@link #isModificationCounted()}.
	 *
	 * @return the number
	 */
	public long getModificationCount() {
		return modificationCount;
	}

	/**
	 * Returns whether {@link #getModificationCount()} notices changes to the contents.
	 *
	 * @return {@code false} if only changes to the ids are counted
	 */
	public boolean isModificationCounted() {
		return false;
	}

	/**
	 * Copies the collection.
	 *
	 * @param <T>
	 *            a collection type
	 * @return the copied collection instance
	 */
	/**
	 * Returns the elements whose contents make up this collection.
	 *
	 * @return the top-level elements
	 */
	protected List<EObject> getIdCacheRoots() {
		return getModelElements();
	}

	/**
	 * Checks the id cache against the model. Every element contained in this collection must be in both id maps
	 * under the id it holds, and nothing else may be in them. If they disagree, the cache is rebuilt from the model
	 * and the ids on its elements, and the disagreement is reported as
	 * {@value ModelElementIdAdapter#VERIFY_PROPERTY} says; with {@code off}, nothing is checked.
	 *
	 * @return the disagreements found; empty if the cache matched the model
	 */
	public List<String> checkIdCache() {
		if (!isCacheInitialized() || ModelElementIdAdapter.isVerifyOff() || idCacheMatchesModel()) {
			return Collections.emptyList();
		}
		final Map<EObject, String> expectedIds = new LinkedHashMap<EObject, String>();
		final Map<String, EObject> expectedElements = new LinkedHashMap<String, EObject>();
		final List<String> problems = new ArrayList<String>();
		for (final EObject root : getIdCacheRoots()) {
			for (final EObject element : elementsUnder(root)) {
				String id = ModelElementIdAdapter.getId(element);
				if (id == null) {
					problems.add(describe(element) + " holds no id"); //$NON-NLS-1$
				}
				final EObject other = id == null ? null : expectedElements.get(id);
				if (other != null && other != element) {
					problems.add(describe(element) + " holds id " + id + ", as does " + describe(other)); //$NON-NLS-1$ //$NON-NLS-2$
					id = null;
				}
				if (id == null) {
					id = getNewModelElementID(element).getId();
				}
				expectedIds.put(element, id);
				expectedElements.put(id, element);
			}
		}
		for (final Map.Entry<EObject, String> entry : expectedIds.entrySet()) {
			if (idToEObjectMap.get(entry.getValue()) != entry.getKey()) {
				problems.add(describe(entry.getKey()) + " holds id " + entry.getValue() //$NON-NLS-1$
					+ " but the cache does not find it by that id"); //$NON-NLS-1$
			}
		}
		for (final EObject cached : shadowedEObjects.keySet()) {
			if (!expectedIds.containsKey(cached)) {
				problems.add(describe(cached) + " is in the cache but not in the collection"); //$NON-NLS-1$
			}
		}
		for (final Map.Entry<String, EObject> entry : idToEObjectMap.entrySet()) {
			if (expectedElements.get(entry.getKey()) != entry.getValue()) {
				problems.add("id " + entry.getKey() + " finds " + describe(entry.getValue()) + " instead of " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					+ describe(expectedElements.get(entry.getKey())));
			}
		}
		if (problems.isEmpty()) {
			return problems;
		}
		modified();
		shadowedEObjects.clear();
		idToEObjectMap.clear();
		idToEObjectMap.putAll(expectedElements);
		for (final Map.Entry<EObject, String> entry : expectedIds.entrySet()) {
			ModelElementIdAdapter.setId(entry.getKey(), entry.getValue());
		}
		ModelElementIdAdapter.reportDisagreement("Element id cache disagreed with the model and was rebuilt: " //$NON-NLS-1$
			+ problems.size() + " problem(s), first: " + problems.get(0)); //$NON-NLS-1$
		return problems;
	}

	/**
	 * Checks, without allocating anything, that each element in the collection is in both maps under the id it
	 * holds, and that the maps hold nothing else.
	 */
	private boolean idCacheMatchesModel() {
		int count = 0;
		for (final EObject root : getIdCacheRoots()) {
			if (!inCacheUnderHeldId(root)) {
				return false;
			}
			count++;
			final TreeIterator<EObject> contents = root.eAllContents();
			while (contents.hasNext()) {
				final EObject element = contents.next();
				if (!FeatureMaps.isSavedInContainer(element)) {
					contents.prune();
					continue;
				}
				if (!inCacheUnderHeldId(element)) {
					return false;
				}
				count++;
			}
		}
		return shadowedEObjects.isEmpty() && count == idToEObjectMap.size();
	}

	private boolean inCacheUnderHeldId(EObject element) {
		final String id = ModelElementIdAdapter.getId(element);
		return id != null && idToEObjectMap.get(id) == element;
	}

	/** The element and its contents, without the contents of transient containment features. */
	private static List<EObject> elementsUnder(EObject root) {
		final List<EObject> result = new ArrayList<EObject>();
		result.add(root);
		final TreeIterator<EObject> contents = root.eAllContents();
		while (contents.hasNext()) {
			final EObject element = contents.next();
			if (!FeatureMaps.isSavedInContainer(element)) {
				contents.prune();
				continue;
			}
			result.add(element);
		}
		return result;
	}

	private static String describe(EObject element) {
		return element == null ? "nothing" : element.eClass().getName() + "@" //$NON-NLS-1$ //$NON-NLS-2$
			+ Integer.toHexString(System.identityHashCode(element));
	}

	@SuppressWarnings("unchecked")
	public <T extends IdEObjectCollection> T copy() {
		final Copier copier = new IdEObjectCollectionCopier();
		final T result = (T) copier.copy(this);
		((IdEObjectCollectionImpl) result).cachesInitialized = true;
		copier.copyReferences();
		return result;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.ESDisposable#dispose()
	 */
	public void dispose() {
		modified();
		shadowedEObjects.clear();
		idToEObjectMap.clear();
		clearAllocatedCaches();
		cachesInitialized = false;
	}

	/**
	 * Removes a model element and all its children from the cache.
	 *
	 * @param modelElement
	 *            a model element to be removed from the cache
	 */
	protected void removeModelElementAndChildrenFromCache(EObject modelElement) {

		if (getHeldIdOfRemoved(modelElement) != null) {
			return;
		}

		removeFromCaches(modelElement);

		for (final EObject child : ModelUtil.getAllContainedModelElements(modelElement, false)) {
			removeFromCaches(child);
		}
	}

	/**
	 * Removes the given model element from the caches.
	 *
	 * @param modelElement
	 *            t#he model element to be removed from the caches
	 */
	private void removeFromCaches(EObject modelElement) {
		if (isCacheInitialized()) {
			final ModelElementId id = getModelElementId(modelElement);

			modified();
			putIntoAllocatedCaches(modelElement, id);

			shadowedEObjects.remove(modelElement);
			// another element may have the id by now, as when an update is rolled back: the original element is
			// put back before the copy that an undo created in its place is removed, and both have the same id
			getIdToEObjectCache().remove(id.getId(), modelElement);
		}
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#allocateModelElementIds(java.util.Map)
	 */
	public void allocateModelElementIds(Map<EObject, ModelElementId> eObjectToIdMapping) {
		for (final Map.Entry<EObject, ModelElementId> entry : eObjectToIdMapping.entrySet()) {
			final EObject modelElement = entry.getKey();
			final ModelElementId modelElementId = entry.getValue();

			final EObject alreadyContainedElement = getModelElement(modelElementId);

			// if model element to be allocated is different to
			// model element with same ID in cache OR if model
			// element ID is not yet in cache
			// Only containment writes the id cache: an allocated id goes into the cache when the element is added
			// to the collection, even if another element has the id now (as when a copy is added again).
			if (alreadyContainedElement != modelElement) {
				putIntoAllocatedCaches(modelElement, modelElementId);
			}
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#disallocateModelElementIds(java.util.Set)
	 */
	public void disallocateModelElementIds(Set<ModelElementId> modelElementIds) {
		for (final ModelElementId modelElementId : modelElementIds) {
			release(allocatedIdToEObjectMap.remove(modelElementId.getId()));
		}
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#clearAllocatedCaches()
	 */
	public void clearAllocatedCaches() {
		allocatedIdToEObjectMap.clear();
		holdGeneration++;
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#clearAllocatedCaches(java.util.Set)
	 */
	public void clearAllocatedCaches(Set<ModelElementId> modelElementIds) {
		// The ids stay held until the command ends. This used to remove id objects from a set of id strings and so
		// never removed anything, and rolling back a failed update relies on that: an element a delete removed
		// during the update gets its id back when the rollback puts it back.
	}

	/**
	 * Marks the start of an undo or redo on this thread: until the matching {@link #endRestoring()}, an element
	 * that was removed in an earlier command and is added again gets back the id it had. Outside an undo or redo
	 * such an element gets a new id, as before.
	 */
	public static void beginRestoring() {
		RESTORING.get()[0]++;
	}

	/**
	 * Marks the end of an undo or redo started with {@link #beginRestoring()}.
	 */
	public static void endRestoring() {
		RESTORING.get()[0]--;
	}

	/**
	 * Tells whether an undo or redo is running on this thread.
	 *
	 * @return {@code true} between {@link #beginRestoring()} and {@link #endRestoring()}
	 */
	public static boolean isRestoring() {
		return RESTORING.get()[0] > 0;
	}

	/**
	 * Returns the ids held for elements deleted during the current command, so that they can be restored with the
	 * same ids. Outside a command this should be empty.
	 *
	 * @return an unmodifiable view of the held ids and their elements
	 */
	public Map<String, EObject> getAllocatedIdToEObjectMapping() {
		return Collections.unmodifiableMap(allocatedIdToEObjectMap);
	}

	/**
	 * Returns the elements deleted during the current command with the ids held for them.
	 *
	 * @return an unmodifiable view of the held elements and their ids
	 */
	public Map<EObject, String> getAllocatedEObjectToIdMapping() {
		final Map<EObject, String> result = new LinkedHashMap<EObject, String>();
		for (final Map.Entry<String, EObject> entry : allocatedIdToEObjectMap.entrySet()) {
			if (getHeldIdOfRemoved(entry.getValue()) != null) {
				result.put(entry.getValue(), entry.getKey());
			}
		}
		return Collections.unmodifiableMap(result);
	}

	/**
	 * Returns the id held for an element that is not in the collection: the id the element holds, if this
	 * collection holds that id for it.
	 */
	private String getHeldIdOfRemoved(EObject modelElement) {
		return modelElement != null && ModelElementIdAdapter.isHeld(modelElement, this, holdGeneration)
			? ModelElementIdAdapter.getId(modelElement)
			: null;
	}

	private static void release(EObject modelElement) {
		if (modelElement != null) {
			ModelElementIdAdapter.release(modelElement);
		}
	}

	private void putIntoAllocatedCaches(EObject modelElement, ModelElementId modelElementId) {
		// several elements may hold the same id for a moment, as when an undo has put a copy in an element's place;
		// each keeps its own mark, and the map finds the latest
		allocatedIdToEObjectMap.put(modelElementId.getId(), modelElement);
		ModelElementIdAdapter.setId(modelElement, modelElementId.getId());
		ModelElementIdAdapter.hold(modelElement, this, holdGeneration);
	}

	private ModelElementId getNewModelElementID(EObject eObject) {
		// if there is registered modelElementIdGenerator, use it
		if (modelElementIdGenerator != null) {
			final ESModelElementIdImpl modelElementId = (ESModelElementIdImpl) modelElementIdGenerator
				.generateModelElementId(this);
			return modelElementId.toInternalAPI();
		}

		// else create it via ModelFactory
		return ModelFactory.eINSTANCE.createModelElementId();
	}

	/**
	 *
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.common.model.ESIdToEObjectMapping#get(java.lang.Object)
	 */
	public EObject get(ModelElementId modelElementId) {
		final EObject modelElement = getModelElement(modelElementId);
		if (modelElement != null) {
			return modelElement;
		}
		return getDeletedModelElement(modelElementId);
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#getIdToEObjectMapping()
	 */
	public Map<String, EObject> getIdToEObjectMapping() {
		return idToEObjectMap;
	}

	/**
	 * {@inheritDoc}
	 *
	 * @see org.eclipse.emf.emfstore.internal.common.model.IdEObjectCollection#getEObjectToIdMapping()
	 */
	public Map<EObject, String> getEObjectToIdMapping() {
		// computed from the ids the elements hold; changing it changes nothing
		final Map<EObject, String> result = new LinkedHashMap<EObject, String>();
		for (final EObject element : getEObjectsCache()) {
			result.put(element, ModelElementIdAdapter.getId(element));
		}
		return result;
	}

	/**
	 * Removes a model element.
	 *
	 * @param modelElement the element to remove
	 */
	public void removeModelElement(EObject modelElement) {
		getModelElements().remove(modelElement);
	}

}