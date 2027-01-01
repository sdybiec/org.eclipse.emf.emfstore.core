import assert from "node:assert/strict";
import { test } from "node:test";
import { create, type EList, type EObject } from "@emf-sapwood/core";
import { CopyInUseError, EmfStoreClient, ModelChangedError, type Project, ServerError } from "../src/index.ts";
import type { ElementState, ModelState } from "../src/protocol.ts";
import { JsonStorage } from "./json-storage.ts";

const NS = "http://example.com/books";

function metamodel(namespace = NS, more = ""): { nsURI: string; ecore: string }[] {
  return [{
    nsURI: namespace,
    ecore: `<?xml version="1.0" encoding="UTF-8"?>
<ecore:EPackage xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore" name="books" nsURI="${namespace}" nsPrefix="books">
  <eClassifiers xsi:type="ecore:EClass" name="Shelf">
    <eStructuralFeatures xsi:type="ecore:EReference" name="books" upperBound="-1" eType="#//Book" containment="true"/>
  </eClassifiers>
  <eClassifiers xsi:type="ecore:EClass" name="Book">
    <eStructuralFeatures xsi:type="ecore:EAttribute" name="title" eType="ecore:EDataType http://www.eclipse.org/emf/2002/Ecore#//EString"/>${more}
  </eClassifiers>
</ecore:EPackage>`,
  }];
}

function state(version: number, elements: ElementState[], namespace = NS): ModelState {
  const named = elements.map((each) => ({ ...each, class: each.class.replace(NS, namespace) }));
  return { version, checksum: String(version), packages: [namespace], elements: named, deleted: [] };
}

const book = (id: string, title: string): ElementState => ({ id, class: `${NS}#//Book`, values: { title } });
const shelf = (...books: string[]): ElementState => ({ id: "s", class: `${NS}#//Shelf`, root: true, values: { books } });
const START = [shelf("a", "b"), book("a", "A"), book("b", "B")];

/** A server whose answers a test changes, and programs that share a storage. */
class Scene {
  storage = new JsonStorage();
  isOnline = true;
  readonly asked: string[] = [];
  readonly sent: any[] = [];
  user = "alice";
  answers: Record<string, unknown> = {
    projects: [{ id: "p", name: "Library", description: null, version: 1 }],
    model: state(1, START),
    metamodel: metamodel(),
    version: { version: 1, checksum: "1" },
    changes: state(1, []),
  };

  /** Starts a program, as a page that is loaded. */
  client(): EmfStoreClient {
    return new EmfStoreClient({
      url: "https://server",
      storage: this.storage,
      fetch: (async (input: RequestInfo | URL, init?: RequestInit) => {
        if (!this.isOnline) {
          throw new TypeError("no connection");
        }
        const path = String(input).replace("https://server/web/v1/", "").replace("projects/p/", "").replace(/\?.*/, "");
        this.asked.push(path);
        if (path === "login") {
          return Response.json({ session: "1", user: this.user });
        }
        if (init?.method === "POST") {
          this.sent.push(JSON.parse(String(init.body)));
        }
        const answer = this.answers[path];
        const value = typeof answer === "function" ? answer(this.sent.at(-1)) : answer;
        return value instanceof Response ? value : Response.json(value);
      }) as typeof fetch,
    });
  }

  async open(): Promise<Project> {
    const client = this.client();
    await client.logIn(this.user, "");
    return client.open("p");
  }

  /** The program ends as in a crash, and starts without a connection. */
  async reopen(): Promise<Project> {
    this.storage = this.storage.afterCrash();
    this.isOnline = false;
    const client = this.client();
    client.workAs(this.user);
    return client.open("p");
  }
}

const title = (project: Project, id: string): unknown => project.element(id)?.eGet("title");

