# Architecture

What a developer who changes EMFStore should know about the parts that differ from 1.9.0. The classes are named so
that you can open them in your IDE; their comments have the details.

## A change, from edit to server

1. The application runs a command on the editing domain.
2. `OperationRecorder` turns EMF notifications into operations. `ESAtomicCommand`s become one `CompositeOperation`.
3. The operations are appended to the change package of the project, a file unless configured otherwise.
4. `ResourcePersister` saves the files that changed. They are written as one `AtomicFileGroup`: first staged next to the
   old ones, then listed in a marker file, then renamed. After a crash, `recover` finishes the renames or drops the staged files.
5. A sync sends the change package to the server, which applies it to its copy, compares the checksum and stores a version.

## Sync

`SyncController` takes a lease, updates, calls the `ESSyncObserver`s and the `ESCommitCheck`, commits and
returns the lease. A heartbeat renews it. On the server, `ProjectLeaseManager` keeps one line of waiting clients per project. A commit without a lease takes its place in the
same line.

## Update and merge

`UpdateController` gets the incoming changes and lets `ProjectMerge` work out the result **before the project is touched**,
so conflicts can be decided first. The merge itself is `SlotMerge` on the server side of the code base: a pure function without EMF
that takes three states (base, mine, theirs) and returns a fourth. Its input covers only the elements the changes involve and what is
needed around them.

The update then reverts the local changes, applies the incoming ones and turns the result into the merged version. It compares the checksum
with the server's in between. Any failure restores the project from its record of changes, with the ids and the pending changes.

While operations are applied, a guard compares each notification with what EMFStore itself is doing. Everything else is a foreign change.

The older merge, `ConflictDetector` with conflict buckets, is still used for `emfstore.merge=operations` and for merging
branches. `ContainmentCycles` adds a check to it that it lacked.

## Element ids

Every element holds its own id in a `ModelElementIdAdapter`. In 1.9.0 the ids were in four maps that each code path had to keep
in step, and they were a frequent source of damage. The one map left finds an element by its id. It can be rebuilt from the elements at any time and is
checked against them.

A resource that contains a project uses the project's ids through `SharedResourceIds`, instead of EMF's own two maps.
`Resource.setID` therefore has no effect on elements of the project. While a resource is loading, EMF's maps are in use, until
the project has taken the ids over.

Ids are saved as `xmi:id`. 1.x didn't save them for elements in feature maps. `ModelUtil.deriveUnsavedId` derives those from the
container's id and the position, so that every client and the server arrive at the same one.

## Network

`HttpWebServer` runs Jetty. Each call is a `POST` to `/emfstore/v1/<interface>/<method>`, over TLS, with the session id in the
`Authorization` header. The session is checked before the body is read.

The server writes its files with `AtomicFileGroup` too. The files of a commit form one group in the project's folder, and
the list of projects is written last. `EMFStoreController` recovers interrupted saves before it loads anything.

Changes and project states can be gzip files with the same names. `CompressedFiles` tells them apart by their first two bytes, and
`XMIServerURIConverter` reads both, so code that loads them through EMF needn't care. Code that opens such a file itself must use
`CompressedFiles.open`. Migrators get uncompressed copies.

A project's folder has at least two files for each version, so code that runs with every call must open files by name and never list
the folder. The whole project is saved every few versions. `ProjectSubInterfaceImpl.getProjectFromVersion` assembles the others
from the last saved one and the change packages after it. `AssembledVersions` keeps the results. They are shared, so take a copy
before you change one or add it to a resource.

`WireFormat` writes arguments and results: a one-byte tag, then the data. Model objects are in EMF's binary format or XMI and are
written to the stream as they are visited, so a large project isn't held in memory a second time. Large change packages
go from file to file. Java objects in attribute values go through `SerializationFilter`.

Whatever the server receives goes through `WireFormat.readUntrustedValue`, which never opens an address in the data.

