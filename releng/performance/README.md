# Performance against EMFStore 1.9.0

There are two comparisons:

1. **[EMFStore by itself](scenarios)**, described here. It runs the same test code against 1.9.0 and this fork.
2. **[Through an application](stores/README.md)**: the same comparison through the Bindery client library, with a server
   and clients in processes of their own, up to ten users, and with the Vellum model repository as a third store. It
   needs access to repositories that aren't public.

## Results of December 23, 2026

Median milliseconds, 1.9.0 → fork. [All numbers](scenarios/results/2026-12-23/README.md), with ranges, network traffic
and memory, are in the results folder, together with every measured round as JSON.

| Scenario | 1,000 elements | 10,000 elements | 100,000 elements | 1,000 elements, slow network |
|---|---:|---:|---:|---:|
| Share a project | 105 → 73 | 461 → 220 | 4,534 → 1,801 | 3,224 → 1,020 |
| Check it out | 80 → 40 | 226 → 143 | 2,309 → 1,406 | 3,630 → 567 |
| Commit 10 changes | 149 → 66 | 503 → 208 | 4,718 → 2,164 | 2,806 → 698 |
| Update with 10 changes | 85 → 44 | 267 → 133 | 3,080 → 1,310 | 1,876 → 471 |
| Commit 1,000 changes | 385 → 129 | 756 → 277 | 5,236 → 2,320 | 6,860 → 900 |
| Update with 1,000 changes | 123 → 74 | 312 → 144 | 3,209 → 795 | 5,719 → 648 |
| Update, nothing new | 34 → 6 | 35 → 6 | 40 → 5 | 1,343 → 215 |
| Update, then commit; both sides changed 10 elements | 253 → 112 | 721 → 384 | 7,839 → 3,980 | 4,719 → 1,395 |
| Merge 10 changes with 10 others | 125 → 56 | 305 → 195 | 3,318 → 1,937 | 1,909 → 489 |
| The same with conflicts | 135 → 57 | 316 → 190 | 3,185 → 1,858 | 1,918 → 488 |
| Merge 1,000 changes with 1,000 others | 28,060 → 441 | 28,706 → 679 | not run | not run |
| The same with conflicts | 42,286 → 629 | 43,109 → 798 | not run | not run |
| Revert 1,000 changes | 22,631 → 72 | 22,899 → 89 | 23,746 → 125 | 23,622 → 127 |

In short:

- The median of the fork is lower in every scenario, on every project size and network measured.
- **Large merges and reverts** gain most: from 20 to 40 seconds to less than one.
- **On a slow network** the fork needs a third of the time or less, because it makes less than half as many round trips
  and sends about a tenth of the data or less.
- **Large projects** still cost time in proportion to their size: a commit of 10 changes takes 2 seconds with 100,000
  elements. The project's checksum is computed on both sides, and saving writes the whole project.
- **Memory** that a checked out project keeps hardly changed: 81 MB against 85 MB for 100,000 elements. The fork
  allocates less while it works.

At 1,000 elements without network delay, the slowest rounds of the fork overlap with the fastest of 1.9.0 in several
scenarios. The results folder marks them. The medians differ clearly there too, but don't read much into the exact
factor.

## Method

**What is compared.** 1.9.0 is the branch `baseline-1.9.0` (`44be6c2`): the sources of the tag 1.9.0, with the changes
needed to build and run them on Java 21 and with the test harness. The released 1.9.0 ran on older Java versions, so
this is not a measurement of the original download. The fork is `e5d0a8b`. Both use the same Eclipse and EMF libraries.

**What is measured.** `ScenarioPerformanceTest` creates a project of elements in groups of ten, with one name, one more
attribute and one cross-reference each. It then goes through the scenarios in the order of the table with two copies of
the project and a fixed random seed. Only the named step is timed. After each merge the test checks that an
element has the same name in both copies. A merge keeps the local change in each conflict, without a user.

**How often.** Each run is a new JVM with an empty workspace and an empty server. Its first round is a warm-up and is
dropped. The two versions take turns, and the one that starts changes from run to run.

