# emfstore-web-client

Opens and edits the projects of an EMFStore server in a browser, and follows what others commit. A project is a live
[Sapwood](https://github.com/sdybiec/sapwood) model. Sapwood is an implementation of EMF for browsers.

```typescript
import { EmfStoreClient } from "emfstore-web-client";

const client = new EmfStoreClient({ url: "https://models.example.com" });
await client.logIn(user, password);
const [first] = await client.projects();
const project = await client.open(first.id);
project.resource.contents.get(0).eSet("name", "New name");
await project.commit("Renamed");
```

With `storage: new IndexedDbStorage()` in the client's options, projects can also be opened and edited without a connection, and
committed later.

It needs a server of the same or a newer version of the
[EMFStore 2 fork](https://github.com/sdybiec/org.eclipse.emf.emfstore.core), with its interface for web clients turned on.
[Web clients](https://github.com/sdybiec/org.eclipse.emf.emfstore.core/blob/master/docs/web-clients.md) describes both.

Licensed under the Eclipse Public License 1.0.
