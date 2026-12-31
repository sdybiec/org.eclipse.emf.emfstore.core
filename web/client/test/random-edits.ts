// Random edits to any model, the same for the same seed.
import {
  create,
  EAttribute,
  EClass,
  EDataType,
  EReference,
  type EList,
  type EObject,
  type EStructuralFeature,
} from "@emf-sapwood/core";
import type { Project } from "../src/index.ts";

export type Random = (below: number) => number;

/** A small generator of random numbers (mulberry32). */
export function randomOf(seed: number): Random {
  let state = seed >>> 0;
  return (below) => {
    state = (state + 0x6d2b79f5) >>> 0;
    let mixed = Math.imul(state ^ (state >>> 15), 1 | state);
    mixed = (mixed + Math.imul(mixed ^ (mixed >>> 7), 61 | mixed)) ^ mixed;
    return ((mixed ^ (mixed >>> 14)) >>> 0) % below;
  };
}

function all(project: Project): EObject[] {
  const result: EObject[] = [];
  for (const root of project.resource.contents) {
    result.push(root, ...root.eAllContents());
  }
  // the order doesn't depend on that of the documents
  const id = (each: EObject): string => project.elementId(each) ?? "";
  return result.sort((one, other) => (id(one) < id(other) ? -1 : 1));
}

function isEntry(eClass: EClass): boolean {
  return eClass.instanceClassName === "java.util.Map$Entry";
}

function isEditable(feature: EStructuralFeature): boolean {
  if (!feature.changeable || feature.derived || (feature instanceof EReference && feature.container)) {
    return false;
  }
  if (feature instanceof EAttribute) {
    // feature maps are changed by the features in them
    return !feature.transient && ["EString", "EInt", "EBoolean"].includes(feature.eType?.name ?? "");
  }
  // the features of a feature map are stored nowhere else
  return !feature.transient || (feature.many && feature.eContainingClass?.eGroupOf(feature) != null);
}

function valueOf(random: Random, type: string): unknown {
  switch (type) {
    case "EInt":
      return random(100);
    case "EBoolean":
      return random(2) === 0;
    default:
      return `w${random(1000)}${random(4) === 0 ? ' <&"\n\u00e4\u{1f600}' : ""}`;
  }
}

/** Makes one edit, or none if the chosen one isn't possible. */
export function edit(project: Project, random: Random): void {
  const elements = all(project);
  const pick = <T>(list: readonly T[]): T | undefined => list[random(Math.max(list.length, 1))];
  const element = pick(elements.filter((each) => !isEntry(each.eClass())));
  if (element === undefined) {
    return;
  }
  const kind = random(12);
  if (kind === 0 && elements.length > 40) {
    remove(element);
    return;
  }
  if (kind === 1 && element.eContainer() !== null) {
    project.resource.contents.add(element);
    return;
  }
  if (kind === 2) {
    const created = create(element.eClass());
    project.resource.contents.add(created);
    return;
  }
  const feature = pick(element.eClass().eAllStructuralFeatures.filter(isEditable));
  if (feature === undefined) {
    return;
  }
  if (feature instanceof EReference && feature.containment) {
    editContents(project, random, element, feature, elements);
  } else {
    const type = feature.eType;
    const fitting = elements.filter((each) => type instanceof EClass && fits(type, each));
    const value = type instanceof EDataType ? valueOf(random, type.name ?? "") : pick(fitting);
    // EMF loads a two-way list in another order if the element refers to itself, which the test would trip over
    const isTwoWay = feature instanceof EReference && feature.eOpposite !== null;
    if (value === undefined || (value === element && isTwoWay && feature.many)) {
      return;
    }
    if (feature.many) {
      editList(random, element.eGet(feature) as EList<unknown>, value);
    } else if (random(4) === 0) {
      element.eUnset(feature);
    } else {
      element.eSet(feature, value);
    }
  }
}

function fits(type: EClass, element: EObject): boolean {
  return type === element.eClass() || element.eClass().eAllSuperTypes.includes(type);
}

function editList(random: Random, list: EList<unknown>, value: unknown): void {
  const kind = random(4);
  if (kind === 0 && list.size > 0) {
    list.removeAt(random(list.size));
  } else if (kind === 1 && list.size > 1) {
    list.move(random(list.size), random(list.size));
  } else if (!list.toArray().includes(value)) {
    list.addAt(random(list.size + 1), value);
  }
}

function editContents(
  project: Project,
  random: Random,
  container: EObject,
  feature: EReference,
  elements: readonly EObject[],
): void {
  const type = feature.eReferenceType;
  if (type === null) {
    return;
  }
  const list = feature.many ? (container.eGet(feature) as EList<EObject>) : null;
  if (isEntry(type)) {
    if (list !== null) {
      editMap(random, list, type, elements);
    }
    return;
  }
  if (list !== null && list.size > 1 && random(3) === 0) {
    list.move(random(list.size), random(list.size));
    return;
  }
  let child: EObject | undefined;
  if (random(2) === 0 && !type.abstract && !type.interface) {
    child = create(type);
    const name = type.getEStructuralFeature("name");
    if (name !== null) {
      child.eSet(name, `w${random(1000)}`);
    }
  } else {
    const ancestors = new Set<EObject>();
    for (let each: EObject | null = container; each !== null; each = each.eContainer()) {
      ancestors.add(each);
    }
    const fitting = elements.filter((each) => fits(type, each) && !ancestors.has(each));
    child = fitting[random(Math.max(fitting.length, 1))];
  }
  if (child === undefined) {
    return;
  }
  if (list === null) {
    if (container.eGet(feature) === null) {
      container.eSet(feature, child);
    }
  } else if (!list.toArray().includes(child)) {
    list.addAt(feature.transient ? list.size : random(list.size + 1), child);
  }
}

function editMap(random: Random, map: EList<EObject>, type: EClass, elements: readonly EObject[]): void {
  const [key, value] = [type.getEStructuralFeature("key"), type.getEStructuralFeature("value")];
  if (key === null || value === null) {
    return;
  }
  if (map.size > 0 && random(3) === 0) {
    map.removeAt(random(map.size));
    return;
  }
  const make = (feature: EStructuralFeature): unknown => {
    if (feature instanceof EReference) {
      const type = feature.eReferenceType;
      const fitting = elements.filter((each) => type !== null && !feature.containment && fits(type, each));
      return fitting[random(Math.max(fitting.length, 1))];
    }
    return feature === key ? `k${random(5)}` : valueOf(random, feature.eType?.name ?? "");
  };
  const [newKey, newValue] = [make(key), make(value)];
  if (newKey === undefined || newValue === undefined) {
    return;
  }
  const existing = map.toArray().find((each) => each.eGet(key) === newKey);
  if (existing !== undefined) {
    existing.eSet(value, newValue);
    return;
  }
  const entry = create(type);
  entry.eSet(key, newKey);
  entry.eSet(value, newValue);
  map.add(entry);
}

function remove(element: EObject): void {
  const container = element.eContainer();
  const feature = element.eContainmentFeature();
  if (container === null || feature === null) {
    element.eResource()?.contents.remove(element);
  } else if (feature.many) {
    (container.eGet(feature) as EList<EObject>).remove(element);
  } else {
    container.eSet(feature, null);
  }
}
