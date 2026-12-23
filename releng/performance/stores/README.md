# Comparing EMFStore 1.9.0, this fork and Vellum

Runs the same scenarios through Bindery's `EDocument` interface on three stores,
so each result is what a Bindery user would see: the store plus Bindery's engine for it.

```bash
./prepare.sh BINDERY_CHECKOUT OUTPUT_DIR FORK_P2_REPOSITORY [BINDERY_WITH_1.9.0]
./run.py OUTPUT_DIR small.json
./run.py OUTPUT_DIR users.json --users 10
./report.py small.json users.json
```

`FORK_P2_REPOSITORY` is the p2 site a full build of this fork makes.
The checkout's engine must use the fork; for 1.9.0 the script takes an older commit, whose engine
was written for that version, by default `f7bed40`. `prepare.sh` works on a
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
- **Many users.** With 1.9.0, Bindery's engine updates and then commits, and the client tries again
  after 5 to 25 ms when another user was faster. The fork's `sync()` and Vellum's sync wait for
  their turn on the server instead. All clients share one machine, so with `--pause 0` the results
  mostly show CPU use.
- **Two engines.** 1.9.0 runs with the last engine Bindery had for it, so its column also contains
  the differences between the two engines.
- **Not covered:** feature maps, which 1.9.0 can't record, and deletions.

## Results

`results/2026-12-23-e5d0a8b` holds the current results: EMFStore 1.9.0 with Bindery `f7bed40`, and the fork at
`e5d0a8b` and Vellum 1.3.1 with Bindery's engines of December 23, 2026. All ran on one machine with four cores and
15 GB of memory. `./report.py results/2026-12-23-e5d0a8b/*.json` prints them as tables.

| File | Elements | Setting |
| --- | ---: | --- |
| `small.json` | 1,000 | no network delay, 5 trials |
| `large.json` | 30,000 | no network delay, 3 trials |
| `slow.json` | 1,000 | 100 ms round trip, 250 KB/s each way, 3 trials |
| `users.json` | 1,000 | 10 users, about 1 s between a user's syncs, 5 trials |
| `burst.json` | 1,000 | 10 users without pauses, 3 trials |

Median milliseconds:

| Setting and action | 1.9.0 | Fork | Vellum |
| --- | ---: | ---: | ---: |
| 1,000 elements: commit 10 changes | 179 | 71 | 29 |
| 1,000 elements: sync, both users changed | 304 | 138 | 71 |
| 30,000 elements: commit 10 changes | 2,624 | 788 | 344 |
| 30,000 elements: sync, both users changed | 4,404 | 1,483 | 744 |
| 30,000 elements: conflict found | 620 | 505 | 24 |
| 30,000 elements: update over 30 versions | 1,963 | 439 | 528 |
| Slow network: checkout | 3,137 | 583 | 1,217 |
| Slow network: commit 1,000 changes | 6,197 | 770 | 1,980 |
| Slow network: sync, both users changed | 2,588 | 791 | 605 |
| 10 users: sync | 1,794 | 289 | 58 |
| 10 users: slowest 5% of syncs take at least | 14,731 | 840 | 147 |
| 10 users without pauses: sync | 399 | 1,188 | 121 |
| 10 users without pauses: slowest 5% take at least | 23,428 | 1,491 | 2,493 |

- **1.9.0 lost users.** In three of its five trials with 10 users, one client stopped: the server sent an empty reply,
  which 1.9.0 reports as an unreachable server. The numbers above for 10 users come from its other two trials. The fork
  and Vellum completed all trials.
- **Without pauses, 1.9.0's median is misleading.** A few users sync quickly many times while the others wait up to 39
  seconds. Together the ten users finish 2.4 syncs a second on 1.9.0, 8.2 on the fork and 17.7 on Vellum.
- **The fork beats Vellum** at sharing, checking out and committing 1,000 changes over a slow network, because it sends
  less, and when a client opens its workspace after a restart. Vellum is faster at most other actions.
- **Where the fork gained least:** finding a conflict in a large project still reads much of the project, and allocates
  more memory for it on the client than 1.9.0 does (89 MB against 71 MB).
- **Disk:** thirty small commits to the large project add 0.2 MB on both EMFStore servers and 76 MB on Vellum's.

The older folder `results/2026-12-23` holds the first runs, with Vellum 1.3.0 and before the fork's `sync()` and its
faster conflict detection. `fsync.json` there is Vellum alone, forcing commits to disk.