The only `GET` is `/emfstore/v1/EmfStore/events?project=<id>`, a stream of server-sent events for
[news](features.md#news-from-the-server). `ProjectEvents` announces a version after it was stored. An event only names the version:
the client fetches the changes with an ordinary call. So a lost event does no harm, and a newer one replaces one that a slow
client has not taken. An open stream holds no thread, doesn't count as activity of the user, and ends when the session ends or the
user may no longer read the project. On the client, `ProjectWatch` reads the stream.

`ReplicaImpl` is a [replica](features.md#a-read-only-copy-that-stays-up-to-date). It has no project space: it applies operations
directly to a `Project` that `ReplicaState` holds. Everything it knows can be loaded again, so it answers every doubt with that.
`ReplicaIndexes` finds elements by class and by the application's keys, and is brought up to date after each update. With two
copies, `state` is the one that new readers get and `spare` the other, which lacks the changes in `missing` for a moment. Readers
lock only the copy that they read, and check afterwards that it is still `state`. `ReplicaViewCache` never waits for that lock to
return a cached result. `ReplicaChanges` tells it in which state of the model each class changed last, and is updated before
readers see that state. So nothing has to be removed from the cache after an update, and a slow reader that stores a result late
does no harm.

Every call passes `ServerCalls`, which refuses changes in maintenance, counts calls and writes the audit log. `AdminServer` is a
second Jetty server for the [administration interface](administration.md); `AdminOperations` does the work. `Backups` copies the
files while it holds all monitors in the order of `ServerLocks`. Code that needs several monitors has to take them in that order.
`HistoryTrimmer` deletes the content of old versions. The versions themselves stay, because a version's number is its position in
the history; `ProjectHistory.trimmedTo` says from where on the changes are complete. `ClientPositions` remembers what each user
got last. Code that needs what changed in a version calls `TrimmedHistory.checkHasChanges` first.
`WebServer` in `internal.server.web` is a third one, for [programs in a browser](web-clients.md). It uses the same calls as the
others and writes elements with `WebModel`; `web/client` is its counterpart in TypeScript. A client replaces what it gets, so
the way changes are merged stays in one place. `WebCommit` merges a web client's edits: `WebVersion` turns them into a
`SlotState`, `SlotMerge` merges, and `RecordingWriter` writes the result into a copy of the project and records the operations to
store. For that it takes the project's lease, in the same line as the desktop clients, but one that belongs to the request and not to the session, because a user's programs can share a session. The classes in `internal.server.merge` are also what the desktop client's update uses.

The command line and the format of backups are in the bundle `org.eclipse.emf.emfstore.server.admin`, which uses only the JDK.
The view for administrators is in `org.eclipse.emf.emfstore.client.ui.admin` and uses the same `AdminClient`. The view of the
servers is `RepositoryView` in `org.eclipse.emf.emfstore.client.ui`; plug-ins add commands to it with menu contributions to
`popup:org.eclipse.emf.emfstore.client.ui.views.RepositoryView`.

To add a server call, add the method to the interface (`EMFStore` or `AdminEmfStore`), its implementation, the client's
`HttpConnectionManager`, and a value in `ESMethod` for the access check. If it only reads,
its name should start with `get`; `ServerCalls` takes any other new name for a change.

## Threads

- One thread at a time runs commands of a workspace. Without a transactional editing domain, the plain command stack makes others
  wait.
- Server calls run on the thread that asked for them and outside write transactions, so other threads can read and edit during a
  commit. Edits made in that time stay pending.
- Each `ESLocalProject.watch` has a thread that waits for the server. Listeners run on it, or on a short-lived one after a commit,
  update or sync, one at a time and with the project's workspace bound.
- Each replica has two threads: one waits for the server, the other updates, verifies and saves. Only the thread that holds the
  `updating` lock changes a copy of the model, and it takes the copy's write lock only while it applies changes.
- A thread uses the workspace that was bound to it, see [several workspaces](features.md#several-workspaces-in-one-process).

## Tests that protect this

| Test | What it does |
|---|---|
| `UpdateCommitSyncContractTest` | states what update, commit and sync do, one case at a time |
| `SlotMergeTest`, `SlotMergeRandomTest` | the merge rules, and random models checked for lost changes |
| `TortureTest` | random edits, syncs, faults, crashes and restarts of several clients, compared with `ReferenceModel` |
| `DirectoryRandomTest` | random changes of three clients to one folder tree, offline and with undo; every document stays findable |
| `ServerRestartRandomTest` | a real server crashes or stops at any write of a call of three clients; no confirmed version, change or file is lost |
| `ProjectInvariants` | not a test but a checker that others call: ids, references and saved files of a project agree |
| `Emfstore1DataTest` | opens a server folder and a workspace that 1.9.0 wrote |
| `ScenarioPerformanceTest` | time, memory and number of calls of typical actions, with limits |
| `RegattaDayTest` | the same for a day of large result batches from several clients on one project |

To search for new problems, give the torture test more seeds:

```bash
xvfb-run -a ./mvnw -o -f releng/emfstore-parent/pom.xml verify -pl :org.eclipse.emf.emfstore.client.test -Dtest=TortureTest -Demfstore.torture.args="-Demfstore.torture.seeds=100 -Demfstore.torture.steps=200"
```

It prints the seed of a failure and shortens it to the fewest steps that still fail. `-Demfstore.torture.featuremaps=50` makes
half of the steps edits of feature maps; the default is 20 percent. `DirectoryRandomTest` takes `emfstore.folders.seed`,
`emfstore.folders.seeds` and `emfstore.folders.steps` in `-Demfstore.folders.args`. `ServerRestartRandomTest` in
`org.eclipse.emf.emfstore.server.test` takes `emfstore.restart.seed`, `emfstore.restart.seeds` and `emfstore.restart.steps` in
`-Demfstore.restart.args`.
