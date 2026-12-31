import { EPackage, generateUUID, keepUnknownDataTypesAsText, Resource, ResourceSet, type EObject } from "@emf-sapwood/core";
import { loadXmi } from "@emf-sapwood/xmi";
import { Copy } from "./apply.ts";
import { EditTracker } from "./edits.ts";
import { readEvents } from "./events.ts";
import type { CommitAnswer, CommitRequest, Edits, ModelState, PackageDocument, ProjectInfo } from "./protocol.ts";

export type { ProjectInfo } from "./protocol.ts";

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

export interface ClientOptions {
  /** The address of the server's interface for web clients, such as `https://models.example.com`. */
  readonly url: string;
  /** Used instead of the global `fetch`. */
  readonly fetch?: typeof fetch;
}

export interface OpenOptions {
  /**
   * The model's packages, if the program was built for them, for example with generated classes. A project that uses
   * others is refused. Without this, the packages come from the server.
   */
  readonly packages?: readonly EPackage[];
}

export interface FollowOptions {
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
  #session: string | null = null;

  constructor(options: ClientOptions) {
    this.#url = `${options.url.replace(/\/+$/, "")}/web/v1/`;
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
    return body.user;
  }

  /**
   * Forgets the session. The server keeps it until nobody uses it any more, because all programs of a user share one:
   * ending it would log out the user's desktop client, too.
   */
  forget(): void {
    this.#session = null;
  }

  async projects(): Promise<ProjectInfo[]> {
    return (await this.request("projects")).json() as Promise<ProjectInfo[]>;
  }

  /** Loads the newest version of a project. */
  async open(projectId: string, options: OpenOptions = {}): Promise<Project> {
    const project = new Project(this, projectId, options);
    await project.reload();
    return project;
  }