| Elements | Network | JVMs of each version | Measured rounds in each |
|---:|---|---:|---:|
| 1,000 | none | 5 | 5 |
| 1,000 | wide area, slow | 3 | 3 |
| 10,000 | none | 3 | 3 |
| 100,000 | none | 3 | 2 |

Large merges take 1.9.0 more than a minute, so each JVM measures them once.

**Network.** A proxy between client and server delays and throttles the traffic: 25 ms each way and 1 MB/s for *wide
area*, 100 ms and 128 KB/s for *slow*. It works on whole connections, so it doesn't imitate lost packets. It also counts
the bytes and the times the direction of the traffic changes, which is the number of round trips. On a fast network it
sees more changes of direction for the same calls.

**Machine.** A virtual machine with 4 cores of an Intel Xeon at 2.1 GHz and 15 GB of memory, with Linux, Java 21 and
heaps of 4 GB. No other program used much of the CPU at the time.

## What the numbers don't say

- Client and server share one JVM, so times contain both, and allocated memory is the sum.
- One user works at a time.
- The model is synthetic: small elements, few attributes, only renames. There are no feature maps, which 1.9.0 can't
  record, no deletions and no attachments.
- There is no user interface and no transactional editing domain.
- Two versions of the software differ in more than one way. The table doesn't show which change caused which gain.

## A regatta day

`RegattaDayTest` is a day on which the results of a regatta come in: 90 batches to one project of 10,000 elements. A batch has
between ten and some thousand recorded changes. All data is made up, and only the sizes and kinds of the changes follow real
use. One client captures the results. A second corrects entries after every fourth batch, and merges. A third only follows. A
fourth is offline all day.

Milliseconds, 1.9.0 → fork. [All numbers](scenarios/results/2027-01-02/README.md) are in the results folder.

| Step | No network delay | 50 ms round trip, 1 MB/s |
|---|---:|---:|
| Check out in the morning | 289 → 144 | 5,117 → 405 |
| Send a batch, typical size | 817 → 362 | 2,514 → 686 |
| Send a large batch | 1,060 → 470 | 4,094 → 800 |
| Receive a typical batch | 454 → 151 | 1,441 → 286 |
| Merge corrections with up to four batches, and send them | 1,209 → 604 | 4,823 → 1,006 |
| All sending, merging and receiving of the day | 160,487 → 69,012 | 515,464 → 119,568 |
| Catch up in the evening after a day offline | 3,281 → 2,674 | 62,761 → 3,857 |
| Check out in the evening | 415 → 196 | 7,122 → 555 |
| Open the version from midday | 627 → 268 | 7,178 → 593 |

- **Traffic** makes the difference on a real network. The day takes 7.4 MB instead of 200 MB, and 830 round trips instead of
  more than 4,500.
- **Catching up** gains little without a network delay, and there the ranges of the two versions overlap. About half of the
  fork's time goes into the check that no listener changes the model during the update
  (`emfstore.foreignChanges`), which 1.9.0 doesn't have.
- **The files on the server** are about as large, 64 MB against 66 MB, because this server doesn't compress them.
- **`EcoreUtil.delete`** isn't part of this, but it can cost more than all of EMFStore: it searches the whole model for each
  deleted element. The first version of this test replaced results that way, and capturing a large batch took up to 27 seconds.
  With `EcoreUtil.deleteAll` for many elements at once the model is searched only once.

