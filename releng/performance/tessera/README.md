# Prototype: a large project in parts, with Tessera

This prototype asks whether an EMFStore server could keep a project of 50 MB in parts, so that a commit loads and saves only the
parts it changes. [Tessera](https://github.com/sdybiec/Tessera) 2.6.1 splits the model, loads parts on demand and drops them
again. Nothing here is part of EMFStore.

## Result

It works: EMFStore's own operations run unchanged on the split project, and the result is the same as in a whole project.

| 50 MB, 250,560 elements in 720 documents | Whole, as today | In parts |
|---|---|---|
| Commit, median | 2,590 to 2,800 ms | 27 to 32 ms |
| Commit, 95% are faster than | 3,230 to 3,410 ms | 72 to 102 ms |
| Written per commit | 150 MB | 0.5 MB |
| Memory in use after 100 commits | 197 MB | 26 MB |
| Smallest heap tried that was enough | 450 MB (300 failed) | 52 MB (48 failed) |
| Opening the project | 2.2 to 2.8 s | 0.3 s |
| Reading everything, as for a checkout | 0.6 s | 3.7 to 4.4 s |

- "Whole" does what the server does for a commit: copy the project, apply the changes, compute the checksum, save the project. It
  leaves out the network, the change package and the version's file. A real server with a project of 56 MB took 1.7 to 2.0 s per
  commit by its own log; with the client's part a commit took 3.2 s and an update 1.3 s (`LongHistoryTest`).
- Each commit has about 10 operations: attributes, a two-way link to another document, a new element and a feature map entry. Some
  move an element to another document or delete one. A commit changed 2.4 parts on average.
- At most 20 parts were allowed in memory. The whole project ran twice and the parts four times, one after the other, on
  four cores and a local disk. Tessera 2.6.0 is as fast here and needs the same heap; only links in feature maps differ (see below).

## How it fits together

- **Finding elements:** `PartitionedProject` is an EMFStore project that looks up an id in `Ids`, which names the part, and lets
  Tessera load it. `Ids` needs 20 bytes per element, 5 MB here. The prototype doesn't write it back after commits.
- **Checksum:** `PartChecksum` covers one part and counts a link by its target's id. The project's checksum is the sum over its
  parts. It gives the same value for the split and the whole project, so a client can compute it without splitting its copy.
- **Ids:** elements keep their ids when they are created, moved to another part or deleted.

## What stands in the way

1. **Links in feature maps** need Tessera 2.6.1 or later. Tessera 2.6.0 loaded the parts they lead to, because EMF follows such a
   link while it saves a part. With 16 of them per document, a commit took 114 ms and reading everything 30 s; with 2.6.1 it is
   29 ms and 3.8 s, with the same content. Code that goes through a feature map, or uses `eContents()` or `eAllContents()`, still
   loads what it links to. An element that a feature map contains can't be split off.
2. **Clients still need the whole project,** and they compute the checksum over all of it. They need the new checksum, and older
   clients the old one, which reads everything.
3. **Checkout gets slower,** because all parts are read. The server could send the parts' files as they are.
4. **Old versions:** a snapshot would have to share the files of parts that didn't change. The prototype has no history.
5. **Crash safety:** a commit's files and Tessera's have to be saved together. Each has its own way to do that today.
6. **Metamodels** have to be generated with containment proxies for the elements that are split off.

## Run it

Put these jars into one directory: `partitioning` 2.6.1 from Maven Central, the bundles `common`, `common.model`, `server` and
`server.model` of EMFStore, EMF (`common`, `ecore`, `ecore.xmi`, `ecore.change`, `edit`, `transaction`), and from Eclipse
`equinox.common`, `equinox.registry`, `equinox.preferences`, `core.runtime`, `core.jobs`, `core.contenttype`, `osgi` and
`osgi.service.prefs`.

```bash
OPTS="-Xmx4g -Ddocs=720" releng/performance/tessera/run.sh LIB gen /tmp/tessera
```

```bash
OPTS="-Xmx1g -Ddocs=720 -Dcommits=100" releng/performance/tessera/run.sh LIB parts /tmp/tessera
```

```bash
OPTS="-Xmx2g -Ddocs=720 -Dcommits=100" releng/performance/tessera/run.sh LIB whole /tmp/tessera
```

Both sides print a `RESULT` line with the number of elements and the checksum, which must be the same. `parts` changes the
generated files, so run `gen` into a new directory before each run. `-Dsee=true` adds the links in feature maps.
