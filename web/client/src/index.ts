import {
  EPackage,
  generateUUID,
  keepUnknownDataTypesAsText,
  Resource,
  ResourceSet,
  type EObject,
  type EStructuralFeature,
} from "@emf-sapwood/core";
import { loadXmi } from "@emf-sapwood/xmi";
import { Copy } from "./apply.ts";
import { EditTracker } from "./edits.ts";
import { readEvents } from "./events.ts";
import {
  keyOf,
  type CopyStorage,
  type StoredBase,
  StoredCopy,
  type StoredEdits,
  type StoredProject,
  storedProjects,
} from "./storage.ts";
import type {
  CommitAnswer,
  CommitRequest,
  EditedElement,
  Edits,
  ElementState,
  MergeAnswer,
  MergeRequest,
  ModelState,
  PackageDocument,
  ProjectInfo,
} from "./protocol.ts";

export type { ProjectInfo } from "./protocol.ts";
export { CopyInUseError, type CopyStorage, IndexedDbStorage, type StoredProject } from "./storage.ts";

const NO_EDITS: Edits = { elements: [], deleted: [] };

/** How often an update starts again because the model was edited meanwhile. */
const MAX_UPDATES = 5;

/** The server refused a request, or didn't answer it. */
export class ServerError extends Error {
  /** The HTTP status, or 0 if there was no answer. */
  readonly status: number;

  constructor(status: number, message: string, options?: ErrorOptions) {
    super(message, options);
    this.name = "ServerError";
    this.status = status;
  }

  /** Whether the user has to log in again. */
  get sessionEnded(): boolean {
    return this.status === 401;
  }
}

/** The project uses a model that this program doesn't know, because one of them is older. */
export class UnknownModelError extends Error {
  readonly packages: readonly string[];

  constructor(packages: readonly string[]) {
    super(
      `This program doesn't know the model ${packages.join(", ")}. Load its latest version; ` +
        "if that doesn't help, it has to be updated for this project.",
    );
    this.name = "UnknownModelError";
    this.packages = packages;
  }
}

/** The project's model was replaced by another version while the copy had edits, which the server can't store now. */
export class ModelChangedError extends Error {
  constructor(options?: ErrorOptions) {
    super("The project has a newer version of its model, and the edits were made with the old one", options);
    this.name = "ModelChangedError";
  }
}

export interface ClientOptions {
  /** The address of the server's interface for web clients, such as `https://models.example.com`. */
  readonly url: string;
  /** Used instead of the global `fetch`. */
  readonly fetch?: typeof fetch;
  /** Keeps copies of the projects that are opened, so that they can be opened and edited without the server. */
  readonly storage?: CopyStorage;
}

export interface OpenOptions {
  /**
   * The model's packages, if the program was built for them, for example with generated classes. A project that uses
   * others is refused. Without this, the packages come from the server.
   */
  readonly packages?: readonly EPackage[];
  /** Whether to remember the version from the server beside the edits, which {@link Project.revertTo} needs. */
  readonly revertible?: boolean;
  /**
   * Whether to use and keep a stored copy, if the client has a storage. Without it, a project can be read while
   * another tab has its stored copy open.
   */
  readonly stored?: boolean;
  /**
   * Called when the browser couldn't store what came from the server, or a commit under way, for example because there
   * is no space. The copy goes on without that. {@link Project.save} says by itself that it failed.
   */
  readonly onStorageError?: (error: Error) => void;
}

export interface FollowOptions {
  /** Whether newer versions wait until `update` or `refresh` is called, even if the copy has no edits. */
  readonly hold?: boolean;
  /**
   * Called when there is a newer version that isn't shown yet, because the copy has edits. It comes with the next
   * commit, or when the edits are discarded.
   */
  readonly onWaiting?: () => void;
  /** Called after the copy was brought to a newer version. */
  readonly onChange?: (change: Change) => void;
  /** Called when the project was deleted on the server. The copy stays as it is. */
  readonly onDeleted?: () => void;
  /**
   * Called when something failed. Following goes on by itself, except after the session ended, the right to read was
   * taken away or the model is unknown.
   */
  readonly onError?: (error: Error, goesOn: boolean) => void;
}

export interface Change {
  readonly version: number;
  /** Whether the whole model was loaded again, so that all elements are new objects in a new resource. */
  readonly reloaded: boolean;
  /** Why the whole model was loaded again, unless the program asked for it. */
  readonly reason?: Error;
  /** The new and changed elements. */
  readonly elements: readonly EObject[];
  /** The ids of deleted elements. */
  readonly deleted: readonly string[];
}

