import assert from "node:assert/strict";
import { test } from "node:test";
import { create, type EList, type EObject, type EPackage, ResourceSet } from "@emf-sapwood/core";
import { loadXmi } from "@emf-sapwood/xmi";
import { EmfStoreClient, ServerError, UnknownModelError, type Change } from "../src/index.ts";
import type { ElementState, ModelState } from "../src/protocol.ts";

const NS = "http://example.com/books";
const ECORE = `<?xml version="1.0" encoding="UTF-8"?>
<ecore:EPackage xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore" name="books" nsURI="${NS}" nsPrefix="books">
  <eClassifiers xsi:type="ecore:EClass" name="Shelf">
    <eStructuralFeatures xsi:type="ecore:EReference" name="books" upperBound="-1" eType="#//Book" containment="true"/>
    <eStructuralFeatures xsi:type="ecore:EReference" name="shelves" upperBound="-1" eType="#//Shelf" containment="true"/>
  </eClassifiers>
  <eClassifiers xsi:type="ecore:EClass" name="Book">
    <eStructuralFeatures xsi:type="ecore:EAttribute" name="title" eType="ecore:EDataType http://www.eclipse.org/emf/2002/Ecore#//EString"/>
    <eStructuralFeatures xsi:type="ecore:EReference" name="sequel" eType="#//Book" eOpposite="#//Book/prequel"/>
    <eStructuralFeatures xsi:type="ecore:EReference" name="prequel" eType="#//Book" eOpposite="#//Book/sequel"/>
  </eClassifiers>
</ecore:EPackage>`;

function book(id: string, values: ElementState["values"] = {}): ElementState {
  return { id, class: `${NS}#//Book`, values };
}

function shelf(id: string, values: ElementState["values"], root = true): ElementState {
  return { id, class: `${NS}#//Shelf`, values, ...(root ? { root } : {}) };
}

function state(version: number, elements: ElementState[], deleted: string[] = []): ModelState {
  return { version, checksum: String(version), packages: [NS], elements, deleted };
}

/** Answers requests by the end of their path. */
function serve(answers: Record<string, unknown>): { client: EmfStoreClient; asked: string[] } {
  const asked: string[] = [];
  const answer = async (input: RequestInfo | URL): Promise<Response> => {
    const path = String(input).replace("https://server/web/v1/", "").replace("projects/p/", "");
    asked.push(path);
    const found = answers[path.replace(/\?.*/, "")];
    if (found instanceof Response) {
      return found;
    }
    return found === undefined ? new Response("<h1>Not found</h1>", { status: 404 }) : Response.json(found);
  };
  return { client: new EmfStoreClient({ url: "https://server/", fetch: answer as typeof fetch }), asked };
}

const metamodel = [{ nsURI: NS, ecore: ECORE }];
const START = state(1, [
  shelf("s", { books: ["a", "b"] }),
  book("a", { title: "A", sequel: "b" }),
  book("b", { title: "B", prequel: "a" }),
]);

test("elements that stay are the same objects, and keep their ids when they move", async () => {
  const answers: Record<string, unknown> = { model: START, metamodel };
  const { client, asked } = serve(answers);
  const project = await client.open("p");
  const [a, b] = [project.element("a") as EObject, project.element("b") as EObject];
  assert.equal(a.eGet("sequel"), b);
  answers["changes"] = state(3, [
    shelf("s", { books: ["c", "b"], shelves: ["t"] }),
    shelf("t", { books: ["a"] }, false),
    book("a", { title: "A2" }),
    book("b", { title: "B", prequel: "c" }),
    book("c", { sequel: "b" }),
  ]);
  const change = (await project.refresh()) as Change;
  assert.equal(asked.at(-1), "changes?since=1&checksum=1");
  assert.equal(change.reloaded, false);
  assert.equal(project.version, 3);
  assert.equal(project.element("a"), a);
  assert.equal(a.eContainer(), project.element("t"));
  assert.equal(a.eGet("sequel"), null);
  assert.equal(b.eGet("prequel"), project.element("c"));
  assert.equal(project.resource.getID(a), "a");
  assert.equal(project.resource.getEObject("a"), a);
});

