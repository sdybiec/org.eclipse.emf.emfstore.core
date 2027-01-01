// Builds the package as npm publishes it, in target/package, and checks it: its tarball is installed into an empty project,
// imported in Node.js and type-checked from a program. Run `npm ci` first. .github/workflows/npm.yml publishes the result.
import { execFileSync } from "node:child_process";
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const REPOSITORY = "https://github.com/sdybiec/org.eclipse.emf.emfstore.core";
const here = import.meta.dirname;
const staged = join(here, "target/package");
const tsc = join(here, "node_modules/typescript/bin/tsc");
const run = (program, args, cwd) => execFileSync(program, args, { cwd, stdio: ["ignore", "pipe", "inherit"], encoding: "utf8" });

for (const old of [staged, join(here, "dist")]) {
  rmSync(old, { recursive: true, force: true });
}
mkdirSync(staged, { recursive: true });
run(process.execPath, [tsc, "-p", "tsconfig.build.json"], here);
cpSync(join(here, "dist"), join(staged, "dist"), { recursive: true });
cpSync(join(here, "README.md"), join(staged, "README.md"));
cpSync(join(here, "../../LICENSE"), join(staged, "LICENSE"));

// "private" and the scripts are for the repository only
const { private: _, scripts, devDependencies, dependencies, ...manifest } = JSON.parse(readFileSync(join(here, "package.json"), "utf8"));
writeFileSync(join(staged, "package.json"), `${JSON.stringify({
  ...manifest,
  // a compatible version, so that a program has one copy of Sapwood: models of two copies don't work together
  dependencies: Object.fromEntries(Object.entries(dependencies).map(([name, version]) => [name, `^${version}`])),
  repository: { type: "git", url: `git+${REPOSITORY}.git`, directory: "web/client" },
  homepage: `${REPOSITORY}/blob/master/docs/web-clients.md`,
  bugs: { url: `${REPOSITORY}/issues` },
  keywords: ["emf", "emfstore", "sapwood", "ecore", "model-driven", "typescript"],
  publishConfig: { access: "public", provenance: true },
}, null, 2)}\n`);

const program = mkdtempSync(join(tmpdir(), "emfstore-web-client-"));
try {
  const [{ filename, files }] = JSON.parse(run("npm", ["pack", "--json", "--ignore-scripts", "--pack-destination", program], staged));
  writeFileSync(join(program, "package.json"), JSON.stringify({ name: "program", private: true, type: "module" }));
  run("npm", ["install", "--no-audit", "--no-fund", "--loglevel=error", `./${filename}`], program);
  writeFileSync(join(program, "program.ts"), `
    import { EmfStoreClient, type Project, ServerError } from "emfstore-web-client";
    const client: EmfStoreClient = new EmfStoreClient({ url: "https://models.example.com" });
    export const open = (id: string): Promise<Project> => client.open(id);
    if (new ServerError(404, "").status !== 404) throw new Error("ServerError has no status");
  `);
  writeFileSync(join(program, "tsconfig.json"), JSON.stringify({
    compilerOptions: { target: "ES2022", lib: ["ES2022", "DOM"], module: "ESNext", moduleResolution: "Bundler", strict: true, types: [] },
    files: ["program.ts"],
  }));
  run(process.execPath, [tsc, "-p", "."], program);
  run(process.execPath, ["program.js"], program);
  console.log(`${manifest.name}@${manifest.version} installs, type-checks and runs. It has ${files.map((each) => each.path).join(", ")}`);
} finally {
  rmSync(program, { recursive: true, force: true });
}
