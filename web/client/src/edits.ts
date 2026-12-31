import {
  EContentAdapter,
  EDataType,
  EReference,
  EventType,
  isFeatureMapEntry,
  Resource,
  RESOURCE__CONTENTS,
  type EFactory,
  type EList,
  type EObject,
  type EStructuralFeature,
  type Notification,
  type Notifier,
} from "@emf-sapwood/core";
import { isFeatureMap, isShared, type Copy } from "./apply.ts";
import type { EditedElement, Edits, MapEntry, OutsideTarget, Value } from "./protocol.ts";

/** Notes what the program changes in a copy, so that it can be sent. */
export class EditTracker extends EContentAdapter {
  readonly #copy: Copy;
  readonly #resource: Resource;
  readonly #onEdit: () => void;
  #paused = false;
  #revision = 0;
  /** The changed features of the elements that the server has, too, and none for those that only moved. */
  readonly #changed = new Map<EObject, Set<EStructuralFeature>>();
  /** The elements that the program added. */
  readonly #created = new Set<EObject>();
  /** All that left its place, whether it came back or not. */
  readonly #left = new Set<EObject>();
  /** The ids of deleted elements that have no object any more. */
  readonly #gone = new Set<string>();

  constructor(copy: Copy, resource: Resource, onEdit: () => void) {
    super();
    this.#copy = copy;
    this.#resource = resource;
    this.#onEdit = onEdit;
    this.#paused = true;
    resource.eAdapters().add(this);
    this.#paused = false;
  }

  /** Grows with each edit. */
  get revision(): number {
    return this.#revision;
  }

  get isEmpty(): boolean {
    return this.#changed.size === 0 && this.#created.size === 0 && this.#left.size === 0 && this.#gone.size === 0;
  }

  /** Runs a change that comes from the server, after which there are no edits. */
  accept(change: () => void): void {
    this.#paused = true;
    try {
      change();
      for (const each of this.#created) {
        if (each.eResource() !== this.#resource) {
          this.#copy.forget(each);
        }
      }
    } finally {
      this.#paused = false;
      this.#changed.clear();
      this.#created.clear();
      this.#left.clear();
      this.#gone.clear();
    }
  }

  /** Runs a change that comes from the server or from kept edits, after which there are these edits. */
  replace(change: () => void, edits: Edits): void {
    this.accept(change);
    this.#revision++;
    for (const each of edits.elements) {
      const element = this.#copy.element(each.id);
      if (element === null) {
        continue;
      }
      if (each.isNew === true) {
        this.#created.add(element);
      } else {
        const features = this.#note(element);
        for (const name of [...Object.keys(each.values), ...(each.unset ?? [])]) {
          const feature = element.eClass().getEStructuralFeature(name);
          if (feature !== null) {
            features.add(feature);
          }
        }
      }
    }
    for (const id of edits.deleted) {
      const element = this.#copy.element(id);
      if (element === null) {
        this.#gone.add(id);
      } else {
        this.#left.add(element);
      }
    }
  }