/** What to do about elements that others changed, too. */
export interface UpdateOptions {
  /** Whether to change nothing if there are conflicts, so that the user can decide. */
  readonly ask?: boolean;
  /** The ids of the elements where the others win. The edits win everywhere else. */
  readonly theirs?: readonly string[];
  /** The ids of the elements where the edits win. With `ask`, only conflicts that aren't decided yet count. */
  readonly mine?: readonly string[];
}

/** Elements that are decided together, because the user and others changed the same. */
export interface Conflict {
  readonly ids: readonly string[];
  /** What differs, for the elements that the copy has. Empty unless the update was told to ask. */
  readonly elements: readonly ConflictingElement[];
}

export interface ConflictingElement {
  readonly element: EObject;
  /** Whether others deleted it. */
  readonly deleted: boolean;
  /** The features that both sides changed. The copy has the user's values. */
  readonly features: readonly ConflictingFeature[];
}

export interface ConflictingFeature {
  readonly feature: EStructuralFeature;
  /** The others' value, an array if there can be many. An element that the copy doesn't have is undefined. */
  readonly theirs: unknown;
}

export interface CommitOptions {
  /** Whether to fail with status 409 if there is a newer version, instead of merging. The edits are kept. */
  readonly onlyNewest?: boolean;
}

export interface Update {
  /** What changed, or null if the copy is the same as before. */
  readonly change: Change | null;
  /** What the user and others both changed. If the update was told to ask, this is what is left to decide. */
  readonly conflicts: readonly Conflict[];
}

/** The edits at some moment, for {@link Project.revertTo}. It is plain data. */
export interface KeptEdits extends Edits {
  /** The version the edits belong to. */
  readonly version: number;
}

export interface Commit {
  /**
   * What the copy got from the server together with the commit: the edits as they were stored, and what others
   * committed. It is null if the copy was edited while the commit was under way: then it still shows what it did, until
   * those edits are committed, too.
   */
  readonly change: Change | null;
  /** The ids of the elements where the edits took the place of what somebody else committed. */
  readonly overwritten: readonly string[];
}

/** Talks to one server for one user. The session is only kept in memory. */
export class EmfStoreClient {
  readonly #url: string;
  readonly #fetch: typeof fetch;
  readonly #storage: CopyStorage | null;
  readonly #infos = new Map<string, ProjectInfo>();
  #session: string | null = null;
  #user: string | null = null;

  constructor(options: ClientOptions) {
    this.#url = `${options.url.replace(/\/+$/, "")}/web/v1/`;
    this.#storage = options.storage ?? null;
    // a browser refuses to call its fetch as a method of another object
    const given = options.fetch ?? globalThis.fetch;
    this.#fetch = (input, init) => given(input, init);
  }

