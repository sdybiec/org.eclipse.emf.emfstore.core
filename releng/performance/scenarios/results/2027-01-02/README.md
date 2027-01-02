# Results of January 2, 2027

A [regatta day](../../../README.md#a-regatta-day) on both versions. Each cell has the median of all measurements and, in brackets, the
fastest and the slowest one. Steps that recur during the day are measured each time.

## A regatta day with 90 batches, 10,000 elements, lan profile

3 JVMs of each version, 1 measured rounds each; 4 cores (Intel(R) Xeon(R) Processor @ 2.10GHz), 15 GB, 4g heap; 1.9.0 harness 1fbb67d, fork 8d2eb78

| Scenario | 1.9.0, ms | Fork, ms | Fork / 1.9.0 | Round trips | KB sent and received | MB allocated, whole JVM |
|---|---:|---:|---:|---:|---:|---:|
| morning-checkout | 289 (287–367) | 144 (139–155) | 0.50 | 17 → 2 | 4,642 → 224 | 58.3 → 25.7 |
| capture | 26.0 (0.9–165) | 11.0 (0.6–89.1) | 0.42, ranges overlap | 0 → 0 | 0.0 → 0.0 | 9.5 → 7.5 |
| sync-small | 675 (415–1,415) | 295 (197–557) | 0.44, ranges overlap | 45 → 7 | 161 → 10.4 | 148 → 53.5 |
| follow-small | 367 (250–515) | 122 (82.3–180) | 0.33 | 18 → 2 | 119 → 6.5 | 63.2 → 12.8 |
| sync-medium | 817 (469–2,377) | 362 (237–1,071) | 0.44, ranges overlap | 45 → 6 | 1,565 → 53.4 | 192 → 79.4 |
| follow-medium | 454 (257–611) | 151 (95.0–260) | 0.33, ranges overlap | 18 → 2 | 1,526 → 59.3 | 84.8 → 22.1 |
| desk-sync | 1,209 (680–1,541) | 604 (350–1,032) | 0.50, ranges overlap | 45 → 6 | 6,966 → 260 | 278 → 137 |
| follow-desk | 396 (259–519) | 125 (86.7–172) | 0.32 | 18 → 2 | 35.0 → 3.5 | 74.7 → 15.2 |
| sync-large | 1,060 (758–3,788) | 470 (334–1,408) | 0.44, ranges overlap | 45 → 6 | 2,622 → 84.5 | 242 → 124 |
| follow-large | 511 (401–647) | 203 (161–315) | 0.40 | 18 → 2 | 2,586 → 98.6 | 106 → 40.2 |
| whole-day | 160,487 (153,213–175,078) | 69,012 (65,400–70,950) | 0.43 | 6568 → 830 | 200,376 → 7,384 | 33,887 → 15,256 |
| late-update | 3,281 (2,997–3,306) | 2,674 (2,174–3,166) | 0.82, ranges overlap | 17 → 2 | 64,449 → 2,278 | 1,307 → 902 |
| evening-checkout | 415 (399–512) | 196 (175–235) | 0.47 | 18 → 2 | 6,681 → 364 | 92.1 → 38.7 |
| open-midday | 627 (538–712) | 268 (251–290) | 0.43 | 9 → 1 | 6,762 → 350 | 171 → 71.3 |

The project's files on the server: 66.1 MB on 1.9.0, 63.5 MB on the fork.

## A regatta day with 90 batches, 10,000 elements, wan profile

1 JVMs of each version, 1 measured rounds each; 4 cores (Intel(R) Xeon(R) Processor @ 2.10GHz), 15 GB, 4g heap; 1.9.0 harness 1fbb67d, fork 8d2eb78

| Scenario | 1.9.0, ms | Fork, ms | Fork / 1.9.0 | Round trips | KB sent and received | MB allocated, whole JVM |
|---|---:|---:|---:|---:|---:|---:|
| morning-checkout | 5,117 (5,117–5,117) | 405 (405–405) | 0.08 | 12 → 2 | 4,642 → 224 | 58.8 → 25.7 |
| capture | 30.8 (0.8–162) | 12.2 (0.8–67.5) | 0.40, ranges overlap | 0 → 0 | 0.0 → 0.0 | 9.4 → 7.5 |
| sync-small | 1,711 (1,464–2,570) | 566 (496–830) | 0.33 | 30 → 6 | 161 → 10.4 | 149 → 53.5 |
| follow-small | 858 (719–997) | 227 (205–285) | 0.27 | 12 → 2 | 119 → 6.5 | 63.2 → 12.8 |
| sync-medium | 2,514 (1,733–4,551) | 686 (510–1,344) | 0.27 | 31 → 6 | 1,565 → 53.6 | 191 → 79.4 |
| follow-medium | 1,441 (913–2,374) | 286 (219–372) | 0.20 | 12 → 2 | 1,526 → 59.3 | 85.0 → 22.1 |
| desk-sync | 4,823 (2,233–9,021) | 1,006 (706–1,378) | 0.21 | 30 → 6 | 6,966 → 260 | 277 → 138 |
| follow-desk | 867 (738–985) | 233 (212–258) | 0.27 | 12 → 2 | 35.0 → 3.5 | 74.7 → 15.2 |
| sync-large | 4,094 (2,994–7,333) | 800 (675–1,769) | 0.20 | 31 → 6 | 2,622 → 84.7 | 241 → 124 |
| follow-large | 2,786 (1,977–3,435) | 365 (279–450) | 0.13 | 12 → 2 | 2,586 → 98.7 | 106 → 40.2 |
| whole-day | 515,464 (515,464–515,464) | 119,568 (119,568–119,568) | 0.23 | 4562 → 829 | 200,376 → 7,384 | 33,869 → 15,273 |
| late-update | 62,761 (62,761–62,761) | 3,857 (3,857–3,857) | 0.06 | 12 → 2 | 64,449 → 2,277 | 1,309 → 902 |
| evening-checkout | 7,122 (7,122–7,122) | 555 (555–555) | 0.08 | 12 → 2 | 6,681 → 364 | 92.1 → 38.7 |
| open-midday | 7,178 (7,178–7,178) | 593 (593–593) | 0.08 | 6 → 1 | 6,762 → 350 | 171 → 71.4 |

The project's files on the server: 66.1 MB on 1.9.0, 63.5 MB on the fork.

