# Web clients

A program in a browser can open EMFStore projects, edit them, and see changes as soon as others commit them. It uses the same
projects, users and rights as desktop clients, and what it commits is a version like any other. It can also work
[without a connection](#working-without-a-connection) and commit later.

There are two parts: an interface on the server that is off by default, and a TypeScript package, `web/client`, that keeps a
project as a live model of [Sapwood](https://github.com/sdybiec/sapwood), an implementation of EMF for browsers. It is on
npm as `emfstore-web-client`.

## Turning it on

```properties
emfstore.web.port = 8070
emfstore.web.origins = https://models.example.com
```

`emfstore.web.origins` lists the sites whose pages may use the interface. A page of any other site can't read an answer. It
isn't needed if a web server passes requests for `/web/` from the pages' own address on to EMFStore.

The interface uses the server's certificate. Browsers reject one that EMFStore made itself, so there are two ways:

- **A web server in front**, such as nginx, with a certificate that browsers trust. This is why the interface only listens on
  the server's own machine by default. The web server must not collect the answer of `/events` before passing it on; for nginx
  that is `proxy_buffering off`.
- **Direct access.** Give EMFStore a [certificate that browsers trust](administration.md#the-servers-certificate) and set
  `emfstore.web.address = 0.0.0.0`.

## Using the package

```typescript
import { EmfStoreClient } from "emfstore-web-client";

const client = new EmfStoreClient({ url: "https://models.example.com" });
await client.logIn(user, password);
const [first] = await client.projects();
const project = await client.open(first.id);

for (const element of project.resource.contents) {
  console.log(project.elementId(element), element.eClass().name);
}
const stop = project.follow({
  onChange: (change) => show(change.elements, change.deleted),
  onError: (error, goesOn) => report(error, goesOn),
});
```

- **Elements stay the same objects** when they change or move, so listeners on them go on working. Only if the server can't say
  what changed is the whole model loaded again. Then `change.reloaded` is true, and `project.resource` is a new one.
- **`follow` reconnects by itself**, also after hours without a network. It gives up if the user has to log in again, may no
  longer read the project, or uses a program that is too old for the model.
- **The metamodel comes from the server.** A program with generated classes passes its packages to `open` instead. If the project
  uses others, `open` fails with an `UnknownModelError`.
- **`forget` only forgets the session in the browser.** All programs of a user share one session on the server, so ending it would
  log out the user's desktop client, too. Disabling the user ends it everywhere.

## Editing

Change the objects as in any Sapwood model, and commit:

```typescript
book.eSet("title", "EMF, second edition");
library.eGet("books").add(newBook);

const { change, overwritten } = await project.commit("Added the second edition");
```

- **The server merges.** It uses the same code as desktop clients do when they update. Edits to different features are kept side
  by side. Where the user and somebody else changed the same, the user's edit wins, and `overwritten` names those elements.
- **The copy stands still while there are edits.** `hasEdits` says whether there are any, and `onEdit` calls a function after
  each. `follow` calls `onWaiting` when somebody else committed; the new version comes with the next `commit`, `update` or
  `discard`.
- **`discard`** gives up the edits and brings the newest version.
- **`update`** brings the newest version and keeps the edits, without committing them. With `ask: true` it changes nothing if
  there are conflicts, and `conflicts` lists the ids of the elements to decide, so that the user can choose. Call it again
  with the ids where the others should win in `theirs` and those where the edits should win in `mine`. With `ask` still on,
  it stops only for conflicts that came up since.
- **`keptEdits` and `revertTo`** let a program go back to an earlier moment, or to no edits at all, without the server. Open
  the project with `revertible: true` for this; the copy then also remembers the version from the server, which takes about as
  much memory again. Edits can only be gone back to while the copy is still the same version.
- **A failed commit loses nothing.** The edits stay in the copy, and the next `commit` sends them again. If the server had stored
  them and only its answer got lost, they aren't stored twice. If the session ended, call `logIn` and commit again.
- **Editing goes on during a commit.** `change` is `null` then: the copy still shows what the user did, and gets the new version
  with the commit of the later edits.
- **`commit(message, { onlyNewest: true })`** doesn't merge. If there is a newer version it fails with status 409 and keeps the
  edits, so that the user can update first. With `hold: true`, `follow` tells about newer versions and leaves the copy alone.
- **New objects get their ids** when they are put into the project. A removed object can be put back in and keeps its id.
- **`reload` drops the edits.** So does `discard`, which is the only way on if a commit fails with status 410: the server
  no longer has the history from the copy's version on.

`emfstore.web.merge.order` on the server sets what happens when two users reorder the same list. It has the same values as the
[setting of desktop clients](settings.md), `emfstore.merge.order`, and should be set to the same.

**Commits to a project wait for each other**, and for desktop clients that sync, in the order in which they come. Each one takes time that grows
with the whole project, not only with the edits. So with many users, commit what was edited together in one commit. Edits
made during a commit keep others' changes out of the copy until a later commit. A program whose user never rests can keep new input
to itself during a commit, and put it into the model after that.

A commit isn't a group: if somebody else later changes a part of it, only that part gives way. Desktop clients can mark commands
as belonging together; web clients can't yet.

## Working without a connection

Give the client a storage, and it keeps a copy of each project that it opens. Saved edits outlive the page, a crash and a
restart of the computer:

```typescript
import { EmfStoreClient, IndexedDbStorage, ServerError } from "emfstore-web-client";

const client = new EmfStoreClient({ url: "https://models.example.com", storage: new IndexedDbStorage() });
try {
  localStorage.setItem("user", await client.logIn(user, password));
} catch (error) {
  const before = localStorage.getItem("user");
  if (!(error instanceof ServerError) || error.status !== 0 || before === null) {
    throw error;
  }
  client.workAs(before); // no connection: go on with the stored copies of that user
}
const project = await client.open(id); // the stored copy, if there is one
book.eSet("title", "EMF, third edition");
await project.save();
```

- **`open` takes the stored copy** with its saved edits and doesn't ask the server. `follow`, `refresh` or `update` bring newer
  versions. A project without a copy is loaded from the server, so open it once while there is a connection.
- **`save` stores the edits.** Edits that weren't saved are gone with the page. `commit` and `update` save by themselves, so an
  interrupted commit isn't stored twice on the server either. `save` fails if the browser has no space. A commit then still
  works, and `onStorageError` in the options of `open` is told that the copy isn't stored.
- **`storedProjects` lists the copies** without a connection, with `hasEdits` for those that have something to commit.
  `deleteStored` deletes one, with its edits.
- **One tab at a time.** `open` fails with a `CopyInUseError` while another tab has the copy open. With `stored: false` the
  project can be opened beside it, from the server and without storing anything. `close` lets others open the copy.
- **Each user has their own copies.** The client never shows or sends what another user of the same browser stored. But the
  copies aren't encrypted: whoever can use the browser's developer tools on that account of the computer can read them.
- **Ask the browser to keep the data** with `navigator.storage.persist()`, best when the user saves for the first time. Without
  it, a browser may delete the copies when the disk is nearly full. Safari also deletes them after seven days
  in which the user didn't use the site, unless it was added to the home screen. So users of Safari should add it there.
- **After a login,** call `follow` again: it gives up when the session ends, which includes the time after `workAs`.
- **If the model got a newer version** on the server meanwhile, a copy without edits is loaded again. Edits made with the old
  version can't be committed: `commit` and `update` fail with a `ModelChangedError`. The edits stay in the copy until `discard`.
- **If the history was trimmed** so far that the server no longer knows the copy's version, `commit` fails with status 410. Trimming
  keeps what a user still needs, but it knows only the newest version that each user got in any program. Keep enough
  [days of history](administration.md#storage-and-history) for the longest time somebody works without a connection.

The program itself has to start without a connection, too. A service worker does that, which needs HTTPS:

```javascript
// sw.js, which the page registers with navigator.serviceWorker.register("/sw.js")
const CACHE = "program-1"; // another name for each release
const FILES = ["/", "/program.js"]; // all that the page loads

self.addEventListener("install", (event) => {
  event.waitUntil(caches.open(CACHE).then((cache) => cache.addAll(FILES)));
});
self.addEventListener("activate", (event) => {
  event.waitUntil(caches.keys().then((names) =>
    Promise.all(names.filter((name) => name !== CACHE).map((name) => caches.delete(name)))));
});
self.addEventListener("fetch", (event) => {
  const { pathname, origin } = new URL(event.request.url);
  // the answers of EMFStore must always be new
  if (event.request.method === "GET" && origin === location.origin && !pathname.startsWith("/web/")) {
    event.respondWith(caches.match(event.request).then((found) => found ?? fetch(event.request)));
  }
});
```

`CopyStorage` can be implemented for another place, such as files of a program that runs in Node.js.

## The session

The session is kept in memory, so a page that is loaded again needs a new login. Think twice before you store it: any script
on the page could read it and use it as the user.

## Limits

- **Use HTTP/2.** Each open project keeps a connection for its events. Over HTTP/1.1 a browser opens six connections to a server
  at most, for all its tabs together, so with six projects open every other request waits without an error. The server speaks
  HTTP/2 since 2.15.0, and browsers choose it by themselves. A web server in front has to offer it to browsers too: for nginx,
  `http2 on;`. If the server's log says that the interface runs without HTTP/2, other code in the same program used Jetty first.

- Reading needs memory for the whole project, in the browser and for a moment on the server.
- Only the newest version of the main branch can be read and edited.
- References to objects outside the project can't be added, because EMFStore doesn't share them.
- A project can't be edited if it uses a reference that may hold the same element twice. It can still be read.
- Text between the elements of a feature map (XML's mixed content) isn't supported.
- Values of data types that only Java knows are given as text.

## The requests

All addresses start with `/web/v1/`. Except for the login, each request needs the header `Authorization: Bearer SESSION`.

| Request | Answer |
|---|---|
| `POST login` with `{"user", "password"}` as `application/json` | `{"session", "user"}` |
| `GET projects` | The projects the user may read: `[{"id", "name", "description", "version"}]` |
| `GET projects/ID/metamodel` | The packages the project uses, as Ecore documents: `[{"nsURI", "ecore"}]` |
| `GET projects/ID/version` | The newest version's number and checksum |
| `GET projects/ID/model` | The newest version, see below |
| `GET projects/ID/changes?since=VERSION&checksum=CHECKSUM` | What changed since a version, in the same form |
| `POST projects/ID/changes` with `{"version", "checksum", "elements"}` | The same, and also the elements with these ids. For a client that gives up its edits |
| `POST projects/ID/commits` | Stores edits, see below |
| `POST projects/ID/merges` | Merges edits with the newest version and stores nothing, see below |
| `GET projects/ID/events` | An event stream with an event for each new version, and when the project is deleted |

A model looks like this. The changes since a version name each new or changed element with everything it holds itself, so a
client replaces an element's values and never has to know how they changed.

```json
{
  "version": 12,
  "checksum": "8237423",
  "packages": ["http://example.com/library"],
  "elements": [
    {"id": "_a1", "class": "http://example.com/library#//Library", "root": true, "values": {"name": "City", "books": ["_b2"]}},
    {"id": "_b2", "class": "http://example.com/library#//Book", "values": {"title": "EMF", "tags": ["java", "models"]}}
  ],
  "deleted": []
}
```

- Attribute values are text, as in XMI. References are ids. An object outside the project is `{"href", "class"}`.
- A feature map is a list of pairs of a feature and a value: `[["books", "_b2"]]`.
- A feature that isn't named has its default value. An element may name another one that comes later.
- `root` elements stand in the order of the project.

A commit names what the client changed since its version:

```json
{
  "id": "_kT3nW0aBcDeFgHiJkLmNoP",
  "version": 12,
  "checksum": "8237423",
  "message": "Added the second edition",
  "elements": [
    {"id": "_a1", "class": "http://example.com/library#//Library", "root": true, "values": {"books": ["_b2", "_c3"]}},
    {"id": "_b2", "class": "http://example.com/library#//Book", "values": {}, "unset": ["tags"]},
    {"id": "_c3", "class": "http://example.com/library#//Book", "values": {"title": "EMF, second edition"}}
  ],
  "deleted": []
}
```

- The commit's `id` has 16 to 64 letters, digits, `_` or `-`. A second request with the same id and version stores nothing.
- `values` has the changed features only, `unset` those that have no value any more. A new element also needs its class.
- `deleted` has to name every element that is gone, also those in a deleted one. References to them end by themselves.
- `root` has to be there for each named element at the top of the project.
- `committed`, with `elements` and `deleted`, is for a client that edited its copy during an earlier commit and still has the old
  version. It names what that commit held.

A merge takes the same, without `id` and `message`, and some more:

- `ask`: `true` to get only the conflicts if there are any that neither `theirs` nor `mine` decides. `theirs` in the answer then
  holds their elements as they are in the newest version.
- `theirs`: the ids of the elements where the others win a conflict.
- `mine`: the ids of the elements where the edits win, as they do without it. It only matters for `ask`.
- `unanswered`: a commit whose answer the client didn't get, as it was sent. If the server stored it, its edits count as
  `committed`. If it didn't, they are merged and not stored.

The answer has `conflicts`, a list of the ids of the elements that are decided together for each conflict; `state`, what changed
since the client's version; and `edits`, the elements where the edits still make a difference, with the edits. Elements in
`edits` take the place of those in `state`.

The answer is `{"overwritten": [ids], "state": {...}}`. The state has all changes since the client's version, and every element
that the client named, as it is now.

| Status | Meaning |
|---|---|
| 400 | The edits don't fit the model. The error says why. |
| 401 | No session, or it has ended. Log in again. |
| 403, 404 | The user may not read or change the project, or there is none. |
| 409 | There is a newer version, and the commit said `"onlyNewest": true`. |
| 410 | The server can't say what changed since that version, because its history was trimmed or it was restored from a backup. Load the model again. |
| 413 | The commit is larger than 32 MB. |
| 422 | The edits were made with another version of the model than the project has now. |
| 423 | Others keep the project or the server busy: the commit's turn didn't come within `emfstore.lease.commitWait`, or too many others commit. Try again. |
| 503 | The server is in maintenance, and the error has the operator's message, or it is stopping. Try again later. |

Errors have the form `{"error": "..."}`.

## Working on the package

It needs Node.js 22.18 or newer.

```bash
cd web/client
npm ci
npm run check && npm test
```

`npm run stage` builds the package as npm gets it, and checks that a program can install and use it.

`WebClientTest` in the server's tests runs the package against a server: a desktop client and the package edit the same project
at random, and after each round both copies must have the same checksum. It is skipped without `npm ci`.
