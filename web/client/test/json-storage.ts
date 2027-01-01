import type { CopyStorage } from "../src/index.ts";

/** Keeps copies in memory as text, so that only plain data survives, like in a browser's database. */
export class JsonStorage implements CopyStorage {
  readonly values = new Map<string, string>();
  readonly #locks = new Set<string>();
  /** The names of the values of each write. */
  readonly writes: string[][] = [];
  isFull = false;

  async get(key: string): Promise<unknown> {
    const text = this.values.get(key);
    return text === undefined ? undefined : JSON.parse(text);
  }

  async keys(prefix: string): Promise<string[]> {
    return [...this.values.keys()].filter((each) => each.startsWith(prefix));
  }

  async put(entries: ReadonlyMap<string, unknown>): Promise<void> {
    await Promise.resolve();
    if (this.isFull && [...entries.values()].some((each) => each !== undefined)) {
      throw new Error("No space");
    }
    this.writes.push([...entries.keys()].map((each) => each.replace(/.*\//, "")));
    for (const [key, value] of entries) {
      if (value === undefined) {
        this.values.delete(key);
      } else {
        this.values.set(key, JSON.stringify(value));
      }
    }
  }

  async lock(name: string): Promise<(() => void) | null> {
    if (this.#locks.has(name)) {
      return null;
    }
    this.#locks.add(name);
    return () => this.#locks.delete(name);
  }

  /** What is left when all programs end without closing anything. */
  afterCrash(): JsonStorage {
    const result = new JsonStorage();
    this.values.forEach((value, key) => result.values.set(key, value));
    return result;
  }
}
