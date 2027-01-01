import {
  create,
  createFeatureMapEntry,
  createProxy,
  EClass,
  EDataType,
  EReference,
  EStructuralFeature,
  generateUUID,
  isFeatureMapEntry,
  type EFactory,
  type EList,
  type EObject,
  type Resource,
  type ResourceSet,
} from "@emf-sapwood/core";
import type { ElementState, MapEntry, ModelState, OutsideTarget, Value } from "./protocol.ts";

/** Each pass can only disturb what an opposite reference of a later element changes, so few are enough. */
const MAX_PASSES = 5;

/** Makes the elements of a copy look as the server describes them. */
export class Copy {
  readonly #resource: Resource;
  readonly #packages: ResourceSet["packageRegistry"];
  readonly #elements = new Map<string, EObject>();
  readonly #ids = new WeakMap<EObject, string>();

  constructor(resource: Resource, packages: ResourceSet["packageRegistry"]) {
    this.#resource = resource;
    this.#packages = packages;
  }

  get size(): number {
    return this.#elements.size;
  }

  element(id: string): EObject | null {
    return this.#elements.get(id) ?? null;
  }

  id(element: EObject): string | null {
    return this.#ids.get(element) ?? null;
  }

  /**
   * Gives an object that came into the copy its id, the one it had before if it was there already.
   *
   * @returns whether the object is new
   */
  enter(element: EObject): boolean {
    const known = this.#ids.get(element);
    const id = known ?? generateUUID();
    if (known === undefined) {
      this.#ids.set(element, id);
      this.#elements.set(id, element);
    }
    if (this.#resource.getID(element) !== id) {
      this.#resource.setID(element, id);
    }
    return known === undefined;
  }

  /** Forgets an object that never became part of the project. */
  forget(element: EObject): void {
    this.#forget([this.#ids.get(element) ?? ""]);
  }

  /**
   * Takes over a state. Objects of elements that stay are kept.
   *
   * @param kept the ids of deleted elements that may come back, whose objects are still known
   * @throws if the state doesn't fit this copy, which is then incomplete and has to be replaced
   */
  apply(state: ModelState, kept: readonly string[] = []): void {
    const changed: [EObject, ElementState][] = [];
    for (const each of state.elements) {
      changed.push([this.#elements.get(each.id) ?? this.#create(each), each]);
    }
    const moved = this.#takeOut(changed, state.deleted);
    for (const [element, each] of changed) {
      if (each.root === true && element.eContainer() === null && element.eResource() === null) {
        this.#resource.contents.add(element);
      }
      this.#setAll(element, each, true);
    }
    const comingBack = new Set(kept);
    this.#forget(state.deleted.filter((id) => !comingBack.has(id)));
    let pass = 0;
    // the opposite ends of references follow by themselves, but not always in the right order
    for (let again = true; again; pass++) {
      if (pass === MAX_PASSES) {
        throw new Error("The references of the changed elements contradict each other");
      }
      again = false;
      for (const [element, each] of changed) {
        again = this.#setAll(element, each, false) || again;
      }
    }
    this.#identify(changed, moved);
  }

  /**
   * The value a state from the server gives to a feature, as an array if the feature has many values. An element that
   * this copy doesn't have is undefined.
   */
  valueOf(element: EObject, feature: EStructuralFeature, state: ElementState): unknown {
    const value = state.values[feature.name ?? ""];
    if (value === undefined) {
      return feature.many ? [] : create(element.eClass()).eGet(feature);
    }
    const values = this.#entries(element, feature.name ?? "", value).map(([member, each]) => {
      const isKnown = typeof each !== "string" || member.eType instanceof EDataType || this.#elements.has(each);
      const converted = isKnown ? this.#convert(member, each) : undefined;
      return member === feature || !isKnown ? converted : createFeatureMapEntry(member, converted);
    });
    return feature.many ? values : values[0];
  }