test("values of a model's own data type are equal if their text is", async () => {
  const ns = "http://example.com/points";
  const ecore = ECORE.replaceAll(NS, ns).replace("</ecore:EPackage>", `
    <eClassifiers xsi:type="ecore:EDataType" name="Point"/>
    <eClassifiers xsi:type="ecore:EClass" name="Path">
      <eStructuralFeatures xsi:type="ecore:EAttribute" name="start" eType="#//Point"/>
      <eStructuralFeatures xsi:type="ecore:EAttribute" name="points" upperBound="-1" eType="#//Point"/>
    </eClassifiers></ecore:EPackage>`);
  const set = new ResourceSet();
  const resource = set.createResource("points.ecore");
  loadXmi(resource, ecore);
  const types = resource.contents.get(0) as EPackage;
  interface Point { x: number }
  (types.eGet("eFactoryInstance") as { setConversion(type: unknown, conversion: unknown): void }).setConversion(
    types.getEClassifier("Point"),
    { createFromString: (text: string): Point => ({ x: Number(text) }), convertToString: (value: Point) => String(value.x) },
  );
  const path = (version: number, start: string, points: string[]): ModelState => ({
    ...state(version, [{ id: "p", class: `${ns}#//Path`, values: { start, points }, root: true }]),
    packages: [ns],
  });
  const answers: Record<string, unknown> = { model: path(1, "1", ["1", "2", "3"]), metamodel: [{ nsURI: ns, ecore }] };
  const project = await serve(answers).client.open("p", { packages: [types] });
  const element = project.element("p") as EObject;
  const points = () => (element.eGet("points") as EList<Point>).toArray();
  const [, two, three] = points();
  assert.deepEqual(points(), [{ x: 1 }, { x: 2 }, { x: 3 }]);
  answers["changes"] = path(2, "4", ["3", "2"]);
  assert.equal((await project.refresh())?.reloaded, false);
  assert.deepEqual(element.eGet("start"), { x: 4 });
  assert.deepEqual(points(), [{ x: 3 }, { x: 2 }]);
  assert.ok(points()[0] === three && points()[1] === two, "what stays is the same object");
});

test("two elements can swap which one contains the other", async () => {
  const answers: Record<string, unknown> = {
    model: state(1, [shelf("s", { shelves: ["t"] }), shelf("t", {}, false)]),
    metamodel,
  };
  const project = await serve(answers).client.open("p");
  answers["changes"] = state(2, [shelf("s", {}, false), shelf("t", { shelves: ["s"] })]);
  assert.equal((await project.refresh())?.reloaded, false);
  assert.equal(project.element("s")?.eContainer(), project.element("t"));
  assert.deepEqual(project.resource.contents.toArray(), [project.element("t")]);
});

test("the whole model is loaded again if the server can't say what changed", async () => {
  const answers: Record<string, unknown> = { model: START, metamodel };
  const project = await serve(answers).client.open("p");
  answers["changes"] = Response.json({ error: "trimmed" }, { status: 410 });
  answers["model"] = state(9, [shelf("s", {})]);
  const change = (await project.refresh()) as Change;
  assert.equal(change.reloaded, true);
  assert.equal(change.reason?.message, "trimmed");
  assert.equal(project.version, 9);
  assert.equal(project.element("a"), null);
});

test("a state that doesn't fit the copy isn't shown", async () => {
  const answers: Record<string, unknown> = { model: START, metamodel };
  const project = await serve(answers).client.open("p");
  answers["changes"] = state(2, [shelf("s", { books: ["a", "missing"] })]);
  answers["model"] = state(2, [shelf("s", { books: ["a"] }), book("a")]);
  const change = (await project.refresh()) as Change;
  assert.equal(change.reloaded, true);
  assert.match(change.reason?.message ?? "", /missing/);
  assert.equal(project.size, 2);
});

test("a program built for other packages is told so, and keeps the copy it has", async () => {
  await assert.rejects(serve({ model: START, metamodel }).client.open("p", { packages: [] }), (error) => {
    assert.ok(error instanceof UnknownModelError);
    assert.deepEqual(error.packages, [NS]);
    return true;
  });
  const answers: Record<string, unknown> = { model: START, metamodel };
  const project = await serve(answers).client.open("p");
  answers["changes"] = { ...START, version: 2, packages: [NS, "http://example.com/books/2"] };
  await assert.rejects(project.refresh(), UnknownModelError);
  assert.equal(project.version, 1);
});

