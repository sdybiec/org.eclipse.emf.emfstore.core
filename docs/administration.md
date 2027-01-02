# Running a server

A server has an administration interface: JSON over HTTPS on a port of its own. A command line, health checks and
monitoring use it, and so does a view in Eclipse. By default only programs on the server's machine can reach it.

- [Turning it on](#turning-it-on)
- [The command line](#the-command-line)
- [In Eclipse](#in-eclipse)
- [Who may do what](#who-may-do-what)
- [Backup and restore](#backup-and-restore)
- [Upgrading stored models](#upgrading-stored-models)
- [Storage and history](#storage-and-history)
- [Maintenance and stopping](#maintenance-and-stopping)
- [Health checks and monitoring](#health-checks-and-monitoring)
- [Diagnosis](#diagnosis)
- [The audit log](#the-audit-log)
- [As a service](#as-a-service)
- [In a container](#in-a-container)
- [A read-only proxy](#a-read-only-proxy)
- [The interface itself](#the-interface-itself)

## Turning it on

A new server listens on port 8090. A server that already has an `es.properties` needs this line and a restart:

```properties
emfstore.admin.port = 8090
```

Without the line there is no administration interface. If the port is taken, the server logs that and runs without the
interface. [All settings](settings.md#server)

## The command line

The command line is the bundle `org.eclipse.emf.emfstore.server.admin`. It is in the server's `plugins` folder and needs only
Java 21:

```bash
java -jar plugins/org.eclipse.emf.emfstore.server.admin_*.jar help
```

On the server's machine it needs no password. The running server writes a new random token to the file `admin.json` in its
folder, which only the account the server runs under can read. Run the command under the same account. If the server's folder
isn't `~/.emfstore/server/profiles/default`, name it with `--home FOLDER` or the variable `EMFSTORE_SERVER_HOME`.

| Command | What it does |
|---|---|
| `status`, `projects`, `users`, `sessions`, `leases` | show what the server holds and does |
| `ready` | ends with exit code 0 if the server accepts changes |
| `audit [COUNT]` | shows the latest administrative actions |
| `diagnose [FILE\|-]` | [collects](#diagnosis) what helps to find a problem in one file |
| `backup [--keep COUNT]`, `backups` | makes a backup, lists backups |
| `verify FILE`, `restore FILE --home FOLDER` | checks or restores a backup, without a server |
| `storage` | shows what takes up space, for each project |
| `history-trim PROJECT-ID\|all [--keep-days DAYS] [--keep-versions COUNT] [--force] [--yes]` | deletes the content of old versions |
| `storage-convert PROJECT-ID\|all` | [compresses](#less-space-for-the-same-history) the stored files, or uncompresses them, as the setting says |
| `check [PROJECT-ID\|all] [--backup NAME\|latest]` | reads every version of the projects on the server or in a backup; exit code 1 if something is damaged |
| `project-restore NAME\|latest PROJECT-ID [--copy] [--name TEXT] [--force]` | brings one project back from a backup, while the server runs |
| `trash`, `trash-restore ENTRY`, `trash-purge ENTRY\|all` | lists deleted projects, brings one back, or deletes it for good |
| `maintenance on [--message TEXT] [--wait SECONDS]`, `maintenance off` | refuses changes for a while |
| `session-end ID` | ends a session |
| `lease-release PROJECT-ID` | takes the lease from a client that is stuck. Its sync fails and can be repeated |
| `shutdown [--wait SECONDS]` | stops the server |
| `user-create`, `user-password`, `user-delete` | manage users |
| `user-disable`, `user-enable` | [refuses the logins of a user](#leavers-and-blocked-accounts), or accepts them again |
| `user-role NAME ROLE [PROJECT-ID]` | gives a role: `reader`, `writer`, `project-admin` or `none` for a project; `server-admin` or `none` without one |
| `groups`, `group-create`, `group-delete`, `group-add`, `group-remove`, `group-role` | manage [groups](#groups) |
| `passwords-import` | [moves passwords](#passwords) from the password file into the server's data |
| `certificate`, `certificate-prepare`, `certificate-switch` | shows and [replaces the server's certificate](#the-servers-certificate) |

`--json` prints the answer for scripts. The exit code is 0 for success, 1 for a failure and 2 for a wrong command.
Passwords are asked for, read from standard input, or taken from the variables `EMFSTORE_ADMIN_PASSWORD` (yours) and
`EMFSTORE_NEW_PASSWORD` (a user's). They are never arguments, because other users of the machine could see those.

Users' passwords can only be set if the server keeps them itself. New servers do; for others see [Passwords](#passwords).

### From another machine

Set `emfstore.admin.address = 0.0.0.0` (or one address of the machine), and limit in the firewall who reaches the port. Then:

```bash
java -jar org.eclipse.emf.emfstore.server.admin_*.jar status \
  --url https://server.example.com:8090 --user super --certificate FINGERPRINT
```

`FINGERPRINT` is the SHA-256 fingerprint of the server's certificate. `keytool -printcert -file emfstoreServer.crt` shows it
for the file in the server's folder.

## In Eclipse

The feature EMFStore Client UI contains two views, under *Window > Show View > Other > EMFStore Views*.

**EMFStore Servers** lists the servers you know and the projects on them. The context menu has the commands: log in and out,
add and remove servers, check out, create and delete projects, export the history, manage users and groups. The view never asks
for a password by itself; double-click a server to log in.

**Server Administration** opens with *Administer Server* in the context menu of a server you are logged in to. It shows what
`status`, `projects`, `users`, `sessions`, `leases`, `storage`, `backups`, `trash` and `audit` show, and can make a backup, start
and end maintenance, end a session, release a lease, trim a project's history, restore a deleted project, and disable or enable an account. It uses your login, so you need no second password, but you have to be an
administrator or operator of the server. Restoring from a backup, checking the data, purging the trash, replacing the certificate, moving passwords, stopping the server, and trimming with `--force` or a
number of versions are only in the command line.

The view expects the interface on port 8090 of the server. By default only the server's machine reaches that port. Either open
it as described above, or use a tunnel and enter its local end with *Change Address...*:

```bash
ssh -N -L 8090:localhost:8090 server.example.com
```

For that tunnel the address is `https://localhost:8090`. The view accepts only the certificate that you trust for the server, so
the name in the address doesn't matter. It remembers the address for each server.

The views aren't tested with RAP, and the RAP feature doesn't contain Server Administration.

## Who may do what

| Who | May |
|---|---|
| whoever can read the server's folder | everything |
| server administrators, by name and password, or with the session of a logged-in client | everything |
| users listed in `emfstore.admin.operators` | everything but changing users and groups |
| anybody who reaches the port | read the health checks and the monitoring numbers |

A backup contains all models, the server's key and password hashes. Operators can make backups, but not download them.

## Users and access

### Passwords

A new server keeps the passwords of its users in its own data, as salted hashes. Administrators set them with `user-password` or
in Eclipse, and users can change their own.

Servers from before that read them from the file `conf/user.properties` (`emfstore.accesscontrol.authentication.policy = spfv`),
and go on to do so. A new server does too, if this file is in its folder when it first starts. To let the server take over
the passwords:

```bash
java -jar plugins/org.eclipse.emf.emfstore.server.admin_*.jar passwords-import
```

Nobody needs a new password, sessions go on, and no restart is needed. The answer names users without a password in the file, who
can't log in until you set one, and names in the file without a user. The server doesn't read the file any more; delete it
when you have a backup.

The super user's password is always in `conf/es.properties`.

### Leavers and blocked accounts

`user-disable NAME` ends the user's sessions and refuses new ones, wherever the password is checked. A client in the middle of
a sync gets an error. The user, the roles and the name in the history stay, and changes that weren't sent stay in the
client. `user-enable NAME` accepts the user again. The super user and your own account can't be disabled.

### Groups

What a group may do, all its members may do, from their next call on. A group can contain groups:

```bash
A="java -jar plugins/org.eclipse.emf.emfstore.server.admin_*.jar"
$A group-create editors
$A group-role editors writer PROJECT-ID
$A group-add editors alice
$A group-add editors interns --group
```

With `--group` the member is a group. A group can't contain itself, not even through other groups.

### The server's certificate

The server makes its own certificate, which is valid for ten years. Replace it before it expires, when the server gets another
name, or when somebody may have copied its key. `certificate` shows when it expires, and so does the monitoring.

1. **Prepare** the next one. `--hosts` names the server as clients know it; without it the name of the machine is used.

   ```bash
   java -jar plugins/org.eclipse.emf.emfstore.server.admin_*.jar certificate-prepare --hosts store.example.com
   ```

2. **Wait** until every client has logged in once. The answer to a login contains the next certificate, and the client trusts it from
   then on. This works because the client already trusts the server's current one. Clients before 2.3 don't do this.
3. **Switch.** Running clients go on, without a restart of the server.

   ```bash
   java -jar plugins/org.eclipse.emf.emfstore.server.admin_*.jar certificate-switch
   ```

A client that didn't log in between refuses the server. Its user has to import the new `emfstoreServer.crt`, as for a new server.
You can hand out `emfstoreServer-next.crt` before the switch. The server can't tell which clients are still missing, so
allow for people who work offline for weeks. Scripts that name the certificate with `--certificate` need the new fingerprint.

The server keeps the old key, but only to read passwords that clients saved encrypted for it.

**If somebody has copied the key,** don't wait, and use `certificate-switch --delete-old-keys`. Whoever has the key can also
announce a certificate to clients that trust the old one. So send the new certificate to the users in another way, and
let them remove the old one and every *successor of ...* from their workspaces. Saved passwords have to be entered again.

To use a certificate from your own authority, put it and its key into `emfstoreServer.keystore`, set
`emfstore.keystore.alias`, and restart the server.

## Backup and restore

The server makes backups itself. Set a time in `es.properties` and restart it:

```properties
emfstore.admin.backup.time = 02:15
emfstore.admin.backup.keep = 14
emfstore.admin.backup.folder = /mnt/backups/emfstore
```

The time is that of the server's machine; containers usually have UTC. Several times are separated by commas. The server makes
a missed backup soon after it starts, and repeats a failed one every hour. `status` shows the next backup and why the last one
failed. The metric `emfstore_backup_failed` is 1 until a backup succeeds. If the settings are wrong, the server doesn't start.

To make a backup now:

```bash
java -jar org.eclipse.emf.emfstore.server.admin_*.jar backup --keep 14
```

Both work while clients sync. Changes wait while the server copies its files, and the answer says for how long. The zip file
is made afterwards. It contains the server's whole folder: projects, history, attachments, users, configuration and the
server's key. While it is made, the server needs free space for a second copy of its data. If there is too little, the command
refuses.

Backups are stored in the folder `backups` in the server's folder, so set `emfstore.admin.backup.folder` to another disk, or
copy them elsewhere. Keep them as safe as the server, or [encrypt](#encrypted-backups) them.

Not included:

- a password file outside the server's folder (the command warns about it),
- a database, if the server was extended to store its data in one. The command then refuses to run.

Keep other programs, such as a client's workspace, out of the server's folder. If files vanish during a backup, the command
names them in a warning.

Copying the folder of a running server yourself isn't a backup: a commit changes several files.

To restore:

1. Stop the server.
2. Check the backup: `verify FILE`.
3. Restore it: `restore FILE --home FOLDER`. For an encrypted backup, both ask for its password. The folder must be empty or not exist, so move the damaged one away first. Use
   the account the server runs under.
4. Start the server.

**Clients after a restore.** Commits made after the backup are gone from the server. A client that already has a later version
than the server can't go on with its copy. Save what is needed from it and check the project out again.

### Encrypted backups

A backup contains the server's key, password hashes and all models. With a password, the server encrypts its backups:

```properties
emfstore.admin.backup.password = a long sentence that nobody guesses
```

**Whoever loses the password loses the backups.** Nobody can recover it. Keep it away from both the server and the backups,
for example in a password manager. It is also in `es.properties`, unless you set it with an
[environment variable](#settings-from-environment-variables).

`verify` and `restore` ask for the password, or take it from the variable `EMFSTORE_ADMIN_BACKUP_PASSWORD`. The running
server uses its own setting to check backups or restore projects from them. If you change the password, older backups still
need the old one. Backups made without a password stay readable.

The files are encrypted with AES-256-GCM, so a changed backup is noticed. The key is derived from the password with
PBKDF2 (HMAC-SHA-256, 600,000 rounds). Someone who has the file can see its size, its date and the number and sizes of the
files in it, but not their names.

### One project

If only one project has to go back, the others and their users needn't notice:

```bash
java -jar org.eclipse.emf.emfstore.server.admin_*.jar project-restore latest PROJECT-ID
```

Instead of `latest`, name a backup that `backups` shows. The server checks the backup and that every version of the project can
be read, and then replaces the project while it runs. The state from before goes to the [trash](#deleted-projects), so this can
be undone. Roles stay as they are. If the server doesn't have the project any more, it comes back with the roles from the
backup, for users and groups that still exist.

- **With `--copy`** it becomes another project, with a new id and the name you give with `--name`. That is the way to look
  something up without disturbing anybody. Only server administrators have access to the copy until you give others a role.
- **With `--force`** the project is restored although parts of it are damaged.

The answer has a `warning` with the users who have a later version than the restored one. They must check the project out
again. EMFStore refuses updates and commits of their old copies with an `ESDifferentBaseVersionException` or another error, and
the copies keep their changes.

The backup must be from the same version of your application's model.

### Checking the data

```bash
java -jar org.eclipse.emf.emfstore.server.admin_*.jar check
java -jar org.eclipse.emf.emfstore.server.admin_*.jar check --backup latest
```

`verify` says whether a backup is complete. `check` says whether the projects in it, or on the server, make sense: it starts with
the first version of each project, applies the changes of every later one, and compares the results with the stored checksums and
states. The exit code is 1 if something is wrong, and `problems` names the versions. The log has the details.

It runs on copies, one project at a time, so commits only wait while the files of one project are copied. It can take long for
large projects with many versions; run it at night, for example once a week. It doesn't look into attachments. If the
server is told not to compute checksums, it only finds what can't be read.

If nearly every version of the projects with dates is reported to have a wrong checksum, the data is probably fine, and the server's
[time zone](#time-zone) has changed.

If a version on the server is damaged, check your backups. The latest one in which the project is healthy is the one to
[restore](#one-project).

## Time zone

If your models have dates, a project's checksum depends on a time zone, because EMF writes dates in local time. The server uses
that of its computer, and tells it to the clients, which can be anywhere. At its start it writes the time zone to the log.

Keep it when you move the server, or when somebody changes the time zone of its computer. Otherwise `check` reports wrong
checksums, and local copies may fail to update. Containers usually run in UTC. Set the old time zone in `es.properties`:

```properties
emfstore.checksum.timezone = America/New_York
```

In a container, this is the variable `EMFSTORE_CHECKSUM_TIMEZONE`. The setting changes nothing but checksums.

Clients before 2.16.3 don't ask for the server's time zone. They need to be in the same one.

## Deleted projects

A deleted project goes to the trash, the folder `trash` in the server's folder, and stays there for 30 days
(`emfstore.trash.keepDays`):

- `trash` lists what can be restored, until when, and how large it is.
- `trash-restore ENTRY` brings a project back with its history, attachments, and the roles of users and groups that still exist.
  Local copies go on as if nothing had happened.
- `trash-purge ENTRY` or `trash-purge all` deletes it for good and frees the space.

Deleting a project therefore frees no space at once. Purge it if you need the space, or if the data must not be kept. It
is still in your backups then.

Upgrading stored models leaves out the trash. Restore what you still need before.

## A full disk

With less than 100 MB of free space (`emfstore.disk.minFree`), the server refuses changes, with the same exception as in
[maintenance](#maintenance-and-stopping) and a message that names the reason. Clients can still read, delete projects, and
finish a sync that has begun. `/readyz` answers with 503, and `status` shows `acceptsChanges: false`. The server accepts changes
again as soon as there is enough space.

To get space, delete old backups or move them to another disk, purge the trash, [compress the stored files](#less-space-for-the-same-history), and
[trim the history](#storage-and-history).

## Upgrading stored models

When a new version of your application changes its metamodel, the projects on the server have to be upgraded too. EMFStore
doesn't do that itself. It calls a migrator, which your application adds to the server as a bundle (extension point
`org.eclipse.emf.emfstore.migration.migrator`), or the one for [Cambium](features.md#upgrading-models-with-cambium) that comes
with EMFStore. Install exactly one. A server without one only reports that it is missing.

**If you used Edapt:** its migrator was removed in 2.13. Use it one last time with 2.12, as described here, to bring all projects
to the latest version of your metamodel. Then install 2.13 and describe later changes of the metamodel with Cambium, starting from
that version.

1. Let users commit their changes, if they can. The migration doesn't touch the copies on their machines. With the migrator
   for Cambium in the application, clients [upgrade them](features.md#upgrading-models-with-cambium) when they open the
   workspace, with changes that weren't committed. With another migrator, users check their projects out again with the new
   version of the application.
2. Stop the server.
3. Try it: start the server with the VM argument `-Demfstore.migration=dry-run`. It upgrades copies of all projects, checks
   that the result can be read, writes to the log what it found, and ends without changing anything.
4. Migrate: start the server with `-Demfstore.migration=true`. It does the same again, makes a backup, and then replaces the
   files. It ends when it is done.
5. Start the server without the argument.

**If something goes wrong.** The start fails with a message that begins with "Nothing was changed" and names every project that
can't be upgraded. This also happens if the migrator can't handle some of a project's files or leaves files as they were. One
such project keeps all others from being upgraded.

If the server is interrupted while it replaces files, each project is either upgraded or as it was. Run the migration again,
and it does the rest.

**To go back**, restore the backup with [the usual steps](#backup-and-restore). The log names its file.

**Checksums.** The log has a warning if a migrator didn't update the checksums that are stored with a project's versions.
Updates of existing local copies then report checksum errors, so users have to check the project out again. The migrator for
Cambium updates them, but has a warning of its own if an upgrade step computes values.

**Space.** The copies are made in the backup folder and deleted at the end. Attachments aren't copied for this, but they are in
the backup.

A server with a database can't be migrated this way.

## Storage and history

`storage` lists the projects by size: their stored project states, their changes and their attachments. It also shows projects
that were deleted without their attachments, the size of the trash and of all backups, and the free disk space.
`compressedFiles` counts the files that are [compressed](#less-space-for-the-same-history).

The server keeps every version, so a project only grows. `history-trim` deletes the content of old versions:

```bash
java -jar org.eclipse.emf.emfstore.server.admin_*.jar history-trim all --keep-days 180
```

This only tells what would be deleted. Make a backup, then repeat it with `--yes`. Without a limit it keeps 90 days. With both
`--keep-days` and `--keep-versions` it keeps whatever one of them asks for.

What stays:

- the list of versions with their time, user and message, and every version from `completeFrom` on, exactly as before,
- versions with a tag, which can still be checked out.

What is gone can't be brought back, except from a backup:

- older versions can't be checked out, compared or reverted,
- **a local copy that is older than `completeFrom` can't be updated.** The client gets an `ESHistoryTrimmedException`. It keeps the
  copy with its unsent changes, but has to check the project out again.

So the command deletes nothing that somebody still needs, and says so under `heldBackBy`:

- The server remembers which version each user got last. If a user has been offline for longer than the limit, the changes since
  their version stay. The server can't tell two clients of one user apart: the one that synced last counts. It knows nothing
  about clients that haven't synced since `clientsKnownSince`, for example since the upgrade to this version.
- A branch keeps the changes since it started, because merging it needs them.

`--force` ignores both. To trim regularly, run it as a cron job after the backup. After trimming, EMFStore 2.0 can no longer open
the server's data.

### Less space for the same history

A project's folder has a small file for each version (`version-N.upv`), a file with its changes (`changepackage-N.ucp`), and for
some versions the whole project (`projectstate-N.ups`). Two settings decide how much space they take.

**How often the whole project is saved**, `emfstore.persistence.version.projectstate.everyxversions`. Look at this one first. One
saved project is as large as tens to thousands of typical changes. New servers save every 50th version. **If the line is missing,
the server saves every version.** A project of 10,000 elements with 1,000 versions of 10 edits each then takes about 2.5 GB
instead of 70 MB. The price of a larger number: to open an old version, the server replays the changes since the saved one. A new
value applies to new versions only. What is saved already stays until you trim the history.

**Compression**, `emfstore.persistence.compression`. Level `1` makes saved projects about 4 times smaller, and changes 3 to 8
times, more if the edits resemble each other. Higher levels save about 10% of the space more for saved projects and take four
times as long. [What we measured, and why it works like this](../releng/performance/README.md#stored-files-and-compression)

A new server compresses. A server that was there before doesn't, because older versions of EMFStore can't read compressed files.
To turn it on:

1. Add this to `es.properties` and restart the server. From now on it compresses new files.

   ```properties
   emfstore.persistence.compression = 1
   ```

2. Compress what is there already. Clients can go on working: the server does this in small steps, with pauses. It compares each
   file with the original before it replaces it, and a crash leaves one or the other.

   ```bash
   java -jar org.eclipse.emf.emfstore.server.admin_*.jar storage-convert all
   ```

The command ends with exit code 1 if it couldn't read a file. It names the file and leaves it as it is.

Good to know:

- **Names stay the same.** The server sees from the first two bytes whether a file is compressed, so both kinds can be in one
  folder, and you can change the setting at any time. To read a compressed file:

  ```bash
  gzip -dc < changepackage-12.ucp
  ```

- The latest version's saved project stays uncompressed, because the next commit usually replaces it.
- Servers that keep changes in files of their own (`emfstore.server.fileBasedChangePackage`) compress only the saved projects.
- Backups barely get smaller, because they were compressed already.
- **To go back to EMFStore 2.16.3 or older,** set the level to `0`, restart, and run `storage-convert all` before you install it.
  This needs as much free space as the files take uncompressed. An older server reports compressed versions as damaged. Backups with
  compressed files have the same problem.

### Many projects

A server can hold thousands of projects of which only some are in use:

- The content of projects and changes is loaded when somebody asks for it. Java drops it again when it needs the memory, so it is
  normal that the server grows up to the limit you set with `-Xmx`.
- What the server always keeps in memory is small: about 20 KB for a project with 20 versions, and more with more versions.
- Leave enough memory for the projects that are in use at the same time. With less, the server still works, but loads them more
  often.

### Versions that 2.0.0 damaged

A 2.0.0 server stored what clients with the default settings committed as links that are empty after a restart. Commits of
clients with `useInMemoryChangePackage` set to `true` are not affected, nor are servers that keep change packages in files
(`emfstore.server.fileBasedChangePackage`). The latest version of each project is complete,
but older ones made with 2.0.0 can't be read, and a copy that is based on them can't be updated. Version 2.1 stores
new versions correctly, and says that a version is damaged instead of failing with another error. The changes can't be
restored.

1. Let every client sync before you stop the 2.0.0 server for the upgrade. Until then it may still have the changes in memory.
2. After the upgrade, make a backup and run `history-trim all --keep-versions 0 --force --yes`. That removes the damaged versions,
   and also the readable ones before them.
3. Whoever gets an error on an update checks the project out again.

## Maintenance and stopping

`maintenance on` refuses commits, new projects and changes of users. Clients get an `ESServerMaintenanceException` with your
message and keep their changes. They can still log in, update and look at the history. A client that is in the middle of a sync
finishes it. The command waits for that, 30 seconds by default, and says `quiet: true` once nothing changes any more. A
restart ends maintenance.

`shutdown`, and the signal `TERM`, also let running syncs finish: `shutdown` for 30 seconds by default, `TERM` for
`emfstore.shutdown.wait`. A server that is killed instead doesn't lose data either; it finishes or discards an interrupted
save when it starts.

## Health checks and monitoring

| Path | Answer |
|---|---|
| `/healthz` | status 200 while the server runs |
| `/readyz` | status 200 if the server accepts changes, 503 in maintenance or if the disk is almost full |
| `/metrics` | numbers in the format of Prometheus: calls, errors and durations, sessions, leases, clients that wait for news, memory, free disk space and the time of the latest backup |

They need no password and contain no names of users, projects or models.

Worth an alarm: `emfstore_backup_failed` at 1, `emfstore_disk_free_bytes` getting close to `emfstore_disk_min_free_bytes`, `emfstore_last_backup_timestamp_seconds` getting old,
`emfstore_leases_waiting` staying above zero, and `emfstore_calls_failed_total` rising quickly.

## Diagnosis

```bash
java -jar org.eclipse.emf.emfstore.server.admin_*.jar diagnose
```

This writes a zip file with the server's status, projects, leases, backups, storage and metrics, its settings, the end of its
logs and of the audit log, the installed bundles, and what each thread is doing. If the server doesn't answer, the file has
what can be read from its folder.

Passwords, keys, sessions and models are not in it. Names of users, projects and folders are, so read the file before you give
it to somebody else. `-` as the file name writes it to the standard output, which helps in a container:

```bash
docker exec emfstore emfstore-admin diagnose - > diagnosis.zip
```

## The audit log

`audit/audit.log` in the server's folder has one line of JSON for each login, each change of users, groups and roles, each
project that is created, imported, exported or deleted, and each action in the administration interface. It says when, who,
what and whether it succeeded. It contains no passwords, sessions or models. Commits are in the projects' history instead.

A file of 10 MB is renamed, and the latest 20 of those are kept.

## As a service

With systemd, for a server in `/opt/emfstore` that runs as the user `emfstore`:

```ini
[Unit]
Description=EMFStore server
After=network.target

[Service]
User=emfstore
ExecStart=/opt/emfstore/eclipse -nosplash -EMFStoreHome=/var/lib/emfstore
Environment=EMFSTORE_SERVER_HOME=/var/lib/emfstore
TimeoutStopSec=60
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

Adapt the name of the launcher to your installation, and let the server make its [backups](#backup-and-restore).

`--home` accepts both the folder given as `-EMFStoreHome` and the folder of the profile below it.

## In a container

The image `ghcr.io/sdybiec/emfstore-server` has the server and Java 21, for x86-64 and ARM. It is published with each release
since 2.3.0. To start a server with nightly backups:

```bash
docker run -d --name emfstore -p 8080:8080 --stop-timeout 60 \
  -v emfstore-data:/data -v emfstore-backups:/backups \
  -e EMFSTORE_ADMIN_BACKUP_TIME=02:15 -e EMFSTORE_ADMIN_BACKUP_FOLDER=/backups \
  ghcr.io/sdybiec/emfstore-server:VERSION
```

- Everything the server needs to keep is in `/data`. The server runs as the user 10001, who must be allowed to write to
  `/data` and to the backup folder.
- The command line is `emfstore-admin`, as in `docker exec emfstore emfstore-admin status`.
- The super user's first password is in `/data/profiles/default/conf/initial-super-user-password.txt`, unless you set one.
- Clients need the certificate `/data/profiles/default/emfstoreServer.crt`; get it with `docker cp`.
- Java uses up to 70 % of the container's memory. Give it more options with `JAVA_TOOL_OPTIONS`.
- `releng/container/build.sh` builds the image from a server product, for example one with your own models.

### Settings from environment variables

Every [setting of the server](settings.md#server) can come from an environment variable, in a container or not. Its name is
the setting in upper case, with `_` for all other characters: `EMFSTORE_ADMIN_BACKUP_TIME` sets `emfstore.admin.backup.time`.

- With `_FILE` at the end, the variable names a file with the value. Use it for passwords: secrets of Docker and Kubernetes are
  files. If the file can't be read, the server doesn't start.
- Variables win over `es.properties` and are never written to it.
- The server logs the settings it took from variables, without values, and warns about names it doesn't know.
- The key's settings (`emfstore.keystore...`) can't be set, because the server changes them itself.

With Docker Compose:

```yaml
services:
  emfstore:
    image: ghcr.io/sdybiec/emfstore-server:VERSION
    ports: ["8080:8080"]
    volumes: ["data:/data", "backups:/backups"]
    stop_grace_period: 60s
    environment:
      EMFSTORE_ADMIN_BACKUP_TIME: "02:15"
      EMFSTORE_ADMIN_BACKUP_FOLDER: /backups
      EMFSTORE_ADMIN_BACKUP_PASSWORD_FILE: /run/secrets/backup-password
      EMFSTORE_ACCESSCONTROL_AUTHENTICATION_SUPERUSER_PASSWORD_FILE: /run/secrets/super-password
    secrets: [backup-password, super-password]
volumes: { data: , backups: }
secrets:
  backup-password: { file: ./backup-password.txt }
  super-password: { file: ./super-password.txt }
```

### On Kubernetes and other platforms

- Set `EMFSTORE_ADMIN_ADDRESS` to `0.0.0.0` if the platform sends health checks from outside the container, as
  Kubernetes does. Don't publish the port outside the cluster. The checks use HTTPS with the server's own certificate:

  ```yaml
  livenessProbe:
    httpGet: { path: /healthz, port: 8090, scheme: HTTPS }
  readinessProbe:
    httpGet: { path: /readyz, port: 8090, scheme: HTTPS }
  ```

- If a proxy stands in front of the server, let it pass on answers at once and keep a quiet connection open for more than 20
  seconds. Otherwise clients hear of [other users' commits](features.md#news-from-the-server) only every few minutes.
- Let the platform wait longer before it kills the server than `emfstore.shutdown.wait`.
- Run one server per volume. Two servers must never share a folder.
- Run the command line in the container, for example with `kubectl exec`.
- Set `fsGroup: 10001` for the pod, so that the server may write to its volumes.

A server in maintenance isn't ready. If the platform stops sending it traffic then, clients can't read either. Leave the
readiness check out if they should.

## A read-only proxy

Another site can follow projects with [read-only copies](features.md#a-read-only-copy-that-stays-up-to-date) without reaching the
server itself. An ordinary web proxy between them lets only the calls through that a copy needs. Whatever rights an account
has, nothing can be changed through it.

[`nginx-read-only.conf`](../releng/proxy/nginx-read-only.conf) is such a configuration for nginx. A test runs it with a real
server and a read-only copy.

1. Create an account for each site with the role `reader` in the projects that it shows, and in no others: it can read all of
   a project, its history included.
2. Give the proxy a certificate and key of its own, for the name that the site connects to. Copy the server's
   `emfstoreServer.crt` to the proxy, but never `emfstoreServer.keystore`.
3. Copy the configuration to `/etc/nginx/conf.d/`, and replace what is marked with `CHANGE`: names, addresses, files, and the
   machines that may connect. Check it with `nginx -t`.
4. In the firewall, let the proxy reach only the server's port 8080, and the site only the proxy.
5. In the application at the site, trust both certificates, the server's as the default one. The proxy ends the encrypted
   connection, but the client encrypts the password for the server, so that the proxy never sees it:

   ```java
   keyStoreManager.addCertificate("emfstore", serverCertificate);
   keyStoreManager.addCertificate("proxy", proxyCertificate);
   keyStoreManager.setDefaultCertificate("emfstore");

   ESServer server = ESServer.FACTORY.createServer("main site", "emfstore-read.example.com", 443, "emfstore");
   ```

   With only the proxy's certificate, or with its alias in `createServer`, every login is refused.

These calls pass, all below `/emfstore/v1/EmfStore/`. Any other proxy that can choose by method and path will do as well:

| Method | Path |
|---|---|
| `POST` | `logIn`, `logout`, `resolveVersionSpec`, `getChanges`, `getProject` |
| `GET` | `events`, which must be passed on at once and may stay quiet for 20 seconds |

- **It also slows down guessing of passwords:** after 20 logins at once, an address gets one more every two seconds.
- **The proxy sees the data and the sessions,** so protect it like the server. A session that somebody takes from it has the
  rights of its account, and the server's own port accepts it too.
- **When you replace the [server's certificate](#the-servers-certificate),** put the next one into the proxy's copy of
  `emfstoreServer.crt` as well, below the current one, and reload nginx before the switch. The site needs it too if you
  delete the old keys: behind a proxy, a client doesn't learn by itself to use the next certificate for passwords.
- **Local projects don't work through it,** only read-only copies.

## The interface itself

Requests go to `/admin/...` with the header `Authorization`: `Bearer` with the token from `admin.json`, `Basic` with a name
and password, or `Session` with the id of a client's session. `GET` reads `status`, `projects`, `users`, `groups`, `certificate`, `sessions`, `leases`, `storage`, `backups`, `trash`, `audit?limit=N` and `diagnosis`, a zip file. `POST` with
`Content-Type: application/json` changes something:

| Path | Body |
|---|---|
| `/admin/maintenance` | `{"on": true, "message": "...", "wait": 30}` |
| `/admin/backups` | `{"keep": 14}` |
| `/admin/history/trim` | `{"project": "...", "keepDays": 90, "keepVersions": 100, "force": false, "run": true}`; `"all": true` instead of a project; without `run` it only tells |
| `/admin/storage/convert` | `{"project": "..."}` or `{"all": true}` |
| `/admin/check` | `{"project": "...", "backup": "latest"}`; both can be left out |
| `/admin/projects/restore` | `{"backup": "latest", "project": "...", "copy": false, "name": "...", "force": false}` |
| `/admin/trash/restore` | `{"entry": "..."}` |
| `/admin/trash/purge` | `{"entry": "..."}` or `{"all": true}` |
| `/admin/sessions/end` | `{"session": "..."}` |
| `/admin/leases/release` | `{"project": "..."}` |
| `/admin/shutdown` | `{"wait": 30}` |
| `/admin/users/create`, `/admin/users/password` | `{"name": "...", "password": "..."}` |
| `/admin/users/disable`, `/admin/users/enable` | `{"name": "..."}` |
| `/admin/users/import-passwords` | `{}` |
| `/admin/groups/create`, `/admin/groups/delete` | `{"name": "..."}` |
| `/admin/groups/add`, `/admin/groups/remove` | `{"group": "...", "member": "...", "memberIsGroup": false}` |
| `/admin/groups/role` | `{"name": "...", "role": "writer", "project": "..."}` |
| `/admin/certificate/prepare` | `{"hosts": "store.example.com,192.0.2.7"}` |
| `/admin/certificate/switch` | `{"deleteOldKeys": false}` |
| `/admin/users/delete` | `{"name": "..."}` |
| `/admin/users/role` | `{"name": "...", "role": "writer", "project": "..."}` |

An error has a status of 400 or higher and the body `{"error": "..."}`.