  #create(state: ElementState): EObject {
    const eClass = this.#packages.getEObject(state.class);
    if (!(eClass instanceof EClass)) {
      throw new Error(`Unknown class ${state.class}`);
    }
    const element = create(eClass);
    this.#elements.set(state.id, element);
    this.#ids.set(element, state.id);
    return element;
  }

  /**
   * Takes elements out of their old places before any is put into a new one. Otherwise two elements that swap places
   * could contain each other for a moment.
   */
  #takeOut(changed: readonly [EObject, ElementState][], deleted: readonly string[]): EObject[] {
    const places = new Map<EObject, [EObject | null, EStructuralFeature | null]>();
    for (const [element, state] of changed) {
      if (state.root === true) {
        places.set(element, [null, null]);
      }
      for (const [name, value] of Object.entries(state.values)) {
        for (const [feature, child] of this.#entries(element, name, value)) {
          if (feature instanceof EReference && feature.containment && typeof child === "string") {
            places.set(this.#target(child), [element, feature]);
          }
        }
      }
    }
    const moved: EObject[] = [];
    for (const [element, [container, feature]] of places) {
      const current = element.eContainer();
      if (current !== null && (current !== container || element.eContainmentFeature() !== feature)) {
        remove(element);
        moved.push(element);
      } else if (current === null && container !== null && element.eResource() !== null) {
        this.#resource.contents.remove(element);
        moved.push(element);
      }
    }
    for (const id of deleted) {
      const element = this.#elements.get(id);
      if (element !== undefined) {
        remove(element);
      }
    }
    return moved;
  }

  #forget(deleted: readonly string[]): void {
    for (const id of deleted) {
      const element = this.#elements.get(id);
      if (element !== undefined) {
        this.#elements.delete(id);
        this.#ids.delete(element);
      }
    }
  }

  /** A resource forgets the ids of what is taken out, so they are given again. */
  #identify(changed: readonly [EObject, ElementState][], moved: readonly EObject[]): void {
    for (const [element, state] of changed) {
      this.#setId(element, state.id);
    }
    for (const element of moved) {
      this.#setId(element, this.#ids.get(element));
      for (const each of element.eAllContents()) {
        this.#setId(each, this.#ids.get(each));
      }
    }
  }

  #setId(element: EObject, id: string | undefined): void {
    if (element.eResource() !== this.#resource) {
      throw new Error(`Element ${id} has no place in the project`);
    }
    if (id !== undefined && this.#resource.getID(element) !== id) {
      this.#resource.setID(element, id);
    }
  }

  #target(id: string): EObject {
    const target = this.#elements.get(id);
    if (target === undefined) {
      throw new Error(`Unknown element ${id}`);
    }
    return target;
  }

  /** The values of a feature, each with the feature it belongs to, which differs in a feature map. */
  #entries(
    element: EObject,
    name: string,
    value: ElementState["values"][string],
  ): [EStructuralFeature, Value][] {
    const feature = this.#feature(element, name);
    if (isFeatureMap(feature)) {
      return (value as readonly MapEntry[]).map(([member, each]) => [this.#feature(element, member), each]);
    }
    return Array.isArray(value)
      ? (value as readonly Value[]).map((each) => [feature, each])
      : [[feature, value as Value]];
  }

  #feature(element: EObject, name: string): EStructuralFeature {
    const feature = name.includes("#//")
      ? this.#packages.getEObject(name)
      : element.eClass().getEStructuralFeature(name);
    if (!(feature instanceof EStructuralFeature)) {
      throw new Error(`Unknown feature ${name} of ${element.eClass().name}`);
    }
    return feature;
  }

  /** @returns whether something was different */
  #setAll(element: EObject, state: ElementState, containments: boolean): boolean {
    let changed = false;
    for (const feature of element.eClass().eAllStructuralFeatures) {
      if (!isShared(feature) || isPlace(feature) !== containments) {
        continue;
      }
      const value = state.values[feature.name ?? ""];
      if (value === undefined) {
        if (element.eIsSet(feature)) {
          element.eUnset(feature);
          changed = true;
        }
      } else if (feature.many) {
        const wanted = this.#entries(element, feature.name ?? "", value).map(([member, each]) => {
          const converted = this.#convert(member, each);
          return member === feature ? converted : createFeatureMapEntry(member, converted);
        });
        changed = setList(element.eGet(feature) as EList<unknown>, wanted, feature) || changed;
      } else {
        const wanted = this.#convert(feature, value as Value);
        if (!element.eIsSet(feature) || !same(element.eGet(feature), wanted, feature)) {
          element.eSet(feature, wanted);
          changed = true;
        }
      }
    }
    return changed;
  }

  #convert(feature: EStructuralFeature, value: Value): unknown {
    if (value === null) {
      return null;
    }
    if (typeof value !== "string") {
      return this.#proxy(value);
    }
    const type = feature.eType;
    return type instanceof EDataType ? type.createFromString(value) : this.#target(value);
  }

  #proxy(target: OutsideTarget): EObject {
    const eClass = this.#packages.getEObject(target.class);
    if (!(eClass instanceof EClass)) {
      throw new Error(`Unknown class ${target.class}`);
    }
    return createProxy(eClass, target.href);
  }
}

