import type { CommitRequest, Edits, ModelState, PackageDocument, ProjectInfo } from "./protocol.ts";

/** Where copies of projects outlive the program. All values are plain data. */
export interface CopyStorage {
  /** @returns the value, or undefined if there is none */
  get(key: string): Promise<unknown>;
  /** The keys that start with a text. */
  keys(prefix: string): Promise<string[]>;
  /** Stores all of the values or, if that fails, none. A value that is undefined is deleted. */
  put(values: ReadonlyMap<string, unknown>): Promise<void>;
  /**
   * Keeps other programs, such as other tabs of the browser, from using a copy.
   *
   * @returns a function that ends this, or null if another program uses the copy. It also has to end with the program
   */
  lock(name: string): Promise<(() => void) | null>;
}

/** Another program, such as another tab of the browser, has the stored copy open. */
export class CopyInUseError extends Error {
  constructor() {
    super("The stored copy of the project is open in another window");
    this.name = "CopyInUseError";
  }
}

const VALUES = "values";

/** Keeps copies in the browser's IndexedDB. */
export class IndexedDbStorage implements CopyStorage {
  readonly #name: string;
  #database: Promise<IDBDatabase> | null = null;

  /** @param name the name of the database, if one site has several programs that must not share copies */
  constructor(name = "emfstore") {
    this.#name = name;
  }

  async get(key: string): Promise<unknown> {
    return this.#run("readonly", (values) => values.get(key));
  }

  async keys(prefix: string): Promise<string[]> {
    const range = IDBKeyRange.bound(prefix, `${prefix}\uffff`);
    return (await this.#run("readonly", (values) => values.getAllKeys(range))) as string[];
  }

  async put(entries: ReadonlyMap<string, unknown>): Promise<void> {
    await this.#run("readwrite", (values) => {
      for (const [key, value] of entries) {
        if (value === undefined) {
          values.delete(key);
        } else {
          values.put(value, key);
        }
      }
      return null;
    });
  }

  async lock(name: string): Promise<(() => void) | null> {
    if (globalThis.navigator?.locks === undefined) {
      // without it, two tabs could overwrite each other's edits
      throw new Error("The browser can only keep copies for pages that were loaded with HTTPS");
    }
    return new Promise((resolve, reject) => {
      navigator.locks
        .request(`${this.#name}:${name}`, { ifAvailable: true }, (lock) => {
          if (lock === null) {
            resolve(null);
            return undefined;
          }
          // the browser holds the lock until this promise ends, or the page does
          return new Promise<void>((release) => resolve(release));
        })
        .catch(reject);
    });
  }

  async #run<T>(mode: IDBTransactionMode, work: (values: IDBObjectStore) => IDBRequest<T> | null): Promise<T | undefined> {
    const database = await this.#open();
    return new Promise((resolve, reject) => {
      // edits must outlive a power failure, too
      const transaction = database.transaction(VALUES, mode, mode === "readwrite" ? { durability: "strict" } : {});
      const failed = (): void => reject(transaction.error ?? new Error("The browser didn't keep the data"));
      transaction.onabort = failed;
      transaction.onerror = failed;
      try {
        const request = work(transaction.objectStore(VALUES));
        transaction.oncomplete = () => resolve(request?.result);
      } catch (error) {
        transaction.abort();
        reject(error);
      }
    });
  }

  #open(): Promise<IDBDatabase> {
    this.#database ??= new Promise<IDBDatabase>((resolve, reject) => {
      const request = indexedDB.open(this.#name, 1);
      request.onupgradeneeded = () => request.result.createObjectStore(VALUES);
      request.onerror = () => reject(request.error);
      request.onsuccess = () => {
        const database = request.result;
        const close = (): void => {
          database.close();
          this.#database = null;
        };
        // another program wants to delete or change the database, or the browser closed it
        database.onversionchange = close;
        database.onclose = close;
        resolve(database);
      };
    }).catch((error: unknown) => {
      this.#database = null;
      throw error;
    });
    return this.#database;
  }
}

/** Changes when older programs can't read what is stored any more. */
const FORMAT = 1;

