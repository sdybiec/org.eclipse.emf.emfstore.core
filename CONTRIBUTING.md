# Contributing to EMFStore 2.0

Bug reports, questions and pull requests are welcome in this repository. Please report security problems as
[SECURITY.md](SECURITY.md) describes, not in an issue.

This is a fork of an Eclipse project that reached end of life, and it is maintained independently. You don't need an
Eclipse account or an Eclipse Contributor Agreement to contribute here. If a change is to go to the Eclipse project as
well, its rules apply to you there.

## Set up

You need a JDK 21 and Git. The Maven wrapper downloads the right Maven version; newer 3.9 releases can't build the
bundles with nested JARs.

```bash
./mvnw -f releng/emfstore-parent/pom.xml clean install -DskipTests -Dskip-scenarios=true
```

To work in Eclipse, install the Plug-in Development Environment, import all projects below `bundles`, `features`,
`tests` and `releng`, then open `releng/_target/emfstore.target` and choose *Set as Active Target Platform*.

[docs/architecture.md](docs/architecture.md) explains how the parts work together.

## Test

The tests start a real server on port 8080 and need a display. On Linux, `xvfb-run` provides one:

```bash
xvfb-run -a ./mvnw -f releng/emfstore-parent/pom.xml clean install
```

This also runs the client tests with a transactional editing domain and with change packages in memory and in files,
which takes hours. To leave these variants out, add `-Demfstore.tests.variants.skip=true`; `emfstore.tests.ted.skip`,
`emfstore.tests.inmemory.skip` and `emfstore.tests.filebased.skip` leave out one of them.

To run one test class after a full build, name its bundle:

```bash
xvfb-run -a ./mvnw -o -f releng/emfstore-parent/pom.xml verify -pl :org.eclipse.emf.emfstore.server.test -Dtest=SlotMergeTest
```

On GitHub, the workflow *Build* builds the bundles once and tests them in jobs side by side. `releng/ci/tests.py` makes the
jobs from the POMs, so a new test bundle needs no change there. It also runs one of them here, after `install`:

```bash
releng/ci/tests.py list
```

```bash
xvfb-run -a releng/ci/tests.py run "server.test ted"
```

A commit whose files passed before isn't tested again, such as the merge of a branch into a `master` with nothing new.

In tests, passwords are hashed with few rounds, and all new servers of a run share one key; both took much of the tests'
time. `-Djacoco.skip=false` records the coverage in `tests/coverage/jacoco.exec`, which makes the tests about 15 % slower.

`TortureTest` runs random edits, syncs, crashes and restarts of several clients and compares the result with a simple
model of what should have happened. When it fails it prints the seed and the shortest sequence of steps that still
fails. Run it with more seeds if you touch recording, update, commit or merge. `DirectoryRandomTest` does the same for the
folder tree. `ServerRestartRandomTest` stops and crashes a real server during the clients' calls; run it with more seeds if you
touch how the server saves, starts or stops.

The performance workflow measures each push against 1.9.0. [releng/performance](releng/performance/README.md) explains
how to run the full comparison.

## Keep the API compatible

Packages without `internal` in their name are API. Within a major version, code and extensions that work with a release have
to work with every later one. Compare your change with the last release:

```bash
releng/api/check.py
```

It takes a few minutes, needs a network connection, and also runs for every push. It reports, for example:

| Reported | What to do |
|---|---|
| Something was removed or changed | Keep it, mark it `@Deprecated` and add the new one beside it. |
| A method was added to an interface that applications implement | Give it a default implementation. The check still reports it, since it could clash with a method of another interface: add a filter with a comment to `.settings/.api_filters`. If only EMFStore should implement the interface, it needs `@noimplement`, but adding that later is a break too. |
| A missing `@since` tag | Add one with the version in development, such as `@since 2.5`. |
| A bundle wasn't compared | A new bundle has nothing to compare with: set `tycho.apitools.verify.skip` in its POM until it was released. |

The check knows about signatures only. Extension points, settings, stored data, the network protocol, and when observers are
called have to stay compatible as well, and need tests.

Its warnings list the places where the API still uses internal types. Don't add new ones.

## Change EMFStore's own models

Servers, clients and replicas store and send EMFStore's own models: `common.ecore`, `server.ecore`, `client.ecore` and
`replica.ecore`. Their nsURIs are the version of the format. The first three have no version in them, which counts as 1.0.0.

- **You can add** classes, optional features and literals under the same nsURI. Older data still fits.
- **Anything else needs new nsURIs:** removing or renaming something, changing a type or moving a feature. Then all packages change
  together, for example from `http://eclipse.org/emf/emfstore/server/model` to `http://eclipse.org/emf/emfstore/server/model/2.0.0`.
  Server and clients have to be updated together, so do this only in a new major version.
- **A new package** gets its version right away, like `http://eclipse.org/emf/emfstore/client/replica/1.0.0`.

`StoredModelsBaselineTest` compares the models with the frozen version in `model/1.0.0` of the bundle
`org.eclipse.emf.emfstore.migration.cambium`, and fails for changes of the second kind.

For new nsURIs, freeze the new models in a folder next to it and write the upgrade step for Cambium. `StoredModelVersions` in the tests
does this for an invented version 2.0.0, on a server's folder, a client's workspace and a replica. **No release upgrades EMFStore's own
models yet:** that code has to move from the tests to the bundle, and has to run before the server's `MigrationManager` and the
client's `WorkspaceMigrator`, because those already read the files with today's models.

## Write

- Follow the code around you. Checkstyle runs in the build and fails it.
- Give each bug fix a test that fails without the fix, and list new test classes in the bundle's `All...Tests` suite.
- Data written by an older version must stay readable. `Emfstore1DataTest` opens data of 1.9.0.
- New files start with the license header of their neighbors.
- Describe changes that users notice in [CHANGELOG.md](CHANGELOG.md), and features and settings in [docs](docs/README.md).

By contributing you agree to license your contribution under the [Eclipse Public License 1.0](LICENSE).
