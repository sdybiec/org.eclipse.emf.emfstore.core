// What the server sends. docs/web-clients.md describes the requests.

export interface ProjectInfo {
  readonly id: string;
  readonly name: string;
  readonly description: string | null;
  /** The newest version. */
  readonly version: number;
}

/** A reference to an object that isn't part of the project. */
export interface OutsideTarget {
  readonly href: string;
  readonly class: string;
}

/** An attribute's value as text, or the id of an element. */
export type Value = string | OutsideTarget | null;

/** An entry of a feature map: the name or address of its feature, and its value. */
export type MapEntry = readonly [string, Value];

/** An element with everything it holds itself. A feature that isn't named is unset. */
export interface ElementState {
  readonly id: string;
  /** The address of its class: the namespace URI of the package, `#//` and the name. */
  readonly class: string;
  /** Whether it stands at the top of the project, in no other element. */
  readonly root?: boolean;
  readonly values: { readonly [feature: string]: Value | readonly Value[] | readonly MapEntry[] };
}

/** The whole model, or what changed since a version. */
export interface ModelState {
  readonly version: number;
  /** The checksum of that version. The server uses it to tell whether a copy is still one of its versions. */
  readonly checksum: string;
  /** The namespace URIs of the packages the project uses. */
  readonly packages: readonly string[];
  readonly elements: readonly ElementState[];
  /** The ids of elements that are gone. */
  readonly deleted: readonly string[];
}

export interface PackageDocument {
  readonly nsURI: string;
  readonly ecore: string;
}