test("saved edits are there when the project is opened without a connection, and can be committed later", async () => {
  const scene = new Scene();
  let project = await scene.open();
  const s = project.element("s") as EObject;
  const books = s.eGet("books") as EList<EObject>;
  project.element("a")?.eSet("title", "mine");
  books.remove(project.element("b") as EObject);
  const added = create((project.element("a") as EObject).eClass());
  books.add(added);
  added.eSet("title", "new");
  const id = project.elementId(added) as string;
  await project.save();
  project.element("a")?.eSet("title", "not saved");

  project = await scene.reopen();
  assert.equal(project.version, 1);
  assert.equal(project.hasEdits, true);
  assert.equal(title(project, "a"), "mine");
  assert.equal(title(project, id), "new");
  assert.equal(project.element("b")?.eResource(), null);
  await assert.rejects(project.commit("why"), (error) => error instanceof ServerError && error.status === 0);

  scene.isOnline = true;
  scene.answers["commits"] = (request: any) => ({ overwritten: [], state: { ...state(2, request.elements), deleted: ["b"] } });
  await project.commit("again");
  assert.deepEqual(scene.sent.at(-1).deleted, ["b"]);
  assert.equal(project.version, 2);
  assert.equal(project.hasEdits, false);

  project = await scene.reopen();
  assert.equal(project.version, 2);
  assert.equal(project.hasEdits, false);
  assert.equal(title(project, "a"), "mine");
  assert.equal(project.element("b"), null);
});

test("a commit that the program didn't outlive is sent again with its id", async () => {
  const scene = new Scene();
  let project = await scene.open();
  project.element("a")?.eSet("title", "mine");
  const commits: unknown[] = [];
  scene.answers["commits"] = (request: any) => {
    commits.push(request.id);
    if (commits.length === 1) {
      throw new TypeError("connection lost");
    }
    return { overwritten: [], state: state(2, request.elements) };
  };
  await assert.rejects(project.commit("why"));
  project = await scene.reopen();
  scene.isOnline = true;
  await project.commit();
  assert.equal(commits[1], commits[0]);
  assert.equal(scene.sent[1].message, "why");
  assert.equal(project.hasEdits, false);
});

test("the server's version is stored only when it changes", async () => {
  const scene = new Scene();
  const project = await scene.open();
  project.element("a")?.eSet("title", "mine");
  await project.save();
  assert.deepEqual(scene.storage.writes, [["edits", "info", "base"], ["edits", "info"]]);
});

test("the stored projects are listed without a connection, for their user only", async () => {
  const scene = new Scene();
  const project = await scene.open();
  project.element("a")?.eSet("title", "mine");
  await project.save();
  await project.close();
  scene.isOnline = false;
  const client = scene.client();
  await assert.rejects(client.storedProjects(), /Log in/);
  client.workAs("alice");
  const [stored, ...others] = await client.storedProjects();
  assert.deepEqual([stored?.id, stored?.name, stored?.version, stored?.hasEdits, others.length], ["p", "Library", 1, true, 0]);
  client.workAs("bob");
  assert.deepEqual(await client.storedProjects(), []);
  await assert.rejects(client.open("p"), ServerError);
  client.workAs("alice");
  await client.deleteStored("p");
  assert.deepEqual(await client.storedProjects(), []);
});

test("another user can't send the edits", async () => {
  const scene = new Scene();
  await scene.open();
  const project = await scene.reopen();
  project.element("a")?.eSet("title", "mine");
  scene.isOnline = true;
  const client = scene.client();
  await client.logIn("alice", "");
  const other = await client.open("p", { stored: false });
  scene.user = "bob";
  await client.logIn("bob", "");
  await assert.rejects(other.commit(), /opened by alice, and bob is logged in/);
  assert.equal(scene.sent.filter((each) => "elements" in each).length, 0);
});

test("only one program has the stored copy open", async () => {
  const scene = new Scene();
  const project = await scene.open();
  const client = scene.client();
  client.workAs("alice");
  await assert.rejects(client.open("p"), CopyInUseError);
  await assert.rejects(client.deleteStored("p"), CopyInUseError);
  assert.equal((await client.open("p", { stored: false })).size, 3);
  await project.close();
  await assert.rejects(project.commit(), /is closed/);
  assert.equal((await client.open("p")).size, 3);
});

