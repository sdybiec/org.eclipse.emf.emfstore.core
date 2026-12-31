import assert from "node:assert/strict";
import { test } from "node:test";
import type { EObject } from "@emf-sapwood/core";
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
