// Follows a project and writes each version of the copy as XMI. WebClientTest starts this and compares the documents
// with the project on the server. Arguments: the server's address, a project's id and a folder.
import { rename, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { saveXmi } from "@emf-sapwood/xmi";
import { EmfStoreClient, type Change, type Project } from "../src/index.ts";

const [url = "", projectId = "", folder = ""] = process.argv.slice(2);
const client = new EmfStoreClient({ url });
await client.logIn(process.env["EMFSTORE_USER"] ?? "", process.env["EMFSTORE_PASSWORD"] ?? "");
const project: Project = await client.open(projectId);

let writing = Promise.resolve();

function write(change: Change): void {
  const text = saveXmi(project.resource);
  let elements = 0;
  for (const root of project.resource.contents) {
    for (const each of [root, ...root.eAllContents()]) {
      const id = project.elementId(each);
      if (id !== null && project.element(id) === each && project.resource.getEObject(id) === each) {
        elements++;
      }
    }
  }
  const problem = elements === project.size ? "ok" : `${project.size} elements known, ${elements} in the resource`;
  writing = writing.then(async () => {
    const file = join(folder, `${change.version}.xmi`);
    await writeFile(`${file}.part`, text);
    await rename(`${file}.part`, file);
    console.log(`version ${change.version} ${change.reloaded ? "reloaded" : "changed"} ${problem}`);
    if (change.reason !== undefined) {
      console.log(change.reason.stack);
    }
  });
}

write({ version: project.version, reloaded: true, elements: [], deleted: [] });
project.follow({
  onChange: write,
  onDeleted: () => {
    console.log("deleted");
  },
  onError: (error, goesOn) => {
    console.log(`error ${goesOn ? "goes on" : "ends"} ${error.stack}`);
  },
});