/** The version from the server, without edits. */
export interface StoredBase {
  readonly state: ModelState;
  /** The packages that came from the server. */
  readonly documents: readonly PackageDocument[];
}

export interface StoredEdits {
  readonly edits: Edits;
  readonly committed: Edits | null;
  readonly unanswered: CommitRequest | null;
}

/** A project that can be opened without the server. */
export interface StoredProject extends ProjectInfo {
  /** The version of the copy. */
  readonly version: number;
  /** Whether it has edits that the server may not have. */
  readonly hasEdits: boolean;
  /** When something was stored last, in milliseconds since 1970. */
  readonly savedAt: number;
}

/** The start of the keys of a user's copies of projects from a server. Another user doesn't find them. */
export function keyOf(url: string, user: string): string {
  return `${encodeURIComponent(url)}/${encodeURIComponent(user)}/`;
}

export async function storedProjects(storage: CopyStorage, key: string): Promise<StoredProject[]> {
  const found = (await storage.keys(key)).filter((each) => each.endsWith("/info"));
  const values = await Promise.all(found.map((each) => storage.get(each)));
  return values.filter((each) => each !== undefined) as StoredProject[];
}

/** What is stored of one project. */
export class StoredCopy {
  readonly #storage: CopyStorage;
  readonly #key: string;
  #release: (() => void) | null;
  /** The base that is stored, if this program stored it. */
  #base: StoredBase | null = null;
  #writing: Promise<unknown> = Promise.resolve();

  private constructor(storage: CopyStorage, key: string, release: () => void) {
    this.#storage = storage;
    this.#key = key;
    this.#release = release;
  }

  /** @throws CopyInUseError if another program has it open */
  static async open(storage: CopyStorage, userKey: string, projectId: string): Promise<StoredCopy> {
    const key = `${userKey}${encodeURIComponent(projectId)}/`;
    const release = await storage.lock(key);
    if (release === null) {
      throw new CopyInUseError();
    }
    return new StoredCopy(storage, key, release);
  }

  async read(): Promise<(StoredBase & StoredEdits & { readonly project: ProjectInfo }) | null> {
    const base = (await this.#storage.get(`${this.#key}base`)) as (StoredBase & { format: number }) | undefined;
    const edits = (await this.#storage.get(`${this.#key}edits`)) as StoredEdits | undefined;
    const project = (await this.#storage.get(`${this.#key}info`)) as StoredProject | undefined;
    if (base === undefined || edits === undefined || project === undefined) {
      return null;
    }
    if (base.format !== FORMAT) {
      throw new Error("The stored copy of the project was made by a newer version of this program");
    }
    const { id, name, description, version } = project;
    return { state: base.state, documents: base.documents, ...edits, project: { id, name, description, version } };
  }

  /** The base is only written if it isn't the one that is stored. */
  write(base: StoredBase, edits: StoredEdits, project: ProjectInfo): Promise<void> {
    return this.#inTurn(async () => {
      const count = edits.edits.elements.length + edits.edits.deleted.length;
      const info: StoredProject = {
        ...project,
        version: base.state.version,
        hasEdits: count > 0 || edits.unanswered !== null,
        savedAt: Date.now(),
      };
      const values = new Map<string, unknown>([
        [`${this.#key}edits`, edits],
        [`${this.#key}info`, info],
      ]);
      if (this.#base !== base) {
        values.set(`${this.#key}base`, { format: FORMAT, ...base });
      }
      await this.#storage.put(values);
      this.#base = base;
    });
  }

  clear(): Promise<void> {
    return this.#inTurn(async () => {
      await this.#storage.put(new Map(["base", "edits", "info"].map((each) => [this.#key + each, undefined])));
      this.#base = null;
    });
  }

  /** Lets other programs use it, after everything was written. */
  async close(): Promise<void> {
    await this.#writing;
    this.#release?.();
    this.#release = null;
  }

  #inTurn(write: () => Promise<void>): Promise<void> {
    const result = this.#writing.then(write);
    this.#writing = result.catch(() => undefined);
    return result;
  }
}
