# Example: a web site on a read-only copy

A small web site about a bowling project. It keeps a [read-only copy](../../docs/features.md#a-read-only-copy-that-stays-up-to-date)
of the project in memory and answers every request from there. It never asks the main server while a reader waits, and it goes on
when the main server can't be reached. Open pages update themselves after a commit.

```
author ── commit ──> EMFStore server ── event, then changes ──> this site ── event ──> open page
                                                                    <── asks for the page again ──
```

## Try it

Start an EMFStore server. Then run the application `org.eclipse.emf.emfstore.example.website.site`, for example from Eclipse with
*Run Configurations > Eclipse Application*, with these environment variables:

| Variable | Meaning |
|---|---|
| `SITE_SERVER_CERTIFICATE` | the server's file `emfstoreServer.crt` |
| `SITE_USER`, `SITE_PASSWORD` | an account. Reading the project is enough, except for the demo |
| `SITE_PROJECT` | the id of the project, not needed for the demo |
| `SITE_DEMO` | `true` shares a new project with 1,000 players and lets some of them win every three seconds. The account must be allowed to share projects |
| `SITE_SERVER`, `SITE_SERVER_PORT` | the server, or a [read-only proxy](../../docs/administration.md#a-read-only-proxy) in front of it. The default is `localhost`, port 8080 |
| `SITE_PROXY_CERTIFICATE` | the certificate of the proxy, if there is one |
| `SITE_FOLDER` | where to keep the copy, so that the site can start without the main server |
| `SITE_HOST`, `SITE_PORT` | where the site listens. The default is `localhost`, port 8000 |

Open <http://localhost:8000/> and watch the victories change.

## How it works

| Class | What it does |
|---|---|
| `Pages` | The pages, as views of the model. Each names the classes that it reads, so a finished page is kept until one of them changes. An index finds the fans of a player. |
| `WebSite` | Opens the copy, and answers requests with Jetty. A page has an `ETag`, so a browser that already has it gets a short "304 Not Modified". |
| `Events` | Tells open pages about a new version. An open page takes a connection, but no thread. |
| `site.js` | Asks for the page again when a new version is announced. With several web servers, it repeats that until the answer has at least the announced version. |
| `MainServer` | Tells the client which certificates to trust. |
| `SampleAuthor` | Plays the author. Your own site doesn't need it. |

## Before you use it for real

- **Put a web server with TLS in front of it,** and your sign-in if you need one. The site has neither.
- **A new version makes every open page ask at the same moment.** With many thousand open pages, let `site.js` wait for a
  random part of a second first.
- **Name all classes of a view.** `WebSiteTest` turns on `setCheckResults`, which finds a missing one.

The [performance guide](../../releng/performance/README.md#a-web-site-on-a-read-only-copy) says how fast it is and how to measure it.
