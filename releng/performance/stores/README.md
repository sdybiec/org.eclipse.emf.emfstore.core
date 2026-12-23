# Comparing EMFStore 1.9.0, this fork and Vellum

Runs the same scenarios through Bindery's `EDocument` interface on three stores,
so each result is what a Bindery user would see: the store plus Bindery's engine for it.

```bash
./prepare.sh BINDERY_CHECKOUT OUTPUT_DIR FORK_P2_REPOSITORY
./run.py OUTPUT_DIR small.json
./run.py OUTPUT_DIR users.json --users 10
./report.py small.json users.json
```

`FORK_P2_REPOSITORY` is the p2 site a full build of this fork makes. `prepare.sh` works on a
copy of the Bindery checkout. It needs access to the libraries Bindery's own build uses,
including Vellum's. `run.py --help` lists the options, such as model size and network delay.

## What is kept the same

- Client code, model, edits, JVM, heap and TLS certificate. The client names an engine's types
  only to connect, to grant access and to call commit, update and sync.
- Processes: the server, the network proxy and each client are processes of their own.
- Order: each trial has a new server and new clients, and the stores alternate.
- Outcome: after each exchange all clients must have the same content, and all stores must
  end with the same content after the same edits.

## What to know when reading the results

- **Storage.** Vellum uses its default, an H2 file database that doesn't force commits to
  disk. EMFStore writes files and doesn't force them either. `--fsync` makes Vellum do so.
- **Round trips** are counted by changes of direction on a connection. With HTTP/2 this is
  approximate.
- **Many users.** In the results of 2026-12-23, Bindery's EMFStore engine synced with an update followed
  by a commit. Since Bindery `af5f780` it uses the fork's `sync()`, which holds a lease. Vellum's sync takes a lock. The client retries after 5 to 25 ms when another
  user was faster. All clients share one machine, so with `--pause 0` the results mostly show CPU use.
- **Not covered:** feature maps, which 1.9.0 can't record, and deletions.

## Results

`results/2026-12-23` holds the results of EMFStore 1.9.0, this fork and Vellum 1.3.0, all run on one
four-core machine. `./report.py results/2026-12-23/*.json` prints them as tables.

| File | Elements | Setting |
| --- | ---: | --- |
| `small.json` | 1,000 | no network delay |
| `large.json` | 30,000 | no network delay |
| `large-after-e4df3ec.json` | 30,000 | both EMFStores again, after the fork's merge was limited to the elements it needs |
| `slow.json` | 1,000 | 100 ms round trip, 250 KB/s each way |
| `users.json` | 1,000 | 10 users, about 1 s between a user's syncs |
| `burst.json` | 1,000 | 10 users without pauses |
| `fsync.json` | 1,000 | Vellum only, forcing commits to disk |
