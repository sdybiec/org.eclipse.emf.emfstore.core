# Features new in 2.x

- [Sync](#sync)
- [News from the server](#news-from-the-server)
- [A read-only copy that stays up to date](#a-read-only-copy-that-stays-up-to-date)
- [A project's history](#a-projects-history)
- [Conflicts](#conflicts)
- [What is not committed yet](#what-is-not-committed-yet)
- [Attached files](#attached-files)
- [Duplicate keys](#duplicate-keys)
- [Commands that win or lose as a whole](#commands-that-win-or-lose-as-a-whole)
- [Changing the model while an update runs](#changing-the-model-while-an-update-runs)
- [Reading without a command](#reading-without-a-command)
- [Undo after a commit or update](#undo-after-a-commit-or-update)
- [Feature maps](#feature-maps)
- [Directories in a project](#directories-in-a-project)
- [Roles of a project's users](#roles-of-a-projects-users)
- [Several workspaces in one process](#several-workspaces-in-one-process)
- [Several programs on one computer](#several-programs-on-one-computer)
- [Slow networks and troubleshooting](#slow-networks-and-troubleshooting)
- [When something goes wrong](#when-something-goes-wrong)

[Settings](settings.md) lists every option with its default.

## Sync

With `update()` and `commit()`, another client can commit between the two calls. Your commit is then refused, and you have
to update again, any number of times. `sync()` does both as one step:

```java
ESSyncOptions options = new ESSyncOptions()
	.setLogMessage("Chapter 3")
	.setMaxLeaseWaitMs(30000)
	.setUpdateCallback(mineWins);
ESSyncResult result = project.sync(options, monitor);
```

The client first takes a **lease** on the project from the server. While it holds the lease, no other client can commit.
Others wait in line, first come first served. The client renews the lease while it works. If the client disappears, the
lease runs out after 30 seconds and the next one gets its turn.

| Option | Default | Meaning |
|---|---|---|
| `setMaxLeaseWaitMs` | 2 minutes | how long one attempt waits in line |
| `setMaxAttempts` | 3 | attempts if the lease can't be taken in time or is lost |
| `setRetryBackoffMs` | 500 ms | pause before the second attempt; doubles for each further one |
| `setLogMessage` | a default text | message of the commit |
| `setUpdateCallback` | no callback | decides conflicts, see below |
| `setCommitCheck` | no check | can stop the commit, see below |

- Call `sync()` outside any command, and not on a thread that must stay responsive: it may wait.
- Canceling the monitor ends the wait with an `OperationCanceledException`.
- If no attempt gets the lease, `sync()` throws an `ESLockTimeoutException`. Your changes stay local and pending.
- Plain `commit()` still works. It waits up to two minutes for a sync of another client to finish.

**Repairing the model.** An `ESSyncObserver`, registered at the extension point
`org.eclipse.emf.emfstore.client.syncObserver`, runs after the update and before the commit. The project is then exactly at
the latest version and nobody else can commit. This is the place to restore rules of your model that a merge can break, such
as unique names: one client makes the repair and the others receive it. A repair may run more than once, so it must not
change a model that is already correct.

*Since 2.13* the observer can also implement `ESAfterUpdateObserver`. It is then called after a plain `update()` that received
changes while there are uncommitted ones. No lease is held then, so it should only repair what the uncommitted changes brought.

**Stopping the commit.** *Since 2.4.* An observer can't stop a sync, but an `ESCommitCheck` can. It runs after the repairs, if
there is something to commit. This one refuses a commit while an element of the user has the key of another one:

```java
options.setCommitCheck((project, duplicateKeys, monitor) -> {
	for (ESDuplicateKey duplicate : duplicateKeys) {
		if (!duplicate.getLocalElements().isEmpty()) {
			throw new ESCommitRefusedException("Already in use: " + duplicate.getValues());
		}
	}
});
```

- `sync()` then throws the exception. Nothing is sent, and the project is free for other clients.
- The changes that the update received stay in the project, and yours stay uncommitted. Correct them and sync again.
- The check can look at anything in the project, not only at [duplicate keys](#duplicate-keys). It must not ask a person,
  because other clients wait for the sync to end.
- It only applies to that call of `sync()`. For a plain `commit()`, use `ESCommitCallback.inspectChanges`.

## News from the server

A client can hear at once that another client committed, instead of asking again and again with `isUpdated()`:

```java
ESProjectWatch watch = project.watch(new ESServerChangeListener() {
	public void newVersion(ESLocalProject project, ESPrimaryVersionSpec version, String author) {
		showOutOfDate(project, author);
	}

	public void projectDeleted(ESLocalProject project) {
		showDeleted(project);
	}
});
```

- **Only the news arrives, not the changes.** The local project stays as it is until you call `update()` or `sync()`.
- **Your own work is no news.** Versions that this local project commits or receives are not reported. Only versions of the
  project's own branch are.
- **The listener runs on a thread of EMFStore**, so switch to your user interface's thread, and return quickly.
- **`author` can be `null`.** The client then found the version by asking, for example after it was offline.
- **A deleted project stays on the client** with its content and its uncommitted changes. The watch ends.
- **It never asks the user to sign in.** While nobody is signed in, the watch waits. If the server forgot the session, for
  example after a restart, the watch signs in again with the password that the session holds, if there is one.

The watch reconnects by itself, and asks for the newest version each time, so it misses nothing. It also asks every five
minutes. That is the fallback for older servers, for servers that turned this off and for networks that hold the connection up;
`isConnected()` tells whether news arrive at once. It also keeps the session alive, as an open connection alone does not.

Close the watch when you no longer need it. Closing the project closes it too. Each watch uses one thread and one connection,
so one for each open project is enough.

## A read-only copy that stays up to date

An application that only shows a project, such as a web application at another site, can use a *replica* instead of a local
project. It keeps the newest version in memory and receives only the changes:

```java
ESReplica replica = server.openReplica(projectId, "site-berlin", password,
	new ESReplicaOptions()
		.setFolder(new File("/var/lib/shop/replica"))
		.setListener((changed, change) -> cache.drop(change)),
	null);

List<String> names = replica.read(model -> model.getAllModelElementsByClass(Product.class).stream()
	.map(Product::getName).toList());
```

`projectId` is `remoteProject.getGlobalProjectId().getId()`. Keep it in your configuration, because looking it up needs the
server.

- **Any number of threads can read at once, and each reader sees one version.** The model changes only while nobody reads, so
  a reader must be quick, unless there are [two copies](#two-copies-so-that-nobody-waits). Return values or copies, never elements of the model: they change with the next update.
- **`change` says what to drop from a cache:** the ids and classes of all elements that were created, changed or deleted. If
  `isReloaded()` is true, drop everything. `model.getVersion()` is the version a reader sees, which fits a cache key or an HTTP
  `ETag`.
- **It learns of a commit at once** through the [news from the server](#news-from-the-server), waits a second for further commits
  (`setCollectMs`) and then updates.
- **It survives an outage.** Readers go on with the last version. `getLastCurrent()` tells when that was known to be the newest,
  and `getProblem()` why it may not be now. The replica reconnects and catches up by itself.
- **With a folder, it also starts without the server.** It saves the model every five minutes (`setSaveIntervalMs`) and when it is
  closed, as a compressed XMI file, `replica.xmi.gz`. Without a folder, it loads the whole model at each start. Each replica needs a
  folder of its own.
- **It signs in by itself** with the password that it keeps in memory. Give it an account that can only read this project.
- **Whatever goes wrong with the model, it loads it again.** That happens if a change can't be applied, if the server was restored
  from a backup or no longer has the history since the replica's version, if your code changed the model by mistake, or if the
  checksum is wrong, which it checks every ten minutes (`setVerifyIntervalMs`).

### When the metamodel changes

When an administrator [upgrades the project](#upgrading-models-with-cambium), a replica loads the upgraded model, and readers
get elements of the new version. An application that can't read those tells the replica which packages it accepts:

```java
new ESReplicaOptions().setAcceptedPackages(ePackage -> ShopPackage.eNS_URI.equals(ePackage.getNsURI()))
```

Readers then go on with the last version before the upgrade, and `getProblem()` is an `ESPackageNotAcceptedException` with the
namespace URIs that were not accepted. `openReplica` fails with the same exception, and doesn't use a saved model with such a
package. So update the application soon after the server: until then it shows old data.

A saved model of an older version is [upgraded with Cambium](#upgrading-models-with-cambium) when the replica is opened, if the migrator is
installed in the application. Otherwise the replica loads the model from the server.

- The replica looks again every 15 minutes, because it has to load the whole model for that. `refresh()` looks at once.
- It notices an upgrade by the model's checksum, or else when a commit creates an element of the new version. The first version of a
  project has no checksum, so an upgrade before the first commit is noticed at that commit.

### Finding elements

`getModelElement(id)` and `getAllModelElementsByClass(Product.class)` don't search the whole model of a replica. For your own keys, add an
index:

```java
static final ESReplicaIndex<String, Product> BY_NUMBER = ESReplicaIndex.of(Product.class, Product::getNumber);

options.addIndex(BY_NUMBER);

List<String> names = replica.read(model -> model.find(BY_NUMBER, "4711").stream().map(Product::getName).toList());
```

- **A key depends only on the element itself:** its attributes and what it refers to. After an update, the replica computes the
  keys of the changed elements only. It wouldn't notice that a key built from the container's name is wrong now.
- **Keys needn't be unique,** and an element without a key, or for which your code fails, is left out. With `ofMany`, an element
  has several keys.
- **The order of the results isn't defined.** Sort them if a page shows them.

### Two copies, so that nobody waits

With one copy of the model, an update waits until all readers have returned, and new readers wait for the update. One slow
reader thus holds up everyone. `setTwoCopies(true)` avoids that: an update changes the copy that nobody reads, new readers
get that one, and the other copy follows once its last reader has returned. If the changes can't be applied, readers go on
with the old version while the replica loads the model again.

It takes nearly twice the memory, and each change is applied twice. Use it if updates are large, or if some readers take
long. The [measurements](../releng/performance/README.md#read-only-replicas) help to decide.

### Keeping finished views

A web application shows the same pages to many readers. `createViewCache` keeps the results until the model changes:

```java
static final ESReplicaView<String, String> PRODUCT_PAGE = ESReplicaView
    .<String, String>of("product page", (model, number) -> render(model.find(BY_NUMBER, number)))
    .dependingOn(Product.class, Category.class);

ESReplicaViewCache views = replica.createViewCache(200_000_000); // bytes

String page = views.get(PRODUCT_PAGE, "4711");
```

- **A result is never older than what a reader can see.** The cache knows which version of the model each result was computed
  from, and checks on each request whether an element of the view's classes changed since.
- **Name all classes that the view reads,** also of elements that it reaches through references and containers. If one is
  missing, readers get old results. The cache refuses a view that asks the model itself for another class, but can't see what
  happens on the way through references. `setCheckResults(true)` finds such mistakes in your tests: it computes each view
  again and compares. Without `dependingOn`, a view is computed again after every new version, which is always right.
- **The parameter contains all else that the result depends on,** such as the reader's role and language. Otherwise, one
  reader gets what another one may see.
- **Results are shared,** so don't change them, and don't return elements of the model.
- **If many readers ask for the same view at once, it is computed once,** and the others wait for it. A cached result is
  returned even during an update.
- **Call `get` outside `replica.read`.** Within a read, the result fits the version of that read, but readers don't wait for each
  other, so each may compute it. After a commit, when all open pages ask at once, that can cost many times as much.
- **Memory:** when the limit is reached, the results that weren't used for the longest time go first. The size of strings and
  byte arrays is known. For other results, tell it with `withSize`.

`createViewCache(maxBytes)` suits most applications. `ESReplicaViewCacheOptions` offers more ways to drop results, which can be
combined:

```java
ESReplicaViewCache views = replica.createViewCache(new ESReplicaViewCacheOptions()
    .setMaxBytes(200_000_000)
    .setExpireAfterAccess(Duration.ofMinutes(30)));
```

| Option | What it does | Use it when |
|---|---|---|
| `setMaxBytes` | limits the memory | normally |
| `setMaxEntries` | limits the number of results, instead of the memory | results have about the same size, or their size isn't known |
| `setExpireAfterAccess` | drops what nobody asked for in this time | the memory should become free again after a busy time |
| `setExpireAfterWrite` | computes a result again after this time | a view also depends on something outside the model, such as the date |
| `setSoftValues` | lets the Java virtual machine drop results when it runs short of memory | only as a safety net, in addition to a limit |

None of them is needed to get up-to-date results. If `getEvictions()` grows quickly, the limit is too low. Results that expired
leave the memory while the cache is used, not at a fixed time. The cache is built on [Guava's](https://github.com/google/guava/wiki/CachesExplained).

Measure before you add a cache. With an index, a simple page takes only microseconds to compute. A cache pays off for views
that search or sort many elements.

A replica holds the whole project, including parts that a web page never shows. It always follows the main branch. It has no local
changes, undo, history or attached files; use a local project for those. Each replica uses two threads and one connection.

If the application runs at a site that must not reach the server, put a
[read-only proxy](administration.md#a-read-only-proxy) in between.

The bundle [`org.eclipse.emf.emfstore.example.website`](../bundles/org.eclipse.emf.emfstore.example.website/README.md) is a small
web site built this way. Its pages update themselves after a commit.

## A project's history

The view *History Browser* in Eclipse lists the versions of a project, newest first, with who committed them, when, and what
changed. *Show History* in the menu of a project or of an element opens it. For an element, it lists the versions that
changed the element, however old they are.

- **It keeps itself up to date.** New versions appear when anyone commits. While you read older versions, the page stays.
- **Your own changes** that weren't sent yet are the entry *Local revision* at the top. The tag `BASE` marks the version
  that your copy is based on.
- **Without a connection** the view says so in its title and still lists your own changes.
- ***Go to revision...*** takes the number of a version or a tag.
- ***Link with Navigator*** makes the view follow what you select elsewhere.

There are four ways to get the state of the model in a version, all in the version's menu:

| Command | Result |
| --- | --- |
| Checkout this revision | A new copy of the project in the workspace, as it was in that version |
| Save this revision as... | An XMI file with the model as it was. The workspace doesn't change. |
| Revert to this revision... | A new copy of the newest version, in which everything after that version is undone. Commit it to go back. |
| Compare Revisions | The differences between two selected versions. It needs the feature *HistoryBrowserComparator*. |

*Add tag* gives a version a name, such as `race-1-final`, to find it again.

Applications do the same with `ESLocalProject.getHistoryInfos` and `ESRemoteProject.fetch`. `fetch` returns the project as
it was in a version, without adding it to the workspace.

The server may no longer have the changes of old versions; see
[Storage and history](administration.md#storage-and-history). Such versions are listed without changes.

## Conflicts

EMFStore 1.x compared recorded operations. 2.0 compares three versions of each **property**: the one both users started from,
yours and theirs. There is a conflict only if both changed the same property to different values, if one deleted something
the other changed, or if both changes together would break the model, for example by putting an element inside itself.

Two changes that don't conflict are merged without asking. This includes changes to different properties of
one element, elements that both users added to one list, and the same change made by both.

Your `ESUpdateCallback` decides the conflicts. This one keeps the local side:

```java
ESUpdateCallback mineWins = new ESUpdateCallback() {
	public boolean inspectChanges(ESLocalProject project, List<ESChangePackage> changes,
		ESModelElementIdToEObjectMapping ids) {
		return true;
	}

	public void noChangesOnServer() {
	}

	public boolean conflictOccurred(ESConflictSet conflicts, IProgressMonitor monitor) {
		for (ESConflict conflict : conflicts.getConflicts()) {
			conflict.keepLocal();
		}
		return true;
	}
};
```

`keepRemote()` keeps their side. If you return `false`, the update stops with an `ESConflictException`, and the project stays as
it was. The exception has the conflicts, so you can ask the user and then update again.

*Since 2.6: `keepLocal()`, `keepRemote()`, `ESConflictException` and `getRemoteState()`. Before, use `resolveConflict`.*

- **A conflict has two outcomes.** If you accept any of its local operations, your side wins; if you accept none, theirs does.
- **`getLinkedElements()`** returns the ids of all elements a conflict decides. Show them as one choice, and don't work out
  groups from the operations.
- **To show a conflict**, `ESOperation.getElementChanges()` names the elements and features that each side changed. Read your
  value from the project and theirs from `conflicts.getRemoteValue(id, feature)`. *Before 2.13,* or for a feature map, find the
  element in `conflicts.getRemoteState()`, which copies the whole project.
- **The callback can be called again** in the same update, with conflicts that only arise from how the first were resolved.
- **During a sync** the callback runs while others wait, so it should decide without asking a person.

**Lists that both users reordered.** By default the order of the server wins, and elements that only you added follow. Set
`-Demfstore.merge.order` to `mine-first` for the opposite, or to `report` to get a conflict.

The merge of 1.x is still there: `-Demfstore.merge=operations`.

## What is not committed yet

*Since 2.6.* `ESLocalProject.getUncommittedChanges()` tells what the local changes do to each element, for example to mark new and
changed elements in a tree:

```java
for (ESElementChange change : project.getUncommittedChanges()) {
	mark(change.getElementId(), change.getKind()); // CREATED, DELETED or CHANGED
}
```

- `getFeatureName()` is the feature that changed.
- `getCause()` is set if the change only follows from creating or deleting another element, as for the elements inside it.
- `getUncommittedOperationCount()` is fast. Compare it to find out whether to read the changes again.
- `getCommittedState()` returns a copy of the project without the local changes, to show the values from before.

The operations in a project's history describe themselves in the same way.

## Committing some of the local changes

*Since 2.12.* An application that keeps several documents in one project can commit or discard the changes of one document
and keep those of the others:

```java
int before = project.getUncommittedOperationCount();
// the user changes the orders
List<String> ids = new ArrayList<>();
for (ESOperation operation : project.getUncommittedOperations(before)) {
	ids.add(operation.getId());
}
project.commitOperations(ids, "Changed the orders", null, monitor);
```

- `commitOperations` sends only the operations named and keeps the others as local changes.
- `undoOperations` undoes only the operations named.
- Both throw an `ESDependentOperationsException` and change nothing if the operations can't be separated from the others,
  for example a link to an element that another local operation created. `canCommitOperations` tells beforehand.
- `commitOperations` never updates. If the server has a newer version, it throws an `ESUpdateRequiredException`.
- An operation keeps its id when the local copy is saved and opened again. An update merges the operations with the changes
  of others and gives them new ids.
- Both try the result on copies of the project first, so on a large project they take longer than a normal commit or undo.

## Links to other resources

When an element of a project links to an element of another resource, such as a file open in another editor, EMFStore moves
that element's whole containment tree into the project. *Since 2.12*, an application can turn this off:

```java
project.setLinksToOtherResourcesAllowed(true);
```

- The linked element stays in its resource, and the link is no local change. Lists are recorded as they look without such
  links.
- Take the links out before you save, commit or update the project, for example after asking the user whether to copy the
  linked elements. Other users don't get such a link, and a commit fails because the checksums differ.
- The setting isn't saved. Make it each time the workspace is opened.
- Elements in no resource, such as new ones, are still added to the project.

## Attached files

*Since 2.6.* Files that belong to a project, but not into its model, can be attached to it. The model refers to a file by an id
that you choose, such as the hash of its content:

```java
ESAttachments attachments = project.getAttachments();
attachments.add(id, file);          // copies the file
attachments.upload(monitor);        // sends it, before the commit that refers to it
File copy = attachments.getFile(id, monitor); // from the local copy, or from the server
```

A commit also sends attached files, but only logs a failure. `upload` throws an exception, so you can stop before the commit.

## Duplicate keys

*Since 2.1.* A reference can name attributes of its elements as their key, with `eKeys` in the Ecore model. The key should be
unique in the list. Two users who both add an item with the code `A1` break that rule without a conflict: they added two
different elements, and the merge keeps both. EMFStore tells you, and leaves the rest to you:

```java
public class DuplicateKeys implements ESDuplicateKeyObserver {
	public void duplicateKeysFound(ESLocalProject project, List<ESDuplicateKey> duplicates,
		IProgressMonitor monitor) {
		for (ESDuplicateKey duplicate : duplicates) {
			show(duplicate.getOwner(), duplicate.getReference(), duplicate.getValues(), duplicate.getElements());
		}
	}
}
```

Register it in your `plugin.xml`:

```xml
<extension point="org.eclipse.emf.emfstore.client.duplicateKeyObserver">
	<observer duplicateKeyObserver="com.example.DuplicateKeys"/>
</extension>
```

Duplicates are also logged as a warning, with or without an observer.

- **When:** after an update that received changes, before a commit, and once in a `sync()`, between its update and its commit.
  `ESSyncResult.getDuplicateKeys()` returns them too.
- **What:** only duplicates that the received or the uncommitted changes have a part in. `ESLocalProject.findDuplicateKeys()`
  finds all, also the old ones.
- **Whose:** `getLocalElements()` and `getIncomingElements()` tell which elements your changes and the received ones added or
  gave the key.
- **It never stops anything.** The update, commit or sync goes on, whatever the observer does. To stop a sync, use an
  [`ESCommitCheck`](#sync). A repair that the observer makes before a commit or in a sync is sent with it.

A reference with several keys compares all of them together. Elements with no key filled in are left out, so two new items
without a code are no duplicate. A number that has its default value counts as not filled in. Values are compared exactly.

Turn it off with `-Demfstore.duplicateKeys=off`.

## Commands that win or lose as a whole

Suppose a command renames an element and updates a text that mentions it. If only the rename conflicts, a merge could
keep one change and drop the other. Let the command implement `ESAtomicCommand`, which has no methods:

```java
public class RenameCommand extends ChangeCommand implements ESAtomicCommand {
```

Its changes are then recorded as one operation, and a conflict in any of them decides all of them. A compound command is
atomic if any command in it is.

## Changing the model while an update runs

Many applications have listeners that react to a change with another change. If such a listener runs while an update applies
the changes of others, its own change is neither recorded nor on the server. In 1.x the project then differed from the
server without notice, and some later update failed with a checksum error.

2.0 detects this. The update is undone completely, and an `ESForeignChangeException` names the class, the element and the
feature. To fix the listener:

- make values that can be computed `transient`, so they aren't part of the shared model, or
- postpone the change until the update is done:

```java
public void notifyChanged(Notification notification) {
	if (project.isApplyingChanges()) {
		project.runAfterIncomingChanges(() -> updateSummary());
	} else {
		updateSummary();
	}
}
```

The postponed change is recorded like any other edit. `foreignChanges` sets what happens to other changes: `report`, the
default, applies the incoming changes and then fails; `strict` fails at the first one, which gives the most useful stack trace;
`off` doesn't look.

Changing the model from another thread during an update fails too.

## Reading without a command

With a transactional editing domain, a command that only reads still opens a write transaction. It blocks others and can
send notifications. Read like this:

```java
int size = RunESCommand.runReadOnly(() -> project.getModelElements().size());
```

This waits until another thread's write transaction has finished, and doesn't touch the undo history. Without a transactional
editing domain it calls your code directly. An exception reaches the caller; `runWithResult` logs it instead.

EMFStore's own API reads this way.

## Undo after a commit or update

By default the undo history is cleared after each commit and update, as in 1.x. Set `keepUndoAcrossSync` to `true` to keep it:

```xml
<extension point="org.eclipse.emf.emfstore.client.changeRecordingOptions">
   <RecordingOptions keepUndoAcrossSync="true"/>
</extension>
```

An undo is recorded as a new change, so it reaches the other users with the next commit. If an update brings in changes to
something that a command touched, that command and all older ones leave the history, because undoing them could damage the
model. An `ESUndoHistoryObserver` is told how many. The redo history is always cleared.

## Feature maps

EMFStore 1.x could share elements with filled feature maps but not record edits in them. 2.0 records, sends and merges such
edits, including references to elements of other packages and mixed text. You don't need to configure anything. If you have data from 1.x
with feature maps, read [the note in the migration guide](migrating-from-1.x.md#projects-with-feature-maps).

## Directories in a project

The optional feature *EMFStore Project Folders* (`org.eclipse.emf.emfstore.client.directory.feature`) adds a tree of named
directories to a project. The tree is part of the model, so it has history, works offline and is merged like everything else.

```java
ProjectDirectories.ensureRoot(project);          // before you share the project
project.shareProject(session, monitor);

Directory reports = ProjectDirectories.mkdirs(project, "/reports/2026");
ProjectDirectories.add(project, reports, "summary", document);
Node node = ProjectDirectories.find(project, "/reports/2026/summary");
ProjectDirectories.move(project, node, archive, null);
```

- Names are unique in a directory. Case matters. `/`, `.` and `..` aren't allowed as names.
- `add` moves the model element into the tree; it keeps its id and references. `getUnfiled` lists top-level elements that
  aren't in the tree.
- Deleting a directory deletes the elements in it.
- If one user deletes an entry and another moves or renames it, that is a conflict. If the change wins, the entry and its model
  element stay.
- If two users give the same name offline, the one who updates second gets their own entry renamed to `name (2)`, by
  `update()` as well as `sync()`. *Before 2.13 only `sync()` did this.* A clash between entries that are already committed is
  settled by the next `sync()`.
- **There are no access rights per directory.** Whoever may read a project may read all of it.

`PrototypeMigration` converts trees made with an earlier prototype of this bundle.

## Upgrading models with Cambium

The optional feature *EMFStore Cambium Migration* (`org.eclipse.emf.emfstore.migration.cambium.feature`) upgrades stored
projects to a new version of your metamodel with [Cambium](https://sdybiec.github.io/EMF-Model-Evolution/). It includes the Cambium
runtime.

**On a server**, install the feature and the bundles with your metamodel's versions and upgrade steps. The migrator finds them
through Cambium's extension points `emodel_evolution` and `emodel_migrator`. Then follow
[Upgrading stored models](administration.md#upgrading-stored-models).

**On a client**, install the same in your application. When EMFStore opens a workspace, it upgrades the local copies in it that
are stored under an older version, with their uncommitted changes. This also works offline.

- Upgraders that you register in code (`CambiumUpgraders.getDefault().register(…)`) have to be registered before the workspace
  is opened.
- Each upgraded copy is kept as it was, without its attachments, in the folder `before-upgrade` in the workspace. It is deleted
  together with the local project, or replaced by the next upgrade.
- If a copy can't be upgraded, the workspace isn't opened: `ESWorkspaceProvider.INSTANCE.getWorkspace()` throws an
  `IllegalStateException` that names the copy. That copy is left as it was, so the older version of the application can still
  open it. Copies that were already upgraded stay upgraded.
- **Upgrade the server too.** Until server and client have the same version, the server refuses commits with an
  `ESDifferentBaseVersionException`. Nothing is stored, and the local copy keeps its changes. The server can only tell if it
  works out checksums (extension point `org.eclipse.emf.emfstore.server.computeChecksum`, on by default).

To upgrade a single copy yourself, while no client has it open:

```java
boolean upgraded = new CambiumMigrator().migrate(folder);   // the project's folder, ps-…, in the workspace
```

What is upgraded:

- **States** go through your upgrade steps. Elements keep their ids. This includes documents in
  project folders. Each document goes through the steps on its own; a step sees a proxy for an element of another one, and
  the reference leads to that element again afterward.
- **History:** changes get the new names of features, also of entries in feature maps. Changes to a feature that no longer
  exists are removed.
- **Checksums** are worked out again for every version and branch.

What to know:

- **Steps that compute values** can't change the history, so it no longer leads to the upgraded states. The log names the
  versions. The newest version is right, but updating a copy of an older one fails with a checksum error; check it out again.
  With such steps, let users commit before the upgrade: a commit of upgraded offline changes can be refused.
- **Memory:** a project is upgraded with its whole history in memory.

The feature is under the Eclipse Public License 2.0, unlike the rest of EMFStore.

## Roles of a project's users

An application can let a project's administrators decide who may use it:

```java
ESRemoteProject project = localProject.getRemoteProject();
Map<String, ESProjectRole> roles = project.getUserRoles(session, monitor);
project.setUserRole(session, "alice", ESProjectRole.WRITER, monitor);
project.removeUserRole(session, "bob", monitor);
```

| Role | May |
|---|---|
| `READER` | check out, update, look at the history |
| `WRITER` | also commit |
| `ADMINISTRATOR` | also delete the project, and change roles |

- The session must belong to an administrator of the project or of the server. Whether project administrators may change
  roles is a setting of the server, `emfstore.accesscontrol.projectadmin`; by default they may.
- Only a server administrator can change or remove a project administrator. Project administrators can't step down either.
- `getUserRoles` lists the roles given to users themselves. Members of groups and server administrators can have access
  without being listed.
- If the server has no user with the name, the calls throw an `ESUnknownUserException`. So a project administrator can find
  out whether a name exists on the server.

## Several workspaces in one process

A server application such as a web app needs one client workspace per user:

```java
ESWorkspaceHandle workspace = ESWorkspaceProvider.open(userName); // at login

try (ESWorkspaceScope scope = workspace.bind()) {                 // for each request
	ESWorkspaceProvider.INSTANCE.getWorkspace().getLocalProjects();
}

workspace.close();                                                // at logout
```

*Since 2.6. Before, this needed internal classes, which still work.*


- Each named workspace has its own folder, editing domain and command stack.
- `ESWorkspaceProvider.INSTANCE` returns the workspace bound to the current thread. Threads don't inherit it; bind it again in
  a thread you start.
- Start the process with `-Dorg.eclipse.emf.emfstore.client.multipleWorkspaces=true`. A thread without a workspace then gets an error.
  Otherwise it would use the default workspace, which could show one user another user's data.
- `ESWorkspaceProvider.disposeUnused(idleMillis)` removes workspaces from memory that no session has open. Call it now and
  then.
- Let only one thread at a time change a workspace, or use a transactional editing domain.

## Several programs on one computer

Each program needs a workspace directory of its own. A program keeps the list of its local projects in memory and writes it as a
whole, so with a shared directory the one that saves last would drop the projects that the other one added, and with them their
uncommitted changes. Two programs of the same user share `~/.emfstore/client/profiles/default` unless you give them

- another profile, with the argument `-profile=<name>`, or another path, with `-EMFStoreHome=<path>`, or
- a location provider, with the extension point `org.eclipse.emf.emfstore.client.workspaceLocationProvider`.

*Since 2.16.5*, a program can't open a workspace that another one uses. It gets an `IllegalStateException` with the directory in its
message. This is also so if the same program is started twice. The lock ends with the program, also after a crash. Where the file
system has no locks, a warning is logged instead.

## Slow networks and troubleshooting

Requests are compressed and streamed, and a client reuses its connection.

- On a slow connection, `-Demfstore.connection.http.compression=9` on the client makes the data about 10% smaller than the
  default, 6. On a fast local network, `0` saves processor time.
- `-Demfstore.connection.http.encoding=xmi` on the client sends models as XML text in place of EMF's binary format, so you can
  read them when you look into a problem. The server answers in the same way.

## When something goes wrong

| Exception | Meaning | What to do |
|---|---|---|
| `ESForeignChangeException` | Other code changed the model during an update. The update was undone. | Fix the listener it names, see [above](#changing-the-model-while-an-update-runs). |
| `ESRecordingFailedException` | A command made a change that can't be recorded. If `isRolledBack()`, nothing was changed. | Fix the command. If it wasn't rolled back, see the next row. |
| `ESUnrecordedChangesException` | The project has changes that were never recorded, so it can't be synced any more. | Check the project out again. Changes since the last commit are lost. |
| `ESConflictException` | The update callback left a conflict open. The project was not changed. | Decide the [conflicts](#conflicts) and update again. |
| `ESLoginFailedException` | Signing in failed: a wrong user name or password, too many wrong ones, or a disabled account. | Read the message, and ask for the password again. |
| `ESAccessDeniedException`, but not the one above | The server refused the call. | If `isSessionExpired()`, sign in again. Otherwise the user lacks the right, or the client is too old for the server, which the message says. |
| `ESReplicaFolderException` | A [read-only copy](#a-read-only-copy-that-stays-up-to-date) can't use its folder. | If `isInUse()`, give each copy a folder of its own. Otherwise the folder can't be created or written to. |
| `ESConnectionException` | The server can't be reached. | Try again later. |
| `ESProjectNotFoundException` | The server has no such project. | It was deleted. Keep or delete the local copy. |
| `ESFileTransferException` | An [attached file](#attached-files) can't be stored, sent or received. | The message says why. |
| `ESLockTimeoutException` | Others were syncing the whole time. | Try again later. Nothing is lost. |
| `ESLockExpiredException`, `ESNotLockOwnerException` | The client lost its lease, for example after a pause of the computer. | `sync()` tries again itself. |
| `ESDifferentBaseVersionException` | Client and server have different versions of the model. Nothing was stored. | [Upgrade the other one too](#upgrading-models-with-cambium). |
| `ESException` about a checksum | The project differs from the server's. The update was undone. | Check the project out again, and please report how it happened. |

A failed update restores the project, its element ids and its pending changes. A crash while files are written leaves either
the old or the new files of a project, never a mix.