  /** @internal */
  async request(path: string, init: RequestInit = {}): Promise<Response> {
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
  readonly #listeners = new Set<() => void>();
  #busy: Promise<unknown> = Promise.resolve();

  /** @internal Use {@link EmfStoreClient.open}. */
  constructor(client: EmfStoreClient, id: string, options: OpenOptions) {
    this.#client = client;
    this.id = id;
    this.#options = options;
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
   */
  commit(message = ""): Promise<Commit> {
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
        return { change: await this.#catchUp(), overwritten: [] };
      }
      const last = await this.#send({
        id: generateUUID(),
        version: this.#version,
        checksum: this.#checksum,
        message,
        ...edits,
        ...(this.#committed === null ? {} : { committed: this.#committed }),
      });
      last.overwritten.forEach((each) => overwritten.add(each));
      return { change: last.change, overwritten: [...overwritten] };
    });
  }

  /** Gives up all edits that weren't committed and brings the copy to the newest version. */
  discard(): Promise<Change | null> {
    return this.#oneAtATime(async () => {
      let state: ModelState;
      try {
        state = await this.#post<ModelState>("changes", {
          version: this.#version,
          checksum: this.#checksum,
          elements: this.#tracker.ids(),
        });
      } catch (error) {
        if (error instanceof ServerError && error.status === 410) {
          return this.#load(error);
        }
        throw error;
      }
      this.#unanswered = null;
      await this.#knowPackages(state);
      return this.#accept(state);
    });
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

  async #catchUp(): Promise<Change | null> {
    if (this.hasEdits) {
      return null;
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
      return this.#load(reason, true);
    }
    if (state.version === this.#version) {
      return null;
    }
    await this.#knowPackages(state);
    // the program may have made edits meanwhile
    return this.hasEdits ? null : this.#accept(state);
  }

  /** Makes the copy what the server says, without edits. */
  async #accept(state: ModelState): Promise<Change | null> {
    try {
      this.#tracker.accept(() => this.#copy.apply(state));
    } catch (error) {
      // the copy may be half changed now
      return this.#load(error instanceof Error ? error : new Error(String(error)));
    }
    this.#committed = null;
    this.#version = state.version;
    this.#checksum = state.checksum;
    return this.#describe(state, false);
  }

  async #send(request: CommitRequest): Promise<Commit> {
    const again = this.#unanswered === request;
    this.#unanswered = request;
    const revision = again ? -1 : this.#tracker.revision;
    let answer: CommitAnswer;
    try {
      answer = await this.#post<CommitAnswer>("commits", request);
    } catch (error) {
      if (error instanceof ServerError && error.status >= 400 && error.status < 500 && error.status !== 408) {
        // it was refused, so it isn't stored
        this.#unanswered = null;
      }
      throw error;
    }
    this.#unanswered = null;
    this.#committed = { elements: request.elements, deleted: request.deleted };
    await this.#knowPackages(answer.state);
    const isSame = again
      ? sameEdits(this.#tracker.edits(), this.#committed)
      : revision === this.#tracker.revision;
    return { change: isSame ? await this.#accept(answer.state) : null, overwritten: answer.overwritten };
  }

  /** Loads the whole model again, into new objects. Edits are lost. */
  reload(): Promise<Change> {
    return this.#oneAtATime(async () => (await this.#load()) as Change);
  }

  /**
   * Keeps the copy up to date until the returned function is called. The server says when there is a new version.
   */
  follow(options: FollowOptions = {}): () => void {
    const stop = new AbortController();
    const refresh = async (): Promise<void> => {
      const change = await this.refresh();
      if (change !== null && !stop.signal.aborted) {
        options.onChange?.(change);
      }
    };
    const newVersion = async (): Promise<void> => {
      await refresh();
      if (this.hasEdits && !stop.signal.aborted) {
        options.onWaiting?.();
      }
    };
    void readEvents({
      open: (signal) => this.#client.request(`projects/${encodeURIComponent(this.id)}/events`, { signal }),
      signal: stop.signal,
      // a version may have come before the server began to tell
      onOpen: refresh,
      onVersion: newVersion,
      onDeleted: () => options.onDeleted?.(),
      onError: (error) => {
        const refused = error instanceof ServerError && [401, 403, 404].includes(error.status);
        const goesOn = !refused && !(error instanceof UnknownModelError);
        options.onError?.(error, goesOn);
        return goesOn;
      },
    });
    return () => stop.abort();
  }

  #oneAtATime<T>(task: () => Promise<T>): Promise<T> {
    const result = this.#busy.then(task);
    this.#busy = result.catch(() => undefined);
    return result;
  }

  async #get<T>(what: string): Promise<T> {
    const answer = await this.#client.request(`projects/${encodeURIComponent(this.id)}/${what}`);
    return answer.json() as Promise<T>;
  }

  async #post<T>(what: string, body: unknown): Promise<T> {
    const answer = await this.#client.request(`projects/${encodeURIComponent(this.id)}/${what}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    return answer.json() as Promise<T>;
  }

  /** @param unlessEdited whether edits made meanwhile are worth more than the new copy */
  async #load(reason?: Error, unlessEdited = false): Promise<Change | null> {
    const state = await this.#get<ModelState>("model");
    // the old copy stays in use if this fails
    const set = new ResourceSet();
    for (const each of this.#options.packages ?? []) {
      register(set, each);
    }
    await this.#knowPackages(state, set);
    const resource = set.createResource(`emfstore:/${encodeURIComponent(this.id)}`);
    const copy = new Copy(resource, set.packageRegistry);
    copy.apply(state);
    if (unlessEdited && this.hasEdits) {
      return null;
    }
    this.#committed = null;
    this.#unanswered = null;
    this.#tracker = new EditTracker(copy, resource, () => this.#listeners.forEach((each) => each()));
    this.#set = set;
    this.#resource = resource;
    this.#copy = copy;
    this.#version = state.version;
    this.#checksum = state.checksum;
    return this.#describe(state, true, reason);
  }

  async #knowPackages(state: ModelState, set: ResourceSet = this.#set): Promise<void> {
    const unknown = (): string[] => state.packages.filter((each) => set.packageRegistry.getEPackage(each) === null);
    if (unknown().length > 0 && this.#options.packages === undefined) {
      await loadPackages(await this.#get<PackageDocument[]>("metamodel"), set);
    }
    if (unknown().length > 0) {
      throw new UnknownModelError(unknown());
    }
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