  /** @returns the name of the user */
  async logIn(user: string, password: string): Promise<string> {
    const answer = await this.request("login", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ user, password }),
    });
    const body = (await answer.json()) as { session: string; user: string };
    this.#session = body.session;
    this.#user = body.user;
    return body.user;
  }

  /** The user who logged in or was named, or null. */
  get user(): string | null {
    return this.#user;
  }

  /**
   * Names the user without a login, to open the user's stored copies while the server can't be reached. Use the name
   * that {@link logIn} gave. This proves nothing, so the server still asks for a login.
   */
  workAs(user: string): void {
    if (user !== this.#user) {
      this.#user = user;
      this.#session = null;
    }
  }

  /**
   * Forgets the session. The server keeps it until nobody uses it any more, because all programs of a user share one:
   * ending it would log out the user's desktop client, too.
   */
  forget(): void {
    this.#session = null;
  }

  async projects(): Promise<ProjectInfo[]> {
    const projects = (await (await this.request("projects")).json()) as ProjectInfo[];
    projects.forEach((each) => this.#infos.set(each.id, each));
    return projects;
  }

  /** The user's projects that have a stored copy. This needs no server. */
  async storedProjects(): Promise<StoredProject[]> {
    return this.#storage === null ? [] : storedProjects(this.#storage, this.#key());
  }

  /**
   * Deletes the stored copy of a project with its edits, which are lost then unless they were committed.
   *
   * @throws CopyInUseError if the project is open here or in another tab
   */
  async deleteStored(projectId: string): Promise<void> {
    if (this.#storage !== null) {
      const stored = await StoredCopy.open(this.#storage, this.#key(), projectId);
      try {
        await stored.clear();
      } finally {
        await stored.close();
      }
    }
  }

  #key(): string {
    if (this.#user === null) {
      throw new Error("Log in, or name the user of the stored copies");
    }
    return keyOf(this.#url, this.#user);
  }

  /**
   * Opens the stored copy of a project with its edits, which needs no server, or loads the newest version if there is
   * none. Call {@link Project.refresh} or {@link Project.follow} to bring a stored copy up to date.
   *
   * @throws CopyInUseError if another tab has the stored copy open
   */
  async open(projectId: string, options: OpenOptions = {}): Promise<Project> {
    if (this.#storage === null || options.stored === false) {
      const project = new Project(this, projectId, options, null);
      await project.reload();
      return project;
    }
    const stored = await StoredCopy.open(this.#storage, this.#key(), projectId);
    const project = new Project(this, projectId, { ...options, revertible: true }, stored);
    try {
      await project.start();
    } catch (error) {
      await stored.close();
      throw error;
    }
    return project;
  }

  /** @internal */
  async info(projectId: string): Promise<ProjectInfo> {
    if (!this.#infos.has(projectId)) {
      await this.projects();
    }
    return this.#infos.get(projectId) ?? { id: projectId, name: projectId, description: null, version: -1 };
  }

  /**
   * @internal
   * @param user whose request it is: edits that one user made must not be committed by another
   */
  async request(path: string, init: RequestInit = {}, user: string | null = this.#user): Promise<Response> {
    if (user !== this.#user) {
      throw new Error(`The project was opened by ${user}, and ${this.#user} is logged in now`);
    }
    const headers = new Headers(init.headers);
    if (this.#session !== null) {
      headers.set("Authorization", `Bearer ${this.#session}`);
    }
    let answer: Response;
    try {
      answer = await this.#fetch(this.#url + path, { ...init, headers, credentials: "omit" });
    } catch (error) {
      throw new ServerError(0, "The server can't be reached", { cause: error });
    }
    if (!answer.ok) {
      throw new ServerError(answer.status, await reason(answer));
    }
    return answer;
  }
}

async function reason(answer: Response): Promise<string> {
  const text = await answer.text().catch(() => "");
  try {
    const error = (JSON.parse(text) as { error?: unknown }).error;
    if (typeof error === "string") {
      return error;
    }
  } catch {
    // not from EMFStore itself, but for example from a proxy
  }
  return `The server answered ${answer.status} ${answer.statusText}`.trim();
}

/**
 * A copy of a project. A program edits it by changing the objects; new objects belong to the project once they are in
 * another element or in the resource. Edits stay here until they are committed. While there are any, the copy doesn't
 * change by itself.
 */
export class Project {
  readonly id: string;
  readonly #client: EmfStoreClient;
  readonly #options: OpenOptions;
  #set!: ResourceSet;
  #resource!: Resource;
  #copy!: Copy;
  #version = -1;
  #checksum = "";
  #tracker!: EditTracker;
  /** The edits that the server has, while the copy still is the version from before them. */
  #committed: Edits | null = null;
  /** A commit that the server may have stored without the answer coming through. */
  #unanswered: CommitRequest | null = null;
  /** The elements as the server has them, if this is remembered. */
  readonly #base = new Map<string, ElementState>();
  readonly #user: string | null;
  readonly #stored: StoredCopy | null;
  /** The same object until the version from the server changes. */
  #storedBase: StoredBase | null = null;
  #info: ProjectInfo | null = null;
  /** The edits that {@link save} kept, or that are being committed. */
  #saved: Edits = NO_EDITS;
  /** Whether what is stored doesn't know of a commit, so that it would bring committed edits back. */
  #isStoreBehind = false;
  /** The packages that came from the server, and the namespace URIs of all that the project uses. */
  #documents: readonly PackageDocument[] = [];
  #packages: readonly string[] = [];
  /** Whether the server was restarted, which it needs for another version of the model. */
  #mayHaveNewModel = false;
  #hasOldModel = false;
  readonly #following = new Set<AbortController>();
  #isClosed = false;
  readonly #listeners = new Set<() => void>();
  #busy: Promise<unknown> = Promise.resolve();

  /** @internal Use {@link EmfStoreClient.open}. */
  constructor(client: EmfStoreClient, id: string, options: OpenOptions, stored: StoredCopy | null) {
    this.#client = client;
    this.id = id;
    this.#options = options;
    this.#stored = stored;
    this.#user = client.user;
  }

  /** @internal Opens the stored copy, or loads the project if there is none. */
  start(): Promise<void> {
    return this.#oneAtATime(async () => {
      const stored = await this.#stored?.read();
      if (stored == null) {
        await this.#load();
        this.#info = await this.#client.info(this.id);
        await this.#storeIfPossible(false);
        return;
      }
      this.#info = stored.project;
      const hasEdits = stored.edits.elements.length + stored.edits.deleted.length > 0 || stored.unanswered !== null;
      try {
        await this.#restore(stored);
      } catch (error) {
        if (hasEdits) {
          throw error instanceof UnknownModelError ? new ModelChangedError({ cause: error }) : error;
        }
        // nothing is lost with it
        await this.#load(error instanceof Error ? error : new Error(String(error)));
        await this.#storeIfPossible(false);
      }
    });
  }

  async #restore(stored: StoredBase & StoredEdits): Promise<void> {
    const { state } = stored;
    const set = this.#newSet();
    await loadPackages(stored.documents, set);
    const unknown = state.packages.filter((each) => set.packageRegistry.getEPackage(each) === null);
    if (unknown.length > 0) {
      throw new UnknownModelError(unknown);
    }
    this.#begin(set, state, stored.documents);
    this.#storedBase = { state, documents: stored.documents };
    this.#committed = stored.committed;
    this.#unanswered = stored.unanswered;
    this.#saved = stored.edits;
    this.revertTo({ version: state.version, ...stored.edits });
    this.#mayHaveNewModel = true;
  }

  /**
   * Stores the edits, so that they are there when the project is opened again. This needs no server. A commit and an
   * update do it by themselves. The edits aren't there next time if this fails, for example because there is no space.
   */
  async save(): Promise<void> {
    if (this.#stored === null) {
      throw new Error("The project was opened without a storage");
    }
    this.#saved = this.#tracker.edits();
    await this.#store();
  }

  /** Ends following, and lets other tabs open the stored copy. Edits that weren't saved are lost. */
  async close(): Promise<void> {
    this.#following.forEach((each) => each.abort());
    await this.#busy;
    this.#isClosed = true;
    await this.#stored?.close();
  }

  async #store(): Promise<void> {
    if (this.#stored === null) {
      return;
    }
    this.#storedBase ??= {
      state: {
        version: this.#version,
        checksum: this.#checksum,
        packages: this.#packages,
        elements: [...this.#base.values()],
        deleted: [],
      },
      documents: this.#documents,
    };
    const base = this.#storedBase;
    const edits: StoredEdits = { edits: this.#saved, committed: this.#committed, unanswered: this.#unanswered };
    await this.#stored.write(base, edits, this.#info ?? { id: this.id, name: this.id, description: null, version: -1 });
    this.#isStoreBehind = false;
  }

  /**
   * Stores what an exchange with the server led to, which doesn't fail only because there is no space.
   *
   * @param isOver whether the edits that are stored must not come back
   * @returns whether it is stored
   */
  async #storeIfPossible(isOver: boolean): Promise<boolean> {
    this.#isStoreBehind ||= isOver;
    try {
      await this.#store();
      return true;
    } catch (error) {
      if (this.#isStoreBehind) {
        await this.#stored?.clear().catch(() => undefined);
      }
      const problem = error instanceof Error ? error : new Error(String(error));
      if (this.#options.onStorageError === undefined) {
        console.warn("The copy of the project couldn't be stored:", problem);
      } else {
        this.#options.onStorageError(problem);
      }
      return false;
    }
  }

  /** Whether edits can be saved, because the project was opened with a storage. */
  get isStored(): boolean {
    return this.#stored !== null;
  }

  /** The version of the copy. */
  get version(): number {
    return this.#version;
  }

  /** Holds the elements. Another one takes its place when the whole model is loaded again. */
  get resource(): Resource {
    return this.#resource;
  }

  /** The number of elements. */
  get size(): number {
    return this.#copy.size;
  }

  element(id: string): EObject | null {
    return this.#copy.element(id);
  }

  /** The id that all programs know the element by. */
  elementId(element: EObject): string | null {
    return this.#copy.id(element);
  }

  /** Whether there are edits that weren't committed, or whose commit wasn't confirmed. */
  get hasEdits(): boolean {
    return !this.#tracker.isEmpty;
  }

  /**
   * Calls a function after each edit, which must not change the model itself.
   *
   * @returns a function that ends this
   */
  onEdit(listener: () => void): () => void {
    this.#listeners.add(listener);
    return () => this.#listeners.delete(listener);
  }

  /**
   * Sends the edits. The server merges them with what others committed since; where both changed the same, the edits
   * win. Afterwards the copy is the newest version.
   *
   * If this fails, the edits are kept, and the next call sends them again. They are stored only once, even if the
   * server had stored them and only the answer was lost.
   *
   * @param message what the history says about the change
   * @param options whether to merge at all
   */
  commit(message = "", options: CommitOptions = {}): Promise<Commit> {
    return this.#oneAtATime(async () => {
      const overwritten = new Set<string>();
      if (this.#unanswered !== null) {
        const first = await this.#send(this.#unanswered);
        first.overwritten.forEach((each) => overwritten.add(each));
        if (first.change !== null) {
          return first;
        }
      }
      const edits = this.#tracker.edits();
      if (this.#committed === null && edits.elements.length === 0 && edits.deleted.length === 0) {
        this.#tracker.accept(() => undefined);
        await this.#forgetSaved();
        return { change: options.onlyNewest === true ? null : await this.#catchUp(), overwritten: [] };
      }
      const last = await this.#send({
        id: generateUUID(),
        version: this.#version,
        checksum: this.#checksum,
        message,
        ...edits,
        ...(this.#committed === null ? {} : { committed: this.#committed }),
        ...(options.onlyNewest === true ? { onlyNewest: true } : {}),
      });
      last.overwritten.forEach((each) => overwritten.add(each));
      return { change: last.change, overwritten: [...overwritten] };
    });
  }

  /**
   * Brings the copy to the newest version and keeps the edits, without committing them. Where others changed the same,
   * the edits win, unless the options say otherwise.
   *
   * With edits made while the server answers, it is asked again.
   */
  update(options: UpdateOptions = {}): Promise<Update> {
    return this.#oneAtATime(async () => {
      for (let attempt = 0; attempt < MAX_UPDATES; attempt++) {
        if (!this.hasEdits && this.#committed === null && this.#unanswered === null) {
          const change = await this.#catchUp();
          if (!this.hasEdits) {
            return { change, conflicts: [] };
          }
        }
        const revision = this.#tracker.revision;
        const answer = await this.#sendEdits<MergeAnswer>("merges", {
          version: this.#version,
          checksum: this.#checksum,
          ...this.#tracker.edits(),
          ...(this.#committed === null ? {} : { committed: this.#committed }),
          ...(this.#unanswered === null ? {} : { unanswered: this.#unanswered }),
          ...options,
        } satisfies MergeRequest);
        const { state, edits } = answer;
        if (state === undefined || edits === undefined) {
          return { change: null, conflicts: this.#conflicts(answer) };
        }
        await this.#knowPackages(state);
        if (revision === this.#tracker.revision) {
          const conflicts = answer.conflicts.map((ids) => ({ ids, elements: [] }));
          return { change: await this.#merge(state, edits), conflicts };
        }
      }
      throw new Error("The model is edited all the time. Update again when it rests.");
    });
  }

  #conflicts({ conflicts, theirs }: MergeAnswer): Conflict[] {
    const states = new Map(theirs?.elements.map((each) => [each.id, each]));
    const edits = new Map(this.#tracker.edits().elements.map((each) => [each.id, each]));
    return conflicts.map((ids) => {
      const elements: ConflictingElement[] = [];
      for (const id of ids) {
        const element = this.#copy.element(id);
        if (element === null || element.eResource() !== this.#resource) {
          continue;
        }
        const state = states.get(id);
        const features: ConflictingFeature[] = [];
        const edit = edits.get(id);
        for (const name of [...Object.keys(edit?.values ?? {}), ...(edit?.unset ?? [])]) {
          const feature = element.eClass().getEStructuralFeature(name);
          const base = this.#base.get(id);
          const [was, is, mine] = [base?.values[name], state?.values[name], edit?.values[name]].map((each) =>
            JSON.stringify(each),
          );
          if (state !== undefined && feature !== null && is !== mine && (base === undefined || is !== was)) {
            features.push({ feature, theirs: this.#copy.valueOf(element, feature, state) });
          }
        }
        elements.push({ element, deleted: theirs?.deleted.includes(id) ?? false, features });
      }
      return { ids, elements };
    });
  }

  /** After there are no edits left. */
  async #forgetSaved(): Promise<void> {
    if (this.#saved !== NO_EDITS) {
      this.#saved = NO_EDITS;
      await this.#storeIfPossible(true);
    }
  }

  /** The edits as they are now. The project has to be opened as revertible to go back to them. */
  keptEdits(): KeptEdits {
    return { version: this.#version, ...this.#tracker.edits() };
  }

  /**
   * Takes back what was edited since the edits were kept, or all edits. This needs no server, and is only possible while
   * the copy is still the same version.
   */
  revertTo(kept: KeptEdits | null): Change {
    if (this.#options.revertible !== true) {
      throw new Error("The project wasn't opened as revertible");
    }
    if (kept !== null && kept.version !== this.#version) {
      throw new Error(`The edits belong to version ${kept.version}, and the copy is version ${this.#version} now`);
    }
    const edits: Edits = kept ?? { elements: [], deleted: [] };
    const wanted = new Map<string, ElementState | null>();
    for (const id of this.#tracker.ids()) {
      wanted.set(id, this.#base.get(id) ?? null);
    }
    for (const { unset, isNew, ...each } of edits.elements) {
      const base = isNew === true ? undefined : this.#base.get(each.id);
      const values = { ...base?.values, ...each.values };
      unset?.forEach((name) => delete values[name]);
      wanted.set(each.id, { ...each, values });
    }
    edits.deleted.forEach((id) => wanted.set(id, null));
    const state = this.#stateOf(wanted);
    this.#tracker.replace(() => this.#copy.apply(state, edits.deleted), edits);
    return this.#describe(state, false);
  }

  #stateOf(wanted: ReadonlyMap<string, ElementState | null>): ModelState {
    return {
      version: this.#version,
      checksum: this.#checksum,
      packages: [],
      elements: [...wanted.values()].filter((each) => each !== null),
      deleted: [...wanted].filter(([, each]) => each === null).map(([id]) => id),
    };
  }

  /** Makes the copy the newest version with these edits. */
  async #merge(state: ModelState, edits: NonNullable<MergeAnswer["edits"]>): Promise<Change | null> {
    const wanted = new Map<string, ElementState | null>();
    const before = new Map<string, ElementState>();
    for (const each of state.elements) {
      wanted.set(each.id, each);
      before.set(each.id, each);
    }
    state.deleted.forEach((id) => wanted.set(id, null));
    edits.elements.forEach((each) => wanted.set(each.id, each));
    edits.deleted.forEach((id) => wanted.set(id, null));
    const left: Edits = {
      elements: edits.elements.map((each) => difference(before.get(each.id), each)).filter((each) => each !== null),
      deleted: edits.deleted.filter((id) => before.has(id)),
    };
    const merged = { ...this.#stateOf(wanted), version: state.version, checksum: state.checksum };
    const isSame = state.version === this.#version && this.#committed === null && this.#unanswered === null;
    try {
      this.#tracker.replace(() => this.#copy.apply(merged, left.deleted), left);
    } catch (error) {
      // the copy may be half changed now, so the edits go into a new one
      const reason = error instanceof Error ? error : new Error(String(error));
      const loaded = await this.#load(reason);
      if (this.#version !== state.version) {
        throw new Error("The edits couldn't be kept in the newest version", { cause: error });
      }
      this.#tracker.replace(() => this.#copy.apply(merged, left.deleted), left);
      this.#saved = left;
      await this.#storeIfPossible(false);
      return loaded;
    }
    this.#arrived(state);
    this.#saved = left;
    await this.#storeIfPossible(false);
    return isSame ? null : this.#describe(merged, false);
  }

  /** The copy has this version from the server now. */
  #arrived(state: ModelState): void {
    this.#committed = null;
    this.#unanswered = null;
    this.#version = state.version;
    this.#checksum = state.checksum;
    this.#packages = state.packages;
    this.#storedBase = null;
    this.#saved = NO_EDITS;
    if (this.#options.revertible === true) {
      for (const each of state.elements) {
        if (each.root === true && this.#base.get(each.id)?.root !== true) {
          // it comes after the others at the top, as in the resource
          this.#base.delete(each.id);
        }
        this.#base.set(each.id, each);
      }
      state.deleted.forEach((id) => this.#base.delete(id));
    }
  }

  /** Gives up all edits that weren't committed and brings the copy to the newest version. */
  discard(): Promise<Change | null> {
    return this.#oneAtATime(async () => {
      let state: ModelState;
      if (await this.#isOutdatedModel()) {
        return this.#loadAndStore(new ModelChangedError());
      }
      try {
        state = await this.#post<ModelState>("changes", {
          version: this.#version,
          checksum: this.#checksum,
          elements: this.#tracker.ids(),
        });
      } catch (error) {
        if (error instanceof ServerError && error.status === 410) {
          return this.#loadAndStore(error);
        }
        throw error;
      }
      this.#unanswered = null;
      await this.#knowPackages(state);
      const change = await this.#accept(state);
      await this.#storeIfPossible(true);
      return change;
    });
  }

  async #loadAndStore(reason?: Error, unlessEdited = false): Promise<Change | null> {
    const change = await this.#load(reason, unlessEdited);
    if (change !== null) {
      await this.#storeIfPossible(true);
    }
    return change;
  }

  /** Whether the server has another version of the model than the copy, which it can only get in a restart. */
  async #isOutdatedModel(): Promise<boolean> {
    if (this.#mayHaveNewModel) {
      const now = new Map((await this.#get<PackageDocument[]>("metamodel")).map((each) => [each.nsURI, each.ecore]));
      this.#hasOldModel ||=
        this.#packages.some((each) => !now.has(each)) ||
        this.#documents.some((each) => now.get(each.nsURI) !== each.ecore);
      this.#mayHaveNewModel = false;
    }
    return this.#hasOldModel;
  }

  /**
   * Brings the copy to the newest version. If the server can't say what changed, because it no longer has the history
   * or was restored from a backup, the whole model is loaded again.
   *
   * @returns what changed, or null if the copy was up to date or has edits, which have to be committed or discarded first
   */
  refresh(): Promise<Change | null> {
    return this.#oneAtATime(() => this.#catchUp());
  }

  async #isBehind(): Promise<boolean> {
    await this.#busy;
    if (await this.#isOutdatedModel()) {
      return true;
    }
    const { version, checksum } = await this.#get<{ version: number; checksum: string }>("version");
    return version !== this.#version || checksum !== this.#checksum;
  }

  async #catchUp(): Promise<Change | null> {
    if (this.hasEdits) {
      return null;
    }
    if (await this.#isOutdatedModel()) {
      return this.#loadAndStore(new ModelChangedError(), true);
    }
    let reason: Error | undefined;
    const state = await this.#get<ModelState>(
      `changes?since=${this.#version}&checksum=${encodeURIComponent(this.#checksum)}`,
    ).catch((error: unknown) => {
      if (error instanceof ServerError && error.status === 410) {
        reason = error;
        return null;
      }
      throw error;
    });
    if (state === null) {
      return this.#loadAndStore(reason, true);
    }
    if (state.version === this.#version) {
      return null;
    }
    await this.#knowPackages(state);
    // the program may have made edits meanwhile
    if (this.hasEdits) {
      return null;
    }
    const change = await this.#accept(state);
    await this.#storeIfPossible(false);
    return change;
  }

  /** Makes the copy what the server says, without edits. */
  async #accept(state: ModelState): Promise<Change | null> {
    try {
      this.#tracker.accept(() => this.#copy.apply(state));
    } catch (error) {
      // the copy may be half changed now
      return this.#load(error instanceof Error ? error : new Error(String(error)));
    }
    this.#arrived(state);
    return this.#describe(state, false);
  }

  async #send(request: CommitRequest): Promise<Commit> {
    const again = this.#unanswered === request;
    this.#unanswered = request;
    const revision = again ? -1 : this.#tracker.revision;
    if (!again && this.#stored !== null) {
      this.#saved = { elements: request.elements, deleted: request.deleted };
    }
    // with the id of the commit, which the server needs to recognize it if this program ends before the answer
    const isStored = await this.#storeIfPossible(false);
    let answer: CommitAnswer;
    try {
      answer = await this.#sendEdits<CommitAnswer>("commits", request);
    } catch (error) {
      if (error instanceof ServerError && error.status >= 400 && error.status < 500 && error.status !== 408) {
        // it was refused, so it isn't stored
        this.#unanswered = null;
        await this.#storeIfPossible(false);
      }
      throw error;
    }
    this.#unanswered = null;
    this.#committed = { elements: request.elements, deleted: request.deleted };
    await this.#knowPackages(answer.state);
    const isSame = again
      ? sameEdits(this.#tracker.edits(), this.#committed)
      : revision === this.#tracker.revision;
    const change = isSame ? await this.#accept(answer.state) : null;
    await this.#storeIfPossible(!isStored);
    return { change, overwritten: answer.overwritten };
  }

  /** Loads the whole model again, into new objects. Edits are lost. */
  reload(): Promise<Change> {
    return this.#oneAtATime(async () => (await this.#loadAndStore()) as Change);
  }

  /**
   * Keeps the copy up to date until the returned function is called. The server says when there is a new version.
   */
  follow(options: FollowOptions = {}): () => void {
    const stop = new AbortController();
    this.#following.add(stop);
    let connections = 0;
    const refresh = async (): Promise<void> => {
      if (options.hold !== true) {
        const change = await this.refresh();
        if (change !== null && !stop.signal.aborted) {
          options.onChange?.(change);
        }
      }
      if ((options.hold === true || this.hasEdits) && (await this.#isBehind()) && !stop.signal.aborted) {
        options.onWaiting?.();
      }
    };
    void readEvents({
      open: (signal) =>
        this.#client.request(`projects/${encodeURIComponent(this.id)}/events`, { signal }, this.#user),
      signal: stop.signal,
      // a version may have come before the server began to tell
      onOpen: () => {
        // the server may have been restarted in between
        this.#mayHaveNewModel ||= connections++ > 0;
        return refresh();
      },
      onVersion: refresh,
      onDeleted: () => options.onDeleted?.(),
      onError: (error) => {
        const refused = error instanceof ServerError && [401, 403, 404].includes(error.status);
        const goesOn = !refused && !(error instanceof UnknownModelError);
        options.onError?.(error, goesOn);
        return goesOn;
      },
    }).finally(() => this.#following.delete(stop));
    return () => stop.abort();
  }

  #oneAtATime<T>(task: () => Promise<T>): Promise<T> {
    const result = this.#busy.then(() => {
      if (this.#isClosed) {
        throw new Error("The project is closed");
      }
      return task();
    });
    this.#busy = result.catch(() => undefined);
    return result;
  }

  async #get<T>(what: string): Promise<T> {
    return (await this.#request(what)).json() as Promise<T>;
  }

  async #post<T>(what: string, body: unknown): Promise<T> {
    const answer = await this.#request(what, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    return answer.json() as Promise<T>;
  }

  async #request(what: string, init?: RequestInit): Promise<Response> {
    try {
      return await this.#client.request(`projects/${encodeURIComponent(this.id)}/${what}`, init, this.#user);
    } catch (error) {
      if (error instanceof ServerError && (error.status === 0 || error.sessionEnded)) {
        // so it does after a restart
        this.#mayHaveNewModel = true;
      }
      throw error;
    }
  }

  async #sendEdits<T>(what: string, request: CommitRequest | MergeRequest): Promise<T> {
    try {
      return await this.#post<T>(what, request);
    } catch (error) {
      if (error instanceof ServerError && error.status === 422) {
        this.#hasOldModel = true;
        throw new ModelChangedError({ cause: error });
      }
      throw error;
    }
  }

  #newSet(): ResourceSet {
    const set = new ResourceSet();
    for (const each of this.#options.packages ?? []) {
      register(set, each);
    }
    return set;
  }

  /** @param unlessEdited whether edits made meanwhile are worth more than the new copy */
  async #load(reason?: Error, unlessEdited = false): Promise<Change | null> {
    const state = await this.#get<ModelState>("model");
    // the old copy stays in use if this fails
    const set = this.#newSet();
    const documents = await this.#loadUnknown(state, set);
    if (unlessEdited && this.hasEdits) {
      return null;
    }
    this.#begin(set, state, documents);
    return this.#describe(state, true, reason);
  }

  /** Starts a new copy with new objects and no edits. */
  #begin(set: ResourceSet, state: ModelState, documents: readonly PackageDocument[]): void {
    const resource = set.createResource(`emfstore:/${encodeURIComponent(this.id)}`);
    const copy = new Copy(resource, set.packageRegistry);
    copy.apply(state);
    this.#unanswered = null;
    this.#base.clear();
    this.#tracker = new EditTracker(copy, resource, () => this.#listeners.forEach((each) => each()));
    this.#set = set;
    this.#resource = resource;
    this.#copy = copy;
    this.#documents = documents;
    this.#hasOldModel = false;
    this.#arrived(state);
  }

  async #knowPackages(state: ModelState): Promise<void> {
    this.#documents = [...this.#documents, ...(await this.#loadUnknown(state, this.#set))];
  }

  /** @returns the packages that came from the server */
  async #loadUnknown(state: ModelState, set: ResourceSet): Promise<readonly PackageDocument[]> {
    const unknown = (): string[] => state.packages.filter((each) => set.packageRegistry.getEPackage(each) === null);
    let loaded: readonly PackageDocument[] = [];
    if (unknown().length > 0 && this.#options.packages === undefined) {
      const documents = await this.#get<PackageDocument[]>("metamodel");
      loaded = documents.filter((each) => set.packageRegistry.getEPackage(each.nsURI) === null);
      await loadPackages(loaded, set);
    }
    if (unknown().length > 0) {
      throw new UnknownModelError(unknown());
    }
    return loaded;
  }

  #describe(state: ModelState, reloaded: boolean, reason?: Error): Change {
    return {
      version: state.version,
      reloaded,
      elements: state.elements.map((each) => this.#copy.element(each.id) as EObject),
      deleted: state.deleted,
      ...(reason === undefined ? {} : { reason }),
    };
  }
}