Medians of three runs without a delay, and of one run with it. The users take turns in one JVM, so this says nothing about many
requests at once. To run it, prepare as [below](#run-it-yourself), then:

```bash
releng/performance/scenarios/run.py /tmp/perf day.json --day --elements 10000 --batches 90 --runs 3 --repetitions 1
```

Every build runs a short day and checks it against `regatta-day-limits.properties`.

## Read-only replicas

A [replica](../../docs/features.md#a-read-only-copy-that-stays-up-to-date) has nothing of its own to protect, so its update neither
computes the checksum nor saves the project. Its cost depends on the changes, not on the size of the project. Medians in
milliseconds, measured on December 27, 2026 without network delay, for updates with 10 changes:

| | 1,000 elements | 100,000 elements |
|---|---|---|
| Update of a local project | 39 | 814 |
| Update of a replica | 14 | 13 |
| Checkout of a local project, once | 57 | 1,603 |
| Opening a replica from the server, once | 318 | 1,298 |
| Opening a replica from its folder, once | 13 | 966 |

A replica can keep [two copies](../../docs/features.md#two-copies-so-that-nobody-waits) of the model, so that readers don't wait for
an update. With 100,000 elements, one index and one thread that reads all the time, medians of 5 rounds:

| | One copy | Two copies |
|---|---|---|
| Longest read during an update with 10 changes | 0.3 ms | less than 0.05 ms |
| Longest read during an update with 5,000 changes | 28 ms | less than 0.05 ms |
| Update with 10 changes, all copies | 16 ms | 15 ms |
| Update with 5,000 changes, all copies | 96 ms | 127 ms |
| Memory that stays in use | 137 to 143 MB | 234 to 239 MB |

That is for readers that take microseconds. With one copy, a slow reader holds up all others for as long as it takes. Finding an
element by its name took 0.02 ms with an index, and 8 to 25 ms by searching the model.

The [view cache](../../docs/features.md#keeping-finished-views) pays off for views that look at many elements. With 100,000
elements and one thread:

| | Computed | From the cache |
|---|---|---|
| Page about one element and its ten neighbors, found with an index | 2.8 µs | 0.2 µs |
| First 100 names with a certain ending, sorted | 54 ms | 0.2 µs |

With four threads on four cores, a cached view took about 5 µs per call and thread. Other tests used the machine at the same time,
so take these numbers as rough.

Without a collect time, a view showed a commit about half a second before the author's client had finished that commit, because
the server announces a version as soon as it is stored (median of 5 rounds, no network delay).

The updates in the first table are medians of 20 and 9 rounds after one to warm up. Whatever is measured once includes loading classes, so the
small numbers say little. Run it with:

```bash
./mvnw -f releng/emfstore-parent/pom.xml verify -pl :org.eclipse.emf.emfstore.performance.test -Dskip-scenarios-ted=true -Dskip-regatta-day=true -Demfstore.tests.default.skip=true -Demfstore.tests.variants.skip=true -Demfstore.perf.testClass=ReplicaPerformanceTest "-Demfstore.perf.args=-Demfstore.perf.elements=100000 -Demfstore.perf.repetitions=9 -Demfstore.perf.twoCopies=true -Xmx3g"
```

## A web site on a read-only copy

The [example web site](../../bundles/org.eclipse.emf.emfstore.example.website/README.md) shows how much of this reaches a reader.
`WebSitePerformanceTest` opens 1,000 pages at once: 40% the home page, 25% a league, 25% a player and 10% one of eight searches.
Every three seconds the author commits, with 10 players that win and 10 fans that change, and each open page asks for itself again.
A fifth of the readers go to another page in between.

Time from the end of the commit until an open page shows it, measured on December 29, 2026:

| Network between the site and the main server | 1,000 players: median | 95% | 20,000 players: median | 95% |
|---|---|---|---|---|
| No delay | 1.1 s | 1.2 s | 1.0 s | 1.1 s |
| 25 ms each way, 1 MB/s | 1.2 s | 1.2 s | 1.1 s | 1.3 s |
| 100 ms each way, 128 KB/s | 1.6 s | 1.8 s | 1.5 s | 1.6 s |

- **One second of that is waiting on purpose:** a copy collects changes for a second before it updates. For less, use
  `setCollectMs`.
- **The main server sends about 2 KB per commit,** however many readers there are.

What the [view cache](../../docs/features.md#keeping-finished-views) saves, without network delay:

| | 1,000 players | 20,000 players |
|---|---|---|
| Requests answered without computing the page | 76% | 57% |
| The same if no finished page is kept, because readers who ask at the same time still share one | 30% | 41% |
| Requests answered with "304 Not Modified" | 64% | 84% |
| Memory for finished pages | 0.6 MB | 2.4 MB |

The share is lower with more players because the readers then look at more different pages. CPU time says little for small
models: a page takes less time to compute than to send. The cache matters for pages that look at many elements.

**Ask the cache outside a read of the model.** With 20,000 players, a first version of the site asked within one. Then readers don't
share what is being computed, and after each commit many threads sorted all players at once:

| 20,000 players, no network delay | Within a read | Outside |
|---|---|---|
| Time until 95% of the pages show a commit | 2.4 s | 1.2 s |
| CPU time per commit | 6.6 s | 2.5 s |
| CPU time per commit if no finished page is kept | 48.8 s | 3.1 s |

The CPU time includes the main server, the author and the 1,000 readers, which all ran in one process on four cores. The network
to the readers had no delay. Each number is from one run with 5 commits after a warm-up. Run it with:

```bash
./mvnw -f releng/emfstore-parent/pom.xml verify -pl :org.eclipse.emf.emfstore.performance.test -Dskip-scenarios-ted=true -Dskip-regatta-day=true -Demfstore.tests.default.skip=true -Demfstore.tests.variants.skip=true -Demfstore.perf.testClass=WebSitePerformanceTest "-Demfstore.perf.args=-Demfstore.perf.elements=20000 -Demfstore.perf.repetitions=5 -Demfstore.perf.readers=1000 -Xmx3g"
```

**The cache was moved to Guava afterwards,** in 2.11.0. Measured one after the other on the same day, the site was as fast as before,
within the differences between two runs of the same code (95% of the pages after 1.10 to 1.15 s with 20,000 players, 1.13 s
before). A single hit takes longer: 0.2 instead of 0.1 µs, and with four threads that ask for the same page about 5 instead of
2 µs. The tables above are from before the change, except for the times of a cached view.

## Long histories

`LongHistoryTest` measures a server with a project of 1,000 elements and many versions. It commits 50 versions, repeats the last
two in the server's files up to the wanted number, and starts the server on the result.

| | 1,000 versions | 10,000 | 100,000 |
|---|---|---|---|
| Commit of 10 changes, median of 20 | 59 ms | 68 ms | 180 ms |
| Update with 10 changes, median of 20 | 38 ms | 37 ms | 34 ms |
| Checkout of the newest version | 64 ms | 40 ms | 64 ms |
| Checkout of a version from the middle | 99 ms | 76 ms | 69 ms |
| List of the newest 25 versions | 39 ms | 43 ms | 18 ms |
| Start of the server | 0.4 s | 0.4 s | 1.0 s |
| Memory in use, client and server together | 35 MB | 40 MB | 113 MB |
| Search for a tag that no version has | 0.4 s | 2.0 s | 9.7 s |

A commit gets slower because the server rewrites the file that lists all versions, 3.7 MB with 100,000 of them. The search for a
tag or a date reads versions one by one. The machine had a local disk and four cores. Each length was measured once, and the
lengths ran in one or two processes, so small differences between the columns say nothing. Run it with (100,000 versions need 2 GB
of disk):

```bash
./mvnw -f releng/emfstore-parent/pom.xml verify -pl :org.eclipse.emf.emfstore.performance.test -Dskip-scenarios-ted=true -Dskip-regatta-day=true -Demfstore.tests.default.skip=true -Demfstore.tests.variants.skip=true -Demfstore.perf.testClass=LongHistoryTest "-Demfstore.perf.args=-Demfstore.perf.versions=1000,10000,100000"
```

`-Demfstore.perf.elements=250000` with one version block (`-Demfstore.perf.versions=50 -Xmx5g`) measures a project of 56 MB instead: a
commit took 3.2 s, of which the server needed 1.7 to 2.0 s, and an update 1.3 s. A [prototype](tessera/README.md) shows how a server
could commit to a project of that size in a fraction of the time.

## Stored files and compression

`StorageSizeTest` measures how large the files of a server are, and what gzip makes of them. It fills a project with elements that
have a name, a description and a reference, and commits a mix of renamed, rewritten, linked, new and deleted elements. Names and
descriptions are random words, because repeated text would flatter the compression. Measured on January 2, 2027; KB are 1,000 bytes:

| Changes of one commit | Uncompressed | Level 1 | Level 6 |
|---|---|---|---|
| 1 edit | 1.6 KB | 0.6 KB | 0.6 KB |
| 10 edits | 9.5 KB | 2.0 KB | 1.8 KB |
| 100 edits | 89 KB | 13 KB | 10 KB |
| 1,000 edits | 866 KB | 117 KB | 83 KB |

| Whole project | Uncompressed | Level 1 | Level 6 | Time to compress, level 1 / 6 |
|---|---|---|---|---|
| 1,000 elements | 0.26 MB | 0.06 MB | 0.06 MB | 1 / 5 ms |
| 10,000 elements | 2.5 MB | 0.64 MB | 0.56 MB | 15 / 56 ms |
| 100,000 elements | 25 MB | 6.5 MB | 5.7 MB | 150 / 570 ms |

Reading the largest one back takes 0.07 s longer than without compression.

### What takes the space

One saved project is as large as many commits, so how often it is saved matters most. This is calculated from the sizes above for
1,000 versions of a project that doesn't grow, on a disk with blocks of 4 KB:

| Elements | Edits per commit | Saved every | Uncompressed | Share of saved projects | Only changes compressed | Both compressed |
|---|---|---|---|---|---|---|
| 1,000 | 100 | 50 versions | 100 MB | 5% | 26 MB | 22 MB |
| 10,000 | 100 | 50 versions | 147 MB | 36% | 74 MB | 36 MB |
| 10,000 | 10 | 50 versions | 70 MB | 76% | 61 MB | 24 MB |
| 10,000 | 10 | 10 versions | 272 MB | 94% | 264 MB | 75 MB |
| 10,000 | 10 | every version | 2,550 MB | 99% | 2,542 MB | 654 MB |
| 100,000 | 10 | 50 versions | 548 MB | 97% | 540 MB | 164 MB |

As a rule of thumb, saved projects take more space than changes if the project has more elements than 3.5 × edits per commit ×
versions between two saved ones. Going from every version to every 50th saves more than any compression.

### Why it works like this

- **Both kinds of files are compressed.** Changes shrink more, but for most projects the saved ones take more space. Compressing
  only the changes would leave up to 99% as it is.
- **Level 1 is the default.** For a saved project, level 6 is 13% smaller and takes four times as long.
- **The latest saved project stays uncompressed.** The server writes it with every commit, and usually deletes it with the next.
  Compressing it would add 0.15 s to each commit to a project of 100,000 elements, and save nothing in the long run. It is
  compressed when the next version replaces it and it stays, which is one commit in 50.
- **Each file is compressed by itself.** Packing many versions into one file would save more, because most change files are small
  and alike: 24,000 files of our tests shrank 6.5 times one by one and 16 times as one. But then a commit, trimming, or one damaged
  byte would affect many versions instead of one. Small files have a limit, too: a disk uses at least one block for each.
- **Names don't change.** Each version has exactly one file for its changes, compressed or not, so no two can contradict each other.
- **A file system that compresses** (Btrfs, ZFS, NTFS) does much of this without EMFStore, and then there is no reason to turn
  compression on here as well. It isn't available everywhere, and containers and cloud disks often lack it.

These projects are made up. Real edits are often more alike: the change files of one real server shrank 28 times. `storage` shows
what your projects take, with saved projects (`statesBytes`) and changes (`changesBytes`) apart.

To measure it again (about a minute; `emfstore.perf.sizes` names the numbers of elements):

```bash
./mvnw -f releng/emfstore-parent/pom.xml verify -pl :org.eclipse.emf.emfstore.performance.test -Dskip-scenarios-ted=true -Dskip-regatta-day=true -Demfstore.tests.default.skip=true -Demfstore.tests.variants.skip=true -Demfstore.perf.testClass=StorageSizeTest "-Demfstore.perf.args=-Demfstore.perf.sizes=1000,10000,100000 -Xmx5g"
```

## Run it yourself

You need Java 21, Python 3, Git, `xvfb-run`, 3 GB of disk and access to Maven Central and download.eclipse.org.

```bash
releng/performance/scenarios/prepare.sh /tmp/perf
```

```bash
releng/performance/scenarios/run.py /tmp/perf lan-1000.json --elements 1000 --runs 5 --repetitions 5 --large 1
```

```bash
releng/performance/scenarios/report.py lan-1000.json
```

`prepare.sh` builds both versions, which takes some minutes. The settings of each published result are in its JSON file.
Close other programs, and leave the machine alone while it measures. The harness uses port 8080.

The workflow `performance.yml` runs a shorter comparison on GitHub for each push. Its machines vary too much for exact
numbers, but it shows when something gets much slower.
