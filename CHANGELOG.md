# Change log

## 2.16.5 (unreleased)

### Changed

- **Folders:** if one user moves or renames a directory while another deletes it or a directory around it, and the move wins, the
  directory now keeps everything in it. Before, it came back empty.
- **Large updates** are faster and allocate less memory, most of all for a client that was offline for long. The check for
  listeners that change the model meanwhile (`emfstore.foreignChanges`) does less work for each change and finds the same.

## 2.16.4 (2027-01-02)

### Added

- The server can compress stored changes and project states, with the setting `emfstore.persistence.compression`. Project states
  get about 4 times smaller and changes 3 to 8 times or more. New servers compress. Existing ones do it once you add the setting,
  because servers up to 2.16.3 can't read compressed files. The new command `storage-convert` compresses or uncompresses what is
  stored already, while the server runs. See [Less space for the same
  history](docs/administration.md#less-space-for-the-same-history) and [what we
  measured](releng/performance/README.md#stored-files-and-compression).

### Fixed

- **Folders:** if one user moved or renamed an entry while another deleted it or its directory, and the move won, the entry came
  back without its document. Now the document comes back with it.
- The same goes for any model: if a merge keeps an element that one side deleted, it also keeps what the element must contain,
  that is the contents of a containment reference with `lowerBound="1"` and `upperBound="1"`. Nothing else changes: other
  contents that only the deletion touched stay deleted.
- **Undo:** EMFStore commands that ran inside a `ChangeCommand` or `RecordingCommand`, such as `ProjectDirectories.add` or
  `RunESCommand.run`, were in the undo history by themselves too. With a transactional editing domain the second undo reverted
  the same changes again; without one, older commands could no longer be undone. They are now part of the outer command.
- **Undo** no longer reverts a login or logout. With a transactional editing domain, Undo after signing in signed the user out.
- **Feature maps:** replacing an entry of a feature map by one of another feature could leave the old element in EMFStore's id
  maps, and links to it in the model. EMF reports such a change wrongly. With a `ChangeCommand`, EMF itself still fails for
  this; remove the entry and add another one there.

## 2.16.3 (2027-01-02)

### Added

- Setting `emfstore.checksum.timezone` for the server. A server that moves to a computer or container in another time zone needs
  it if its models have dates. See [Time zone](docs/administration.md#time-zone).

### Fixed

- A server and its clients can be in different time zones. If a model had a date (`EDate`), its checksum depended on the time zone
  of the computer. A commit then failed with "Commit cancelled by checksum error handler due to invalid checksum", though the
  server had stored it, and updates failed too. 1.9.0 has the same mistake. Clients now compute checksums in the server's time
  zone, which the server tells them, so the stored checksums stay valid. Both the server and the clients need this version.
- `emfstore.serialization.allow` in the server's `es.properties` also applies to values in stored changes. The server read them
  only if the classes were named in the system property, and otherwise reported versions as damaged.

## 2.16.2 (2027-01-01)

### Changed

- A web client's commit that is refused because too many others commit gets status 423, as when its turn doesn't come in time. It
  was 503, which now only says that the server is in maintenance or stopping, so that a program can tell its user which it is.

## 2.16.1 (2027-01-01)

### Fixed

- The web client opens projects whose models have data types of their own with objects as values. It failed with "The references
  of the changed elements contradict each other", because it compared such values as objects and never found two of them equal.
  They are now equal if their text is.
- Commits of web clients wait in the same line as the syncs of desktop clients. Each one merges with the whole project and started
  again when another one was faster, so with several clients that commit often most of that work was lost, and some got status
  503. In a large project, it could take over a minute until six busy clients had each other's edits. Now each commit is merged
  once. It gets status 423 if its turn doesn't come within `emfstore.lease.commitWait`, and 503 if 25 others are at it already.

## 2.16.0 (2027-01-01)

### Added

- Web clients can work without a connection. The package `emfstore-web-client` keeps copies of projects and saved edits in the
  browser, where they outlive the page. Later it commits them, each commit only once. See
  [Working without a connection](docs/web-clients.md#working-without-a-connection).
- A web client's merge can name a commit whose answer got lost, so that `update` no longer has to send it again and store it.
- The server answers with status 422 if a web client's edits were made with another version of the model. Before, edits of existing
  elements were applied to the new version wherever the names of the features were the same.

### Fixed

- A web client that follows a project and has edits when it connects learns of versions that came before. It was
  only told of later ones.
- A client whose session has ended always learns it, and signs in again. The server refused such a call before all of it had
  arrived, and the client could then see a lost connection instead, mostly on Windows.
- A command that deletes an element and then links an element that it referred to with another one is recorded in that order.
  The deletion took the removal of the old link with it, behind the new one, so the server and other clients lost the new link,
  and the client's next commit or update was refused for a wrong checksum.

## 2.15.0 (2027-01-01)

### Changed

- The interface for web clients speaks HTTP/2. Before, a browser with six projects open, in all its tabs together, waited for
  good at its next request, because browsers open only six connections to a server over HTTP/1.1. Browsers choose HTTP/2 by
  themselves. A web server in front has to offer it too. See [Web clients](docs/web-clients.md#limits).
- The server feature and the p2 site contain Jetty 12.1.12. Jetty's bundles for HTTP/2 need it, and older Eclipse releases than
  2026-09 have an older one. Both versions can be installed together.

### Fixed

- A web client that sends a large commit after its session has ended, or one that is too large, always learns the reason. The
  server refused such a request before reading it, and the client could then see a lost connection instead.

## 2.14.0 (2027-01-01)

### Added

- Programs in a browser can open projects, edit them and follow the changes of others. The server offers them an HTTPS interface with JSON on its
  own port, with the users and rights that desktop clients have. It is off until `emfstore.web.port` is set. The TypeScript
  package in `web/client` keeps a project as a live [Sapwood](https://github.com/sdybiec/sapwood) model, sends the
  edits and gets the merged result. It can also bring in newer versions without committing, ask about conflicts, and go back to
  earlier edits. The server merges with the code that desktop clients use. Editing without a connection isn't
  possible yet. See [Web clients](docs/web-clients.md).

## 2.13.2 (2026-12-31)

### Security

- The server no longer opens addresses that a request contains. For an object of an unknown package, or a reference to another
  file, it opened the address that the sender wrote, such as a web address in the server's network or a file on the server. A
  login is enough of a request, so no account was needed. All 2.x versions before this one are affected.

### Changed

- A replica saves its model as a compressed XMI file, `replica.xmi.gz`, instead of `replica.bin`. With the migrator for Cambium
  in the application, the saved model is upgraded when the replica is opened. The old file isn't read: the first start after the
  update loads the model from the server, so the server has to be reachable then.
- A server or client that finds data of a newer version of EMFStore says so, in the log or in the error it throws. A server used
  to report only that it couldn't load its data, and a client failed later with an unrelated error.

## 2.13.1 (2026-12-30)

### Fixed

- With `ESLocalProject.setLinksToOtherResourcesAllowed(true)`, an edit to a list no longer takes longer the longer the list
  is. Since 2.12.0 each edit checked every element of the list and made an unused id for it.
- `ESLocalProject.getUncommittedOperations(from)` reads only the operations it returns, from the end of the list. It used to
  read all uncommitted operations, so an application that asked after each edit got slower with every edit.

## 2.13.0 (2026-12-30)

### Added

- `ESConflictSet.getRemoteValue` gives the server's value of one feature in a conflict without copying the project, which
  `getRemoteState` does.
- An `ESAfterUpdateObserver` can repair the model after an update that isn't part of a sync.

### Changed

- An update with local changes no longer copies the whole project to find the conflicts. It copies the elements that the
  changes involve. In a project of 30,000 elements, finding one conflict and reading the server's value takes 11 ms instead
  of 153 ms.

### Removed

- The migrator for Edapt (`org.eclipse.emf.emfstore.migration.edapt.feature`). Use Cambium to upgrade stored models. If you have data
  that needs an upgrade with Edapt, do that with 2.12 first, see
  [Upgrading stored models](docs/administration.md#upgrading-stored-models).

### Fixed

- Project folders: if two users give the same name, `update()` now renames the entry of the user who updates, as `sync()` did
  already. Before, both entries kept the name until the next sync.
- The merge by operation (`emfstore.merge=operations`) keeps a deletion that was undone together with its undo. Rejecting
  such a deletion in a conflict used to leave the added back element, and the server could refuse the next commit. The
  default merge by property isn't affected.

## 2.12.0 (2026-12-30)

### Added

- `ESLocalProject.commitOperations` and `undoOperations` commit or undo some of the local changes and keep the others, for
  applications that keep several documents in one project. `getUncommittedOperations` and `ESOperation.getId` tell the
  changes apart. See [Committing some of the local changes](docs/features.md#committing-some-of-the-local-changes).
- `ESLocalProject.setLinksToOtherResourcesAllowed` leaves an element of another resource where it is when the project links
  to it. By default EMFStore moves the element's whole tree into the project, even from a file open in another editor. See
  [Links to other resources](docs/features.md#links-to-other-resources).

## 2.11.2 (2026-12-30)

### Fixed

- Upgrading models with Cambium also upgrades documents in project folders, and projects with several top elements.
  Before, one such project stopped the upgrade of all projects on the server. Nothing was changed then, so just upgrade
  again. A client's local copy with folders wasn't upgraded either. See
  [Upgrading models with Cambium](docs/features.md#upgrading-models-with-cambium).

## 2.11.1 (2026-12-29)

EMFStore itself is the same as in 2.11.0, so there is no need to update.

### Changed

- The published files are now exactly those that the tests ran on. Before, a release built them again. See
  [Making a release](docs/releasing.md).

## 2.11.0 (2026-12-29)

### Added

- An nginx configuration that lets only read-only copies through to a server, for sites that must not reach it. See
  [A read-only proxy](docs/administration.md#a-read-only-proxy).
- An example of a web site on a read-only copy, whose pages update themselves after a commit. See its
  [README](bundles/org.eclipse.emf.emfstore.example.website/README.md) and the
  [measurements](releng/performance/README.md#a-web-site-on-a-read-only-copy).
- `ESReplicaViewCacheOptions` choose which finished views a cache drops, and when: a limit in bytes or in entries, a time without
  use, a time since they were computed, or a shortage of memory. `getEvictions()` counts them. See
  [Keeping finished views](docs/features.md#keeping-finished-views).

### Changed

- The cache for finished views is built on Guava's cache. It behaves as before.

### Fixed

- When a proxy refuses a commit or another large call, the error names its answer, such as "HTTP 403 Forbidden". It only said
  "Server rejected operation".
- A client that connected just when the server stopped could wait for an answer that never came: up to a minute for a watch or a
  read-only copy, and up to ten minutes for a commit or another call. The server now closes such connections. A watch also
  gives up after ten seconds, which helps with older servers.
- A project that is deleted just while a watch or a read-only copy connects is reported as deleted. They could lose the message and
  then only get "access denied" from the server.

## 2.10.0 (2026-12-28)

### Added

- `ESLoginFailedException` tells a refused user name or password from a missing right. Both were an `ESAccessDeniedException`
  before, and the new exception is a subclass of it, so code that catches that still works. Code that catches the internal `AccessControlException` when it
  signs in has to be changed. Older servers can stay.
- `ESReplicaFolderException` says that a read-only copy can't use its folder, and whether another copy uses it.

### Fixed

- A watch or a read-only copy that connects while the server is stopping comes back soon after the server starts again. It could
  wait 5 minutes (`emfstore.watch.pollInterval`), because the stopping server said that it offers no news.
- A read-only copy whose saved file is no copy at all no longer leaves that file open. On Windows it could then not save its
  model again until the garbage collector had run.

## 2.9.0 (2026-12-27)

### Added

- An application can tell a read-only copy which versions of its metamodel it reads: `ESReplicaOptions.setAcceptedPackages`. When
  the project on the server is upgraded, the copy then keeps its last version instead of the upgraded one. See
  [When the metamodel changes](docs/features.md#when-the-metamodel-changes).

### Fixed

- `ESReplica.getProblem` also tells when a read-only copy can't read the model it receives, for example because the application
  doesn't have its metamodel. `ESServer.openReplica` and `ESReplica.refresh` throw an `ESException` then.
  A failed refresh stays a problem until an update succeeds.

## 2.8.0 (2026-12-27)

### Added

- A read-only copy can keep two copies of the model, so that readers never wait for an update: `ESReplicaOptions.setTwoCopies`. See
  [Two copies, so that nobody waits](docs/features.md#two-copies-so-that-nobody-waits).
- A read-only copy finds elements by keys of your own, such as an article number, without searching the model:
  `ESReplicaIndex` and `ESReplicaModel.find`. See [Finding elements](docs/features.md#finding-elements).
- A cache for what an application computes from a read-only copy, such as pages. It knows after each update which results are
  still right: `ESReplica.createViewCache`. See [Keeping finished views](docs/features.md#keeping-finished-views).

### Improved

- `getAllModelElementsByClass` of a read-only copy no longer searches the whole model.
- A reader within a reader of a read-only copy sees the same version.

### Fixed

- When only a value in a map changed, `ESReplicaChange` named the entry of the map, but not the element that has the map.

## 2.7.0 (2026-12-27)

### Added

- A read-only copy of a project that stays up to date, for applications that only read, such as a web application at another
  site: `ESServer.openReplica`. It receives only the changes, serves many threads at once, and tells which elements changed. See
  [A read-only copy that stays up to date](docs/features.md#a-read-only-copy-that-stays-up-to-date).

## 2.6.0 (2026-12-27)

### Added

- Applications no longer need EMFStore's internal classes for these:
  - **Conflicts:** `ESConflict.keepLocal` and `keepRemote`, `ESOperation.getElementChanges` and `ESConflictSet.getRemoteState`. See
    [Conflicts](docs/features.md#conflicts).
  - **Local changes:** `ESLocalProject.getUncommittedChanges`, `getUncommittedOperationCount` and `getCommittedState`. See
    [What is not committed yet](docs/features.md#what-is-not-committed-yet).
  - **Attached files:** `ESLocalProject.getAttachments`. See [Attached files](docs/features.md#attached-files).
  - **One workspace per user:** `ESWorkspaceProvider.open` and `disposeUnused`. See
    [Several workspaces in one process](docs/features.md#several-workspaces-in-one-process).
  - **Failures:** `ESConflictException`, `ESAccessDeniedException`, `ESConnectionException`, `ESProjectNotFoundException` and
    `ESFileTransferException`. The internal exceptions extend them, so code that catches those still works.
  - **Others:** `ESWorkspaceProvider.addObserver`, `ESLocalProject.setUsersession` and `getResourceSet`, `ESKeyStoreManager.get` and
    `ESLogMessage.getDate`.

### Removed

- The settings `emfstore.validation`, `emfstore.validation.level` and `emfstore.validation.exclude`, and the code behind them.
  Nothing read them, in 1.9.0 either: the server never validated its data when it started. The admin command `check` does that
  when you want it. See [Checking the data](docs/administration.md#checking-the-data).

### Changed

- Projects need less memory: a project's file no longer keeps a second and third copy of the id map. For small elements that is
  about 200 of 1,100 bytes per element in a client, and 100 of 580 for a project loaded on a server.

### Fixed

- A server with many projects starts faster and lists them faster. For each file that it loaded, it used to look through all
  files that were loaded already.

## 2.5.0 (2026-12-26)

### Added

- Clients hear at once when another client commits to a project or deletes it: `ESLocalProject.watch`. See
  [News from the server](docs/features.md#news-from-the-server).
- `/metrics` reports how many clients wait for news, as `emfstore_event_streams`.
- The history view follows new commits, finds all changes of an element, and saves any version of the model to a file. See
  [A project's history](docs/features.md#a-projects-history).

### Changed

- A past version that was asked for recently is there at once: the server keeps the ones it assembled last. See
  `emfstore.persistence.version.cache` in the [settings](docs/settings.md).

### Fixed

- Commits no longer get slower with the number of files in a project's folder.
- The history view starts with the newest versions, also if the local copy is far behind. Before, they were missing.
- The history view lists the changes that weren't sent yet. Before, their entry was empty.
- The history view loads in the background and says in its title when the server can't be reached. Before, it blocked the
  window and opened error dialogs.
- The history view's menu shows each command once, and only where it can be used.
- *Link with Navigator* in the history view works.

## 2.4.0 (2026-12-26)

### Added

- A check can stop the commit of a `sync()`, for example because of a duplicate key: `ESSyncOptions.setCommitCheck`. See
  [Sync](docs/features.md#sync).

### Fixed

- When the server stops, it logs its last message before the program ends. Before, the message was sometimes missing.

## 2.3.0 (2026-12-26)

### Added

- Administrators can disable an account without deleting it, on the command line and in Eclipse. See
  [Leavers and blocked accounts](docs/administration.md#leavers-and-blocked-accounts).
- Groups and their roles can be managed on the command line. See [Groups](docs/administration.md#groups).
- The server's certificate can be replaced while the server runs. Clients learn the next one when they log in. See
  [The server's certificate](docs/administration.md#the-servers-certificate). The monitoring shows when it expires.
- `passwords-import` moves passwords from the password file into the server's data. See
  [Passwords](docs/administration.md#passwords).
- The server makes backups by itself at set times, and can encrypt them. See
  [Backup and restore](docs/administration.md#backup-and-restore).
- Every setting of the server can come from an environment variable or from a file that one names. See
  [Settings from environment variables](docs/administration.md#settings-from-environment-variables).
- A container image of the server, `ghcr.io/sdybiec/emfstore-server`. See
  [In a container](docs/administration.md#in-a-container).
- The command `diagnose` collects logs, settings without passwords and the server's status in one file. See
  [Diagnosis](docs/administration.md#diagnosis).

### Changed

- A new server keeps passwords in its own data instead of a file, so administrators can set them. It still uses a file
  `conf/user.properties` that is there when it first starts. Existing servers don't change.

### Fixed

- A group could be put into itself, directly or through another group. After that no member could log in.

## 2.2.0 (2026-12-25)

### Added

- Clients upgrade the local copies in a workspace when they open it, with uncommitted changes, if the migrator for Cambium is
  installed. Each copy is kept as it was before. See
  [Upgrading models with Cambium](docs/features.md#upgrading-models-with-cambium). A migrator of your own can take part with
  `EMFStoreMigrator.upgradesLocalCopies()`.
- A deleted project stays in a trash for 30 days and can be restored. See
  [Deleted projects](docs/administration.md#deleted-projects).
- A single project can be restored from a backup while the server runs, in place or as a copy. See
  [One project](docs/administration.md#one-project).
- A check that every version of the stored projects, or of those in a backup, can be read and matches its checksum. See
  [Checking the data](docs/administration.md#checking-the-data).
- The server refuses changes when less than 100 MB of disk space are free. See
  [A full disk](docs/administration.md#a-full-disk).

### Changed

- Deleting a project no longer frees disk space at once. Set `emfstore.trash.keepDays = 0` for the behavior of 2.1.
- The migrator for Cambium also upgrades local copies whose uncommitted changes are in a file, which is the default.

### Fixed

- A client could commit to a server that had another version of the model, and the project then had elements of both. The
  server now refuses this with an `ESDifferentBaseVersionException`, if both were upgraded by the migrator for Cambium or
  not at all.
- After an older state was restored on the server, a local copy that was ahead said it was up to date as soon as the server had
  reached the same version number, although the versions were different. It now gets an `ESDifferentBaseVersionException`.
- A server that keeps changes in files of their own can read older versions after its folder was moved or restored elsewhere.

## 2.1.0 (2026-12-25)

### Added

- Elements of one list that have the same key (`eKeys`) are reported after an update, before a commit and in a sync:
  `ESDuplicateKeyObserver`, `ESSyncResult.getDuplicateKeys()` and `ESLocalProject.findDuplicateKeys()`. Nothing is blocked.
  See [Duplicate keys](docs/features.md#duplicate-keys).
- An administration interface on a port of its own, with a command line, backup and restore of a running server, maintenance,
  health checks, monitoring and an audit log. See [Running a server](docs/administration.md). Existing servers have to set
  `emfstore.admin.port`.
- A report of what takes up space on the server, and a command that deletes the content of old versions. It keeps what tags,
  branches and offline users need. See [Storage and history](docs/administration.md#storage-and-history).
- Applications can show and change the roles of a project's users: `ESRemoteProject.getUserRoles`, `setUserRole` and
  `removeUserRole`. See [Roles of a project's users](docs/features.md#roles-of-a-projects-users). Server and client need this
  version.
- Two views for Eclipse: EMFStore Servers lists servers and their projects and offers the commands that had no view since
  it was removed, and Server Administration uses the administration interface. See
  [In Eclipse](docs/administration.md#in-eclipse).
- A server that gets the signal `TERM` lets running syncs finish before it stops.
- `-Demfstore.migration=dry-run` tries an upgrade of the stored models without changing them. See
  [Upgrading stored models](docs/administration.md#upgrading-stored-models).
- An optional feature that upgrades stored projects with Cambium. It also upgrades feature maps, change packages that a server
  keeps in files, and projects with branches. See
  [Upgrading models with Cambium](docs/features.md#upgrading-models-with-cambium).

### Changed

- The migration of stored models (`-Demfstore.migration=true`) works on copies, checks them, makes a backup, and only then
  replaces files, those of a project all or none. Migrators get the changes that a server keeps in files as one file per
  operation, in a folder next to the project's, and may delete the files of operations that have no meaning any more.

### Fixed

- **2.0.0 stored commits as links that are empty after a restart of the server.** Only the latest version of a project was
  complete. Clients that keep pending changes in memory (`useInMemoryChangePackage`) are not affected. Read
  [Versions that 2.0.0 damaged](docs/administration.md#versions-that-200-damaged) before you upgrade a 2.0.0 server.
- Creating an element together with contents in a list with `eKeys` failed with a checksum error if two of them had the same
  key, or no key yet.
- A crash of the server, or a full disk, could leave half-written files. A commit now replaces all its files or none, and
  the server finishes or discards an interrupted save when it starts.
- Sessions stayed open after their user was deleted or got a new password. They now end at once. Users who change their own
  password stay logged in; their other clients have to log in again.
- Deleting a project together with its files left its attachments on the server.
- If the server could not store its project list, deleting a project still deleted the project's files.
- Changes to users, groups and shared properties could interfere with a commit that ran at the same time.
- Closing the dialog for a new project on the server created a project without a name.
- The commands to export and import a project's history were never shown in the context menu of servers.
- A migration of stored models that failed only wrote to the log, and could leave projects half upgraded. It now ends with an
  error, and the projects are as they were.
- An import that failed or was interrupted could leave the server with a project whose files were missing.

## 2.0.0 (2026-12-23)

The first release of the fork. It starts from the last state of the Eclipse project, which has fixes that were never
released after 1.9.0. Read the [migration guide](docs/migrating-from-1.x.md) before you upgrade from 1.x.

### Breaking

- Java 21 and Eclipse 2026-09 are required.
- 2.0 clients work with 2.0 servers only: HTTPS requests on Jetty 12 replace XML-RPC.
- A new server creates its own key and super user password. New client workspaces trust no server until you import its
  certificate.
- Passwords in the property file and the user model are replaced by salted hashes.
- `ESXmlRpcWebServerProvider`, its extension point `webServerProvider`, the extension point `serializationOptions` and
  the setting `changePackageFragmentationSize` are gone.

### Added

The [feature guide](docs/features.md) explains how to use these.

- `ESLocalProject.sync()`: update and commit as one step that no other client can come between.
- Merge by property, with a configurable rule for lists that both users reordered. The old merge is available with
  `-Demfstore.merge=operations`.
- `ESAtomicCommand`: a command whose changes are kept or rejected together in a conflict.
- `ESConflict.getLinkedElements()`: the elements that a conflict decides together.
- Undo across commit and update, off by default (`keepUndoAcrossSync`).
- `RunESCommand.runReadOnly`: reads that don't start a write transaction.
- Several named workspaces in one process.
- Recording, sync and merge of feature maps.
- An optional bundle, `org.eclipse.emf.emfstore.client.directory`, for a tree of directories in a project.
- Text (XMI) encoding of requests for troubleshooting, and a choice of compression level.

### Fixed

- An update that fails restores the project, its ids and its pending changes exactly.
- Changes that listeners make while an update is applied are reported with their origin, not as a checksum error later.
- Files of a project are saved as one group, so a crash can't leave a mix of old and new files.
- Elements hold their own ids; the id maps are caches that are checked against them.
- Undoing a delete restores references to the deleted elements.
- A copied or moved client workspace uses its own pending changes, not those of the workspace it was copied from.
- Elements in feature maps that 1.x saved without ids get the same ids on the server and every client.
- A client workspace saved with changes in a file opens in a client that keeps them in memory, and the other way round.
- The New Repository wizard says that a certificate is missing and selects the only one there is.
- Concurrent moves can't create a containment cycle.
- When a user logged in twice, the first client could lose its session.

### Security

- Attachments: a user could read, write and delete any file the server can access.
- Logins: with the `model` policy and ignored case, a variant of the super user's name logged in without a password.
- Clients check that a certificate belongs to the server they asked for, unless you imported that very certificate.
- Password hashes stay on the server, session ids are random, and users can't take another user's name.
- LDAP: user names can't change the search.
- Java objects in model values are only read if their class is allowed.
- Requests without a login are limited to 64 KB.

The [security review](docs/security-review.md) explains these and the risks that remain.

### Faster

See the [measurements against 1.9.0](releng/performance/README.md).
