# Web clients

A program in a browser can open EMFStore projects and see changes as soon as desktop users commit them. It uses the same
projects, users and rights as desktop clients. It can only read: changing models in the browser isn't possible yet.

There are two parts: an interface on the server that is off by default, and a TypeScript package, `web/client`, that keeps a
project as a live model of [Sapwood](https://github.com/sdybiec/sapwood), an implementation of EMF for browsers. The package
isn't published to npm.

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
- **Don't change the copy.** Changes aren't sent, and the next version overwrites them.
- **`forget` only forgets the session in the browser.** All programs of a user share one session on the server, so ending it would
  log out the user's desktop client, too. Disabling the user ends it everywhere.

The session is kept in memory, so a page that is loaded again needs a new login. Think twice before you store it: any script
on the page could read it and use it as the user.

## Limits

- Reading needs memory for the whole project, in the browser and for a moment on the server.
- Only the newest version of the main branch can be read.
- Text between the elements of a feature map (XML's mixed content) isn't supported.
- Values of data types that only Java knows are given as text.

## The requests

All addresses start with `/web/v1/`. Except for the login, each request needs the header `Authorization: Bearer SESSION`.

| Request | Answer |
|---|---|
| `POST login` with `{"user", "password"}` as `application/json` | `{"session", "user"}` |
| `GET projects` | The projects the user may read: `[{"id", "name", "description", "version"}]` |
| `GET projects/ID/metamodel` | The packages the project uses, as Ecore documents: `[{"nsURI", "ecore"}]` |
| `GET projects/ID/model` | The newest version, see below |
| `GET projects/ID/changes?since=VERSION&checksum=CHECKSUM` | What changed since a version, in the same form |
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

| Status | Meaning |
|---|---|
| 401 | No session, or it has ended. Log in again. |
| 403, 404 | The user may not read the project, or there is none. |
| 410 | The server can't say what changed since that version, because its history was trimmed or it was restored from a backup. Load the model again. |

Errors have the form `{"error": "..."}`.

## Working on the package

It needs Node.js 22.18 or newer.

```bash
cd web/client
npm ci
npm run check && npm test
```

`WebClientTest` in the server's tests runs the package against a server: a desktop client commits random changes, and each
version of the browser's copy must have the same checksum as the project. It is skipped without `npm ci`.
