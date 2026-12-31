// What a copy holds, as text that can be compared.
import { EReference, isFeatureMapEntry, type EList, type EObject, type EStructuralFeature } from "@emf-sapwood/core";
import { isShared } from "../src/apply.ts";
import type { Project } from "../src/index.ts";

/** Each element with its place and values. References to deleted elements are left out, as they are when sent. */
export function contentsOf(project: Project): string {
  const elements: EObject[] = [...project.resource.contents].flatMap((each) => [each, ...each.eAllContents()]);
  const describe = (feature: EStructuralFeature, value: unknown): unknown => {
    if (isFeatureMapEntry(value)) {
      const member = describe(value.eStructuralFeature, value.value);
      return member === undefined ? undefined : [value.eStructuralFeature.name, member];
    }
    if (!(feature instanceof EReference) || value === null) {
      return value;
    }
    const target = value as EObject;
    if (target.eIsProxy()) {
      return String(target.eProxyURI());
    }
    return target.eResource() === project.resource ? project.elementId(target) : undefined;
  };
  const lines = elements.map((element) => {
    const container = element.eContainer();
    const values = element.eClass().eAllStructuralFeatures.filter(isShared).map((feature) => {
      const value = element.eGet(feature);
      const described = feature.many
        ? (value as EList<unknown>).toArray().map((each) => describe(feature, each)).filter((each) => each !== undefined)
        : describe(feature, value);
      return [feature.name, described ?? null];
    });
    return JSON.stringify([
      project.elementId(element),
      project.resource.getID(element),
      container === null ? null : project.elementId(container),
      values,
    ]);
  });
  // the order of the elements at the top means nothing
  return lines.sort().join("\n");
}
