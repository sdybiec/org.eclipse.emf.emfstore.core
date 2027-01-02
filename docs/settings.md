# Settings

## Client

Set these as system properties, `-D<name>=<value>`, unless another way is given. *Option* means an attribute of the extension
point `org.eclipse.emf.emfstore.client.changeRecordingOptions`; if both are set, the option wins.

### Update, merge and undo

| Name | Values | Default | Meaning |
|---|---|---|---|
| `emfstore.merge` | `slots`, `operations` | `slots` | `slots` merges by property. `operations` is the merge of 1.x. |
| `emfstore.merge.order` | `theirs-first`, `mine-first`, `report` | `theirs-first` | What `slots` does if both users reordered a list. |
| `emfstore.duplicateKeys` | `report`, `off` | `report` | Whether elements of one list with the same key (`eKeys`) are logged and reported to observers. |
| `emfstore.foreignChanges`, option `foreignChanges` | `report`, `strict`, `off` | `report` | What an update does if other code changes the model meanwhile. |
| `emfstore.keepUndoAcrossSync`, option `keepUndoAcrossSync` | `true`, `false` | `false` | Whether the undo history survives commits and updates. |
| option `autoSave` | `true`, `false` | `true` | Whether a project is saved after each command. |
| option `forceCommands` | `true`, `false` | `false` | Whether a change outside a command is an error. |

### Memory

| Name | Values | Default | Meaning |
|---|---|---|---|
| `emfstore.inMemoryChangePackage`, option `useInMemoryChangePackage` | `true`, `false` | `false` | Whether pending changes are kept in memory, not in a file. |
| `emfstore.client.inverseCrossReferenceCache` | `true`, `false` | `true` | Whether an index speeds up finding what refers to an element. Turning it off saves memory and makes deleting slower. |

### Connection

