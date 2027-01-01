// What the server and the client send each other. docs/web-clients.md describes the requests.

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

/** What an edited element has now. */
export interface EditedElement extends ElementState {
  /** The changed features that have no value any more. Those that didn't change are named nowhere. */
  readonly unset?: readonly string[];
  /** Whether the client added the element. The server finds out by itself. */
  readonly isNew?: boolean;
}

export interface Edits {
  readonly elements: readonly EditedElement[];
  readonly deleted: readonly string[];
}

export interface CommitRequest extends Edits {
  /** Chosen by the client. The server stores a commit with the same id only once. */
  readonly id: string;
  /** The version the client has, without its edits. */
  readonly version: number;
  readonly checksum: string;
  readonly message: string;
  /** Those of the edits that were committed before. The client still has the old version if it was edited meanwhile. */
  readonly committed?: Edits;
  /** Whether to refuse the commit with status 409 if there is a newer version. */
  readonly onlyNewest?: boolean;
}

/** Edits to merge with what others committed, without storing them. */
export interface MergeRequest extends Edits {
  readonly version: number;
  readonly checksum: string;
  readonly committed?: Edits;
  /** A commit without an answer. If the server stored it, its edits count as committed. */
  readonly unanswered?: CommitRequest;
  /** Whether to answer with the conflicts alone if there are any. */
  readonly ask?: boolean;
  /** The ids of the elements where others win. The edits win everywhere else. */
  readonly theirs?: readonly string[];
  /** The ids of the elements where the edits win, which aren't asked about. */
  readonly mine?: readonly string[];
}

export interface MergeAnswer {
  /** The ids of the elements that are decided together, for each conflict. */
  readonly conflicts: readonly (readonly string[])[];
  /** The elements of the conflicts as they are in the newest version. Only there if there is something to decide. */
  readonly theirs?: { readonly elements: readonly ElementState[]; readonly deleted: readonly string[] };
  /** The newest version, of the elements that changed on either side. Missing if there is something to decide. */
  readonly state?: ModelState;
  /** The same elements where the edits still make a difference, with the edits. */
  readonly edits?: { readonly elements: readonly ElementState[]; readonly deleted: readonly string[] };
}

export interface CommitAnswer {
  /** The ids of the elements where the edits took the place of what somebody else committed. */
  readonly overwritten: readonly string[];
  readonly state: ModelState;
}