export function isShared(feature: EStructuralFeature): boolean {
  return (
    !feature.transient &&
    !feature.derived &&
    feature.changeable &&
    !(feature instanceof EReference && feature.container)
  );
}

export function isFeatureMap(feature: EStructuralFeature): boolean {
  const type = feature.eType;
  return type instanceof EDataType && type.name === "EFeatureMapEntry";
}

/** Whether the feature decides where elements stand. A feature map can, so it is set with the containments. */
function isPlace(feature: EStructuralFeature): boolean {
  return isFeatureMap(feature) || (feature instanceof EReference && feature.containment);
}

function remove(element: EObject): void {
  const container = element.eContainer();
  if (container === null) {
    element.eResource()?.contents.remove(element);
    return;
  }
  const feature = element.eContainmentFeature();
  if (feature === null) {
    return;
  }
  if (feature.many) {
    (container.eGet(feature) as EList<EObject>).remove(element);
  } else {
    container.eSet(feature, null);
  }
}

/** Whether two values are equal. Those of a model's own data types can be any objects, and are equal if their text is. */
function same(one: unknown, other: unknown, feature: EStructuralFeature): boolean {
  if (Object.is(one, other)) {
    return true;
  }
  if (isFeatureMapEntry(one) && isFeatureMapEntry(other)) {
    return one.eStructuralFeature === other.eStructuralFeature && same(one.value, other.value, one.eStructuralFeature);
  }
  if (isProxy(one) && isProxy(other)) {
    return String(one.eProxyURI()) === String(other.eProxyURI()) && one.eClass() === other.eClass();
  }
  const type = feature.eType;
  return type instanceof EDataType && isObject(one) && isObject(other) && textOf(type, one) === textOf(type, other);
}

function textOf(type: EDataType, value: object): string | object | null {
  const factory = type.ePackage?.eGet("eFactoryInstance") as EFactory | null | undefined;
  return factory?.convertToString(type, value) ?? value;
}

function isObject(value: unknown): value is object {
  return typeof value === "object" && value !== null;
}

function isProxy(value: unknown): value is EObject {
  return typeof value === "object" && value !== null && "eIsProxy" in value && (value as EObject).eIsProxy();
}

/**
 * Makes a list equal to the wanted one. What stays is moved, never taken out and put back, because an element that is
 * taken out loses its id in the resource, and so does all it contains.
 */
function setList(list: EList<unknown>, wanted: readonly unknown[], feature: EStructuralFeature): boolean {
  let start = 0;
  while (start < list.size && start < wanted.length && same(list.get(start), wanted[start], feature)) {
    start++;
  }
  if (start === list.size && start === wanted.length) {
    return false;
  }
  removeSurplus(list, wanted, start, feature);
  if (list.size === start) {
    list.addAll(wanted.slice(start));
    return true;
  }
  for (let index = start; index < wanted.length; index++) {
    const value = wanted[index];
    let position = index;
    while (position < list.size && !same(list.get(position), value, feature)) {
      position++;
    }
    if (position === list.size) {
      list.addAt(index, value);
    } else if (position > index) {
      list.move(index, position);
    }
  }
  while (list.size > wanted.length) {
    list.removeAt(list.size - 1);
  }
  return true;
}

/** Removes what isn't wanted, or not that often. */
function removeSurplus(list: EList<unknown>, wanted: readonly unknown[], start: number, feature: EStructuralFeature): void {
  const counts = new Map<unknown, Map<unknown, number>>();
  const split = (each: unknown): [unknown, unknown] =>
    isFeatureMapEntry(each) ? [each.eStructuralFeature, key(each.value, each.eStructuralFeature)] : [null, key(each, feature)];
  const key = (value: unknown, { eType }: EStructuralFeature): unknown =>
    eType instanceof EDataType && isObject(value) ? textOf(eType, value) : value;
  for (const each of wanted.slice(start)) {
    const [feature, value] = split(each);
    const ofFeature = counts.get(feature) ?? new Map<unknown, number>();
    counts.set(feature, ofFeature);
    ofFeature.set(value, (ofFeature.get(value) ?? 0) + 1);
  }
  const surplus: number[] = [];
  list.toArray().forEach((each, index) => {
    if (index >= start) {
      const [feature, value] = split(each);
      const count = counts.get(feature)?.get(value) ?? 0;
      if (count === 0) {
        surplus.push(index);
      } else {
        counts.get(feature)?.set(value, count - 1);
      }
    }
  });
  for (const index of surplus.reverse()) {
    list.removeAt(index);
  }
}