  /** The ids of all elements that the edits are about. */
  ids(): string[] {
    const ids = new Set<string>();
    for (const each of [...this.#changed.keys(), ...this.#created, ...this.#left]) {
      const id = this.#copy.id(each);
      if (id !== null) {
        ids.add(id);
      }
    }
    this.#gone.forEach((each) => ids.add(each));
    return [...ids];
  }

  /** What has to be sent. */
  edits(): Edits {
    const elements: EditedElement[] = [];
    for (const [element, features] of this.#changed) {
      if (this.#isPresent(element) && !this.#created.has(element)) {
        elements.push(this.#describe(element, features));
      }
    }
    for (const element of this.#created) {
      if (this.#isPresent(element)) {
        elements.push(this.#describe(element, element.eClass().eAllStructuralFeatures));
      }
    }
    const deleted = [...this.#left]
      .filter((each) => !this.#isPresent(each) && !this.#created.has(each))
      .map((each) => this.#copy.id(each))
      .filter((id) => id !== null);
    return { elements, deleted: [...deleted, ...this.#gone] };
  }

  override notifyChanged(notification: Notification): void {
    super.notifyChanged(notification);
    if (this.#paused || notification.eventType === EventType.REMOVING_ADAPTER || notification.isTouch) {
      return;
    }
    const { notifier, feature, eventType, oldValue, newValue } = notification;
    if (notifier instanceof Resource) {
      if (notification.featureID !== RESOURCE__CONTENTS) {
        return;
      }
    } else if (feature === null || eventType === EventType.RESOLVE) {
      return;
    }
    if (notifier instanceof Resource || (feature instanceof EReference && feature.containment)) {
      const listed = eventType === EventType.ADD_MANY || eventType === EventType.REMOVE_MANY;
      if (eventType !== EventType.ADD && eventType !== EventType.ADD_MANY && eventType !== EventType.MOVE) {
        for (const each of listed ? ((oldValue as EObject[] | null) ?? []) : [oldValue as EObject | null]) {
          this.#leave(each);
        }
      }
      if (eventType !== EventType.REMOVE && eventType !== EventType.REMOVE_MANY && eventType !== EventType.MOVE) {
        for (const each of listed ? (newValue as EObject[]) : [newValue as EObject | null]) {
          this.#enter(each);
        }
      }
    }
    if (!(notifier instanceof Resource) && feature !== null) {
      // the values of a feature map's features are told about twice, and only the map is shared
      if (!isShared(feature) || notifier.eClass().getFeatureID(feature) < 0 || this.#copy.id(notifier) === null) {
        return;
      }
      this.#note(notifier).add(feature);
    }
    this.#revision++;
    this.#onEdit();
  }

  /** What was taken out is still followed: it may come back, with other values. */
  protected override removeAdapter(_notifier: Notifier): void {}

  #note(element: EObject): Set<EStructuralFeature> {
    let features = this.#changed.get(element);
    if (features === undefined) {
      features = new Set();
      this.#changed.set(element, features);
    }
    return features;
  }

  #isPresent(element: EObject): boolean {
    return element.eResource() === this.#resource;
  }

  #leave(element: EObject | null): void {
    if (element !== null) {
      for (const each of [element, ...element.eAllContents()]) {
        if (this.#copy.id(each) !== null) {
          this.#left.add(each);
        }
      }
    }
  }

  #enter(element: EObject | null): void {
    if (element === null || !this.#isPresent(element)) {
      return;
    }
    for (const each of [element, ...element.eAllContents()]) {
      if (this.#copy.enter(each)) {
        this.#created.add(each);
      }
    }
    // its place at the top has to be named
    this.#note(element);
  }

  #describe(element: EObject, features: Iterable<EStructuralFeature>): EditedElement {
    const values: Record<string, Value | readonly Value[] | readonly MapEntry[]> = {};
    const unset: string[] = [];
    const isNew = this.#created.has(element);
    for (const feature of features) {
      if (!isShared(feature)) {
        continue;
      }
      const name = feature.name ?? "";
      const value = element.eIsSet(feature) ? this.#values(element, feature) : undefined;
      if (value !== undefined) {
        values[name] = value;
      } else if (!isNew) {
        unset.push(name);
      }
    }
    return {
      id: this.#copy.id(element) as string,
      class: address(element.eClass()),
      ...(element.eContainer() === null ? { root: true } : {}),
      values,
      ...(unset.length === 0 ? {} : { unset }),
      ...(isNew ? { isNew } : {}),
    };
  }

  #values(
    element: EObject,
    feature: EStructuralFeature,
  ): Value | readonly Value[] | readonly MapEntry[] | undefined {
    const value = element.eGet(feature);
    if (isFeatureMap(feature)) {
      const entries: MapEntry[] = [];
      for (const each of value as EList<unknown>) {
        if (isFeatureMapEntry(each)) {
          const member = this.#value(each.eStructuralFeature, each.value);
          if (member !== undefined) {
            entries.push([memberName(element, each.eStructuralFeature), member]);
          }
        }
      }
      return entries;
    }
    if (feature.many) {
      return (value as EList<unknown>)
        .toArray()
        .map((each) => this.#value(feature, each))
        .filter((each) => each !== undefined);
    }
    return this.#value(feature, value);
  }

  /** @returns the value as it is sent, or nothing for a reference to an element that was deleted */
  #value(feature: EStructuralFeature, value: unknown): Value | undefined {
    if (!(feature instanceof EReference)) {
      const type = feature.eType;
      const factory = type?.ePackage?.eGet("eFactoryInstance") as EFactory | null | undefined;
      if (!(type instanceof EDataType) || factory == null) {
        throw new Error(`The type of ${feature.name} is unknown`);
      }
      return value === null ? null : factory.convertToString(type, value);
    }
    if (value === null) {
      return undefined;
    }
    const target = value as EObject;
    if (target.eIsProxy()) {
      return { href: String(target.eProxyURI()), class: address(target.eClass()) } satisfies OutsideTarget;
    }
    const id = this.#copy.id(target);
    if (id === null) {
      throw new Error(`${feature.eContainingClass?.name}.${feature.name} refers to an object that isn't in the project`);
    }
    return this.#isPresent(target) ? id : undefined;
  }
}

function address(element: { readonly name: string | null; readonly ePackage: { readonly nsURI: string | null } | null }): string {
  return `${element.ePackage?.nsURI}#//${element.name}`;
}

/** The features in a feature map need not belong to the element's own class. */
function memberName(owner: EObject, member: EStructuralFeature): string {
  const name = member.name ?? "";
  const eClass = member.eContainingClass;
  return owner.eClass().getEStructuralFeature(name) === member || eClass === null ? name : `${address(eClass)}/${name}`;
}