test("a full storage fails a save, but not a commit, and committed edits don't come back", async () => {
  const scene = new Scene();
  const client = scene.client();
  await client.logIn("alice", "");
  const problems: string[] = [];
  const project = await client.open("p", { onStorageError: (error) => problems.push(error.message) });
  project.element("a")?.eSet("title", "mine");
  await project.save();
  scene.storage.isFull = true;
  project.element("b")?.eSet("title", "mine");
  await assert.rejects(project.save(), /No space/);
  scene.answers["commits"] = (request: any) => ({ overwritten: [], state: state(2, request.elements) });
  await project.commit();
  assert.equal(problems.length, 2);
  assert.equal(scene.storage.values.size, 0);
  scene.storage.isFull = false;
  project.element("b")?.eSet("title", "later");
  await project.save();
  const again = await scene.reopen();
  assert.equal(again.version, 2);
  assert.equal(title(again, "a"), "mine");
  assert.equal(title(again, "b"), "later");
});

test("a copy without edits is loaded again when the model was changed on the server", async () => {
  const scene = new Scene();
  await scene.open();
  const project = await scene.reopen();
  scene.isOnline = true;
  const more = `<eStructuralFeatures xsi:type="ecore:EAttribute" name="year" eType="ecore:EDataType http://www.eclipse.org/emf/2002/Ecore#//EInt"/>`;
  scene.answers["metamodel"] = metamodel(NS, more);
  const change = await project.refresh();
  assert.equal(change?.reloaded, true);
  assert.ok(change?.reason instanceof ModelChangedError);
  assert.equal(project.element("a")?.eGet("year"), 0);
  assert.equal(await project.refresh(), null);
  assert.equal(scene.asked.filter((each) => each === "metamodel").length, 3);
});

test("edits made with an older version of the model are kept until they are given up", async () => {
  const scene = new Scene();
  let project = await scene.open();
  project.element("a")?.eSet("title", "mine");
  await project.save();
  project = await scene.reopen();
  scene.isOnline = true;
  const upgraded = `${NS}/2`;
  scene.answers = {
    ...scene.answers,
    metamodel: metamodel(upgraded),
    model: state(1, START, upgraded),
    commits: () => Response.json({ error: "other model" }, { status: 422 }),
    merges: () => Response.json({ error: "other model" }, { status: 422 }),
  };
  await assert.rejects(project.commit(), ModelChangedError);
  await assert.rejects(project.update(), ModelChangedError);
  project = await scene.reopen();
  assert.equal(title(project, "a"), "mine");
  scene.isOnline = true;
  const change = await project.discard();
  assert.equal(change?.reloaded, true);
  assert.equal(title(project, "a"), "A");
  assert.equal(project.element("a")?.eClass().ePackage?.nsURI, upgraded);
  assert.equal((await scene.reopen()).hasEdits, false);
});

test("a program built for a newer model doesn't drop the edits of its predecessor", async () => {
  const scene = new Scene();
  const client = scene.client();
  await client.logIn("alice", "");
  const old = await client.open("p");
  const packages = [old.element("a")?.eClass().ePackage].filter((each) => each != null);
  await old.close();
  await client.deleteStored("p");
  const project = await client.open("p", { packages });
  project.element("a")?.eSet("title", "mine");
  await project.save();
  await project.close();
  await assert.rejects(client.open("p", { packages: [] }), ModelChangedError);
  assert.equal((await client.storedProjects())[0]?.hasEdits, true);
});

test("a program that follows learns that it is behind, though it has edits from before", async () => {
  const scene = new Scene();
  await (async () => {
    const project = await scene.open();
    project.element("a")?.eSet("title", "mine");
    await project.save();
  })();
  const project = await scene.reopen();
  scene.isOnline = true;
  scene.answers["version"] = { version: 2, checksum: "2" };
  let end = (): void => undefined;
  scene.answers["events"] = () => new Response(new ReadableStream({ start: (stream) => void (end = () => stream.close()) }));
  await new Promise<void>((resolve) => {
    project.follow({ onWaiting: resolve, onError: (error) => assert.fail(error) });
  });
  await project.close();
  end();
});
