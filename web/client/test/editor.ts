// Edits a project as WebClientTest asks for, one command a line:
//   edit SEED COUNT     makes random edits
//   commit SEED COUNT   commits, makes more edits while the commit is under way, and commits those, too
//   lose                commits, but loses the answer
//   discard             gives up the edits
//   refresh             gets the newest version
// After each, it writes the copy as XMI if it has no edits, and says so.
import { createInterface } from "node:readline";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { saveXmi } from "@emf-sapwood/xmi";
import { EmfStoreClient } from "../src/index.ts";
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
const project = await client.open(projectId);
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
