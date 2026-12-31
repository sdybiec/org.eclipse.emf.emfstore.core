// Edits a project as WebClientTest asks for, one command a line:
//   edit SEED COUNT     makes random edits
//   commit SEED COUNT   commits, makes more edits while the commit is under way, and commits those, too
//   lose                commits, but loses the answer
//   discard             gives up the edits
//   update              gets the newest version and keeps the edits, then commits them, which must change nothing
//   merge               gets the newest version and keeps the edits
//   revert SEED COUNT   keeps the edits, makes more, and goes back to those it kept, and then on to no edits and back
//   refresh             gets the newest version
// After each, it writes the copy as XMI if it has no edits, and says so.
import { createInterface } from "node:readline";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { saveXmi } from "@emf-sapwood/xmi";
import { EmfStoreClient, type KeptEdits } from "../src/index.ts";
import { contentsOf } from "./contents.ts";
import { edit, randomOf } from "./random-edits.ts";

const [url = "", projectId = "", folder = ""] = process.argv.slice(2);
let losing = false;
const client = new EmfStoreClient({
  url,
  fetch: async (input, init) => {
    const answer = await fetch(input, init);
    if (losing) {
      losing = false;
      await answer.arrayBuffer();
      throw new TypeError("lost");
    }
    return answer;
  },
});
await client.logIn(process.env["EMFSTORE_USER"] ?? "", process.env["EMFSTORE_PASSWORD"] ?? "");
const project = await client.open(projectId, { revertible: true });
const problems: string[] = [];

function makeEdits(seed: number, count: number): void {
  const random = randomOf(seed);
  for (let i = 0; i < count; i++) {
    edit(project, random);
  }
}

function check(change: { reason?: Error } | null): void {
  if (change?.reason !== undefined) {
    problems.push(`loaded again: ${change.reason.stack}`);
  }
}

function compare(before: string, what: string): void {
  const now = contentsOf(project).split("\n");
  const old = before.split("\n");
  if (before !== now.join("\n")) {
    const missing = old.filter((each) => !now.includes(each));
    const added = now.filter((each) => !old.includes(each));
    problems.push(`${what} gave another model: ${missing.slice(0, 3).join(" ")} became ${added.slice(0, 3).join(" ")}`);
  }
}

async function run(command: string, seed: number, count: number): Promise<void> {
  switch (command) {
    case "edit":
      makeEdits(seed, count);
      break;
    case "commit": {
      const first = project.commit(`web ${seed}`);
      // after the request has left, but before its answer
      await new Promise((resolve) => setTimeout(resolve, 1));
      makeEdits(seed, count);
      check((await first).change);
      if (project.hasEdits) {
        check((await project.commit(`web ${seed} again`)).change);
      }
      break;
    }
    case "lose":
      losing = true;
      await project.commit("lost").then(
        () => problems.push("the answer wasn't lost"),
        () => undefined,
      );
      break;
    case "update": {
      const { change } = await project.update();
      check(change);
      const updated = contentsOf(project);
      const version = project.version;
      const committed = await project.commit("updated");
      check(committed.change);
      if (project.version <= version + 1) {
        compare(updated, "the commit after an update");
      }
      if (committed.overwritten.length > 0 && project.version <= version + 1) {
        problems.push("the update left conflicts");
      }
      break;
    }
    case "merge":
      check((await project.update()).change);
      break;
    case "revert": {
      const kept = JSON.parse(JSON.stringify(project.keptEdits())) as KeptEdits;
      const before = contentsOf(project);
      makeEdits(seed, count);
      project.revertTo(kept);
      compare(before, "going back to the kept edits");
      project.revertTo(null);
      if (project.hasEdits) {
        problems.push("there are edits after taking all back");
      }
      project.revertTo(kept);
      compare(before, "going back to the kept edits from none");
      if (kept.elements.length + kept.deleted.length > 0 !== project.hasEdits) {
        problems.push("the edits aren't known any more");
      }
      break;
    }
    case "discard":
      check(await project.discard());
      break;
    case "refresh":
      check(await project.refresh());
      break;
    default:
      problems.push(`unknown command ${command}`);
  }
}

console.log("ready");
for await (const line of createInterface({ input: process.stdin })) {
  const [command = "", seed = "0", count = "0"] = line.split(" ");
  try {
    await run(command, Number(seed), Number(count));
  } catch (error) {
    problems.push(error instanceof Error ? (error.stack ?? error.message) : String(error));
  }
  if (!project.hasEdits) {
    await writeFile(join(folder, `${project.version}.xmi`), saveXmi(project.resource));
  }
  console.log(`done ${project.version} ${project.hasEdits ? "edited" : "same"} ${problems.length === 0 ? "ok" : problems.join("\n")}`);
  problems.length = 0;
}