test("errors have the server's reason, or the status if something else answered", async () => {
  const { client } = serve({ projects: Response.json({ error: "Log in first." }, { status: 401 }) });
  await assert.rejects(client.projects(), (error) => {
    assert.ok(error instanceof ServerError);
    assert.equal(error.sessionEnded, true);
    assert.equal(error.message, "Log in first.");
    return true;
  });
  await assert.rejects(client.logIn("a", "b"), /answered 404/);
});

/** A project whose posted requests are noted, and answered by a function. */
async function edited(answer: (request: any, path: string) => unknown) {
  const sent: any[] = [];
  const client = new EmfStoreClient({
    url: "https://server/",
    fetch: (async (input: RequestInfo | URL, init?: RequestInit) => {
      const path = String(input).replace(/.*\/projects\/p\//, "").replace(/\?.*/, "");
      if (init?.method === "POST") {
        const request = JSON.parse(String(init.body));
        sent.push(request);
        const result = answer(request, path);
        return result instanceof Response ? result : Response.json(result);
      }
      return Response.json(path === "model" ? START : path === "metamodel" ? metamodel : state(2, [book("b", { title: "theirs" })]));
    }) as typeof fetch,
  });
  const project = await client.open("p");
  return { project, sent, a: project.element("a") as EObject, b: project.element("b") as EObject, s: project.element("s") as EObject };
}

test("only what was edited is sent", async () => {
  const { project, sent, a, s } = await edited((request) => ({
    overwritten: ["a"],
    state: state(2, [...request.elements.filter((each: any) => each.id !== "s"), shelf("s", { books: ["a", request.elements[2].id] })], request.deleted),
  }));
  let calls = 0;
  const stop = project.onEdit(() => calls++);
  assert.equal(project.hasEdits, false);
  a.eSet("title", "mine");
  a.eUnset("sequel");
  const books = s.eGet("books") as EList<EObject>;
  books.removeAt(1);
  const created = create(a.eClass());
  created.eSet("title", "new");
  books.add(created);
  assert.equal(project.hasEdits, true);
  assert.ok(calls >= 4);
  stop();
  const id = project.elementId(created) as string;
  assert.match(id, /^_/);
  const commit = await project.commit("why");
  assert.equal(sent[0].message, "why");
  assert.equal(sent[0].version, 1);
  assert.deepEqual(sent[0].deleted, ["b"]);
  assert.deepEqual(
    Object.fromEntries(sent[0].elements.map((each: any) => [each.id, [each.values, each.unset]])),
    { a: [{ title: "mine" }, ["sequel"]], s: [{ books: ["a", id] }, undefined], [id]: [{ title: "new" }, undefined] },
  );
  assert.deepEqual(commit.overwritten, ["a"]);
  assert.equal(commit.change?.version, 2);
  assert.equal(project.hasEdits, false);
  assert.equal(project.element(id), created);
  assert.equal(project.element("b"), null);
});

test("newer versions wait while there are edits", async () => {
  const { project, a, b } = await edited(() => state(2, [book("a", { title: "A", sequel: "b" }), book("b", { title: "theirs", prequel: "a" })]));
  a.eSet("title", "mine");
  assert.equal(await project.refresh(), null);
  assert.equal(project.version, 1);
  assert.equal(b.eGet("title"), "B");
  const change = await project.discard();
  assert.equal(change?.version, 2);
  assert.equal(a.eGet("title"), "A");
  assert.equal(b.eGet("title"), "theirs");
  assert.equal(project.hasEdits, false);
});

test("a commit without an answer is sent again as it was, and later edits follow", async () => {
  let isLost = true;
  const { project, sent, a, b } = await edited((request) => {
    if (isLost) {
      isLost = false;
      throw new TypeError("connection lost");
    }
    return { overwritten: [], state: state(sent.length, request.elements) };
  });
  a.eSet("title", "mine");
  await assert.rejects(project.commit("one"), ServerError);
  assert.equal(project.hasEdits, true);
  b.eSet("title", "later");
  await project.commit("two");
  assert.equal(sent.length, 3);
  assert.equal(sent[1].id, sent[0].id);
  assert.notEqual(sent[2].id, sent[0].id);
  assert.equal(sent[2].message, "two");
  assert.deepEqual(sent[2].committed.elements, sent[0].elements);
  assert.equal(project.hasEdits, false);
  assert.equal(b.eGet("title"), "later");
});

test("refused edits are kept, and can be corrected", async () => {
  let status = 400;
  const { project, sent, a } = await edited((request) =>
    status === 200 ? { overwritten: [], state: state(2, request.elements) } : Response.json({ error: "no" }, { status }),
  );
  a.eSet("title", "wrong");
  await assert.rejects(project.commit(), ServerError);
  assert.equal(a.eGet("title"), "wrong");
  a.eSet("title", "right");
  status = 200;
  await project.commit();
  assert.equal(sent.length, 2);
  assert.notEqual(sent[1].id, sent[0].id);
  assert.equal(sent[1].committed, undefined);
  assert.equal(a.eGet("title"), "right");
});

test("a reference to an object that isn't in the project is an error", async () => {
  const { project, sent, a } = await edited(() => null);
  a.eSet("sequel", create(a.eClass()));
  await assert.rejects(project.commit(), /Book.sequel refers to an object that isn't in the project/);
  assert.equal(sent.length, 0);
});

test("an update keeps the edits, and asks about conflicts if it should", async () => {
  const answers: Record<string, unknown> = { model: START, metamodel };
  const project = await serve(answers).client.open("p", { revertible: true });
  const [a, b] = [project.element("a") as EObject, project.element("b") as EObject];
  a.eSet("title", "mine");
  answers["merges"] = {
    conflicts: [["a"]],
    theirs: { elements: [book("a", { title: "theirs", sequel: "b" })], deleted: [] },
  };
  const asked = await project.update({ ask: true });
  assert.equal(asked.change, null);
  assert.deepEqual(asked.conflicts.map((each) => each.ids), [["a"]]);
  const [conflict] = asked.conflicts[0]?.elements ?? [];
  assert.equal(conflict?.element, a);
  assert.deepEqual(conflict?.features.map((each) => [each.feature.name, each.theirs]), [["title", "theirs"]]);
  assert.equal(project.version, 1);

  answers["merges"] = {
    conflicts: [["a"]],
    state: state(2, [book("a", { title: "theirs", sequel: "b" }), book("b", { title: "B2", prequel: "a" })]),
    edits: { elements: [book("a", { title: "mine", sequel: "b" })], deleted: [] },
  };
  const { change } = await project.update();
  assert.equal(change?.version, 2);
  assert.equal(a.eGet("title"), "mine");
  assert.equal(b.eGet("title"), "B2");
  assert.deepEqual(project.keptEdits().elements.map((each) => [each.id, each.values]), [["a", { title: "mine" }]]);
  project.revertTo(null);
  assert.equal(a.eGet("title"), "theirs");
  assert.equal(project.hasEdits, false);
});

test("going back to kept edits brings the same objects back, and refuses edits of another version", async () => {
  const project = await serve({ model: START, metamodel }).client.open("p", { revertible: true });
  const [s, a, b] = ["s", "a", "b"].map((id) => project.element(id) as EObject) as [EObject, EObject, EObject];
  (s.eGet("books") as EList<EObject>).remove(a);
  const kept = project.keptEdits();
  assert.deepEqual(kept.deleted, ["a"]);
  b.eSet("title", "later");
  project.revertTo(kept);
  assert.equal(b.eGet("title"), "B");
  assert.equal(a.eContainer(), null);
  project.revertTo(null);
  assert.equal(project.element("a"), a);
  assert.equal(b.eGet("prequel"), a);
  assert.throws(() => project.revertTo({ ...kept, version: 7 }), /version 7/);
});

test("a program can be told of newer versions and still decide when they come", async () => {
  let end = (): void => undefined;
  const events = new Response(new ReadableStream({
    start: (stream) => {
      stream.enqueue(new TextEncoder().encode("event: version\ndata: {}\n\n"));
      end = () => stream.close();
    },
  }));
  const answers: Record<string, unknown> = { model: START, metamodel, events, version: { version: 2, checksum: "2" } };
  const project = await serve(answers).client.open("p");
  await new Promise<void>((resolve) => {
    const stop = project.follow({
      hold: true,
      onChange: () => assert.fail("the copy changed"),
      onWaiting: () => {
        stop();
        resolve();
      },
    });
  });
  end();
  assert.equal(project.version, 1);
});