/** What an element has that the server's doesn't, or null if there is nothing. */
function difference(before: ElementState | undefined, after: ElementState): EditedElement | null {
  if (before === undefined) {
    return { ...after, isNew: true };
  }
  const values = Object.fromEntries(
    Object.entries(after.values).filter(([name, each]) => JSON.stringify(each) !== JSON.stringify(before.values[name])),
  );
  const unset = Object.keys(before.values).filter((name) => !(name in after.values));
  const isSame = Object.keys(values).length === 0 && unset.length === 0 && before.root === after.root;
  return isSame ? null : { ...after, values, unset };
}

function sameEdits(one: Edits, other: Edits): boolean {
  return JSON.stringify([one.elements, one.deleted]) === JSON.stringify([other.elements, other.deleted]);
}

function register(set: ResourceSet, ePackage: EPackage): void {
  set.packageRegistry.register(ePackage);
  for (const each of ePackage.eSubpackages) {
    register(set, each);
  }
}

async function loadPackages(documents: readonly PackageDocument[], set: ResourceSet): Promise<void> {
  const loaded: EPackage[] = [];
  for (const each of documents) {
    if (set.packageRegistry.getEPackage(each.nsURI) === null) {
      const resource = set.createResource(each.nsURI);
      loadXmi(resource, each.ecore);
      loaded.push(resource.contents.get(0) as EPackage);
    }
  }
  // before they are registered, because a registered package can't change any more
  for (const each of loaded) {
    await set.resolveAll(each);
    // values of types that only Java knows can still be shown
    keepUnknownDataTypesAsText(each);
  }
  for (const each of loaded) {
    register(set, each);
  }
}