| Name | Values | Default | Meaning |
|---|---|---|---|
| `emfstore.connection.http.compression` | `0` to `9` | `6` | gzip level of the client's requests and the server's answers to it. |
| `emfstore.connection.http.encoding` | `binary`, `xmi` | `binary` | How model objects are sent. `xmi` can be read by people. |
| `emfstore.connection.http.fileThreshold` | number | `10000` | From how many operations a change package is received into a file. |
| `emfstore.watch.pollInterval` | milliseconds | `300000` | How often a [watch](features.md#news-from-the-server) or a [replica](features.md#a-read-only-copy-that-stays-up-to-date) asks the server for the newest version, besides listening. |
| `emfstore.connection.http.stackSize` | bytes | `1073741824` | Stack of the threads that read and write objects. Raise it for models that are nested extremely deep. |
| `emfstore.serialization.allow` | patterns | none | Further Java classes to accept as attribute values, such as `com.example.model.*`. Set the same on the server. |

### Several workspaces

| Name | Values | Default | Meaning |
|---|---|---|---|
| `org.eclipse.emf.emfstore.client.multipleWorkspaces` | `true`, `false` | `false` | Whether a thread without a workspace gets an error, not the default workspace. |
| `emfstore.workspace.lock` | `true`, `false` | `true` | Whether a program [refuses a workspace directory](features.md#several-programs-on-one-computer) that another program uses. With `false`, one of them can lose local projects. |

## Server

Set these in `conf/es.properties` or with [environment variables](administration.md#settings-from-environment-variables). The file that a new server creates explains the older options, such as LDAP and the
rights of project administrators.

| Name | Default | Meaning |
|---|---|---|
| `emfstore.connection.port` | `8080` | HTTPS port. A system property of this name wins. `emfstore.connection.xmlrpc.port` is read if this is missing. |
| `emfstore.connection.http.compression` | `6` | A gzip level from `0` to `9` that applies to clients that don't ask for one. A system property of this name wins. |
| `emfstore.connection.maxrequestsize` | `0`, no limit | Largest request of a logged in user in bytes, after decompression. |
| `emfstore.serialization.allow` | none | Further Java classes to accept, separated by `;`. |
| `emfstore.checksum.timezone` | that of the computer | The [time zone](administration.md#time-zone) in which dates count in checksums, such as `America/New_York`. A system property of this name wins. |
| `emfstore.events.maxStreams` | `256` | How many clients at once can wait for [news about projects](features.md#news-from-the-server). Others ask every few minutes. `0` turns news off. A system property of this name wins, also for the next one. |
| `emfstore.events.heartbeat` | `20000` | After how many milliseconds a waiting client gets a sign of life, and its access is checked again. At most `20000`. |
| `emfstore.lease.duration` | `30000` | After how many milliseconds a client that disappeared loses its lease. |
| `emfstore.lease.commitWait` | `120000` | How many milliseconds a plain commit waits for another client's sync. |
| `emfstore.persistence.version.projectstate.everyxversions` | `50` in a new file, `1` if missing | How often the whole project is saved. In between, only changes are. With `1`, every version is a full copy, which usually [takes far more space](administration.md#less-space-for-the-same-history) than anything else. |
| `emfstore.persistence.compression` | `1` in a new file, `0` if missing | The gzip level, `0` to `9`, for [stored changes and saved projects](administration.md#less-space-for-the-same-history). `0` doesn't compress. It applies to new files; `storage-convert` applies it to those that are there. Servers up to 2.16.3 can't read compressed files. A system property of this name wins. |
| `emfstore.persistence.version.cache` | `8` | How many past versions the server keeps in memory after it assembled them from a saved project and the changes after it. They are given up when memory runs short. `0` turns this off. A system property of this name wins. |
| `emfstore.accesscontrol.authentication.policy` | `model` in new servers, `spfv` if missing | Where passwords are: `model` is the server's data, `spfv` a property file, or `ldap`. [Moving them](administration.md#passwords) |
| `emfstore.accesscontrol.authentication.superuser.password` | none | A new password for the super user. The server replaces it with a hash when it starts. |
| `emfstore.accesscontrol.authentication.delay` | `1000` | For how many milliseconds a user name is blocked after five failed logins in a row. |
| `emfstore.accesscontrol.session.timeout` | `1800000` | After how many idle milliseconds a session ends. |
| `emfstore.web.port` | none | HTTPS port of the [interface for web clients](web-clients.md). |
| `emfstore.web.address` | `127.0.0.1` | The address it listens on. `0.0.0.0` lets other machines in. |
| `emfstore.web.origins` | none | The sites whose pages may use it, such as `https://models.example.com`, separated by commas. |
| `emfstore.web.merge.order` | `theirs-first` | What happens to a list that a web client and somebody else reordered: `theirs-first`, `mine-first` or `report`. |
| `emfstore.admin.port` | `8090` in a new file, otherwise none | HTTPS port of the [administration interface](administration.md). |
| `emfstore.admin.address` | `127.0.0.1` | The address it listens on. `0.0.0.0` lets other machines in. |
| `emfstore.admin.operators` | none | Users, separated by commas, who may operate the server but not change users. |
| `emfstore.admin.backup.folder` | `backups` in the server's folder | Where backups are stored. |
| `emfstore.admin.backup.time` | none | When the server makes a [backup](administration.md#backup-and-restore) every day, such as `02:15`. Several times are separated by commas. |
| `emfstore.admin.backup.keep` | `14` | How many backups stay when the server makes one by itself. |
| `emfstore.admin.backup.password` | none | Encrypts backups. [Without it they can't be read](administration.md#encrypted-backups). |
| `emfstore.trash.keepDays` | `30` | How many days a deleted project can be [restored](administration.md#deleted-projects). `0` deletes projects at once; what a restore replaces is kept until you purge it. |
| `emfstore.disk.minFree` | `100` | With less free space, in megabytes, the server [refuses changes](administration.md#a-full-disk). `0` turns that off. |
| `emfstore.shutdown.wait` | `5000` | How many milliseconds a server that is told to stop waits for running changes. |
| `emfstore.keystore.alias`, `emfstore.keystore.password` | set by the server | The key in `emfstoreServer.keystore`. |
| `emfstore.keystore.alias.next` | set by the server | The key that the server uses [after the next switch](administration.md#the-servers-certificate). |

`-Demfstore.migration=dry-run` or `true` makes the server [upgrade the stored models](administration.md#upgrading-stored-models)
and end, instead of serving.

`-Demfstore.server.fileBasedChangePackage=true` makes the server keep change packages in files, which needs less memory for
large commits.

## Checks for tests

These find mistakes in EMFStore itself, or in code that uses its internals. They cost time.

| Name | Values | Default | What is checked |
|---|---|---|---|
| `emfstore.ids.verify` | `log`, `fail`, `off` | `log` | whether the id held by an element agrees with the index of ids |
| `emfstore.save.verify` | `off`, `log`, `fail` | `off` | whether a project that wasn't written because nothing changed equals its file |
| `emfstore.checksum.verify` | `off`, `log`, `fail` | `off` | whether the fast checksum equals the one computed from a copy |
| `emfstore.merge.verify` | `fail` | not set | whether an update produced exactly the merged version |
| `emfstore.logDetails` | `true`, `false` | `false` | writes details of changes to the log. These include values from your models. |
