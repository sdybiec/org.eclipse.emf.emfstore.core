# Results of December 23, 2026

Each cell has the median of all measured rounds and, in brackets, the fastest and the slowest round. The
[method](../../README.md) explains the scenarios.

## 1,000 elements, lan profile

5 JVMs of each version, 5 measured rounds each; 4 cores (Intel(R) Xeon(R) Processor @ 2.10GHz), 15 GB, 4g heap; 1.9.0 harness 44be6c2, fork e5d0a8b

| Scenario | 1.9.0, ms | Fork, ms | Fork / 1.9.0 | Round trips | KB sent and received | MB allocated, whole JVM |
|---|---:|---:|---:|---:|---:|---:|
| share | 105 (73.8–134) | 73.4 (57.3–95.8) | 0.70, ranges overlap | 14 → 5 | 253 → 19.3 | 11.8 → 4.1 |
| checkout | 80.3 (57.8–111) | 39.5 (29.6–59.3) | 0.49, ranges overlap | 18 → 2 | 259 → 16.6 | 9.5 → 3.2 |
| commit-small | 149 (96.8–215) | 66.1 (50.1–100) | 0.44, ranges overlap | 27 → 3 | 38.7 → 3.1 | 18.5 → 5.5 |
| update-small | 84.8 (59.5–114) | 44.2 (30.8–71.2) | 0.52, ranges overlap | 18 → 2 | 27.6 → 2.9 | 10.2 → 3.1 |
| commit-large | 385 (286–482) | 129 (90.3–160) | 0.34 | 27 → 3 | 542 → 20.8 | 193 → 46.6 |
| update-large | 123 (79.9–153) | 73.9 (56.6–117) | 0.60, ranges overlap | 18 → 2 | 532 → 22.6 | 26.0 → 12.3 |
| update-nothing | 34.3 (26.4–52.6) | 5.9 (4.2–9.9) | 0.17 | 14 → 1 | 16.1 → 1.2 | 3.6 → 0.2 |
| sync | 253 (185–316) | 112 (88.2–172) | 0.44 | 45 → 6 | 66.6 → 7.2 | 36.4 → 14.5 |
| merge-small | 125 (79.2–164) | 55.5 (41.5–69.3) | 0.44 | 18 → 2 | 27.7 → 2.9 | 18.4 → 9.3 |
| conflict-small | 135 (88.4–151) | 56.9 (39.4–81.8) | 0.42 | 18 → 2 | 27.6 → 2.9 | 22.6 → 9.6 |
| merge-large | 28,060 (23,808–34,919) | 441 (397–524) | 0.02 | 18 → 2 | 530 → 21.9 | 6,906 → 340 |
| conflict-large | 42,286 (37,710–55,233) | 629 (513–755) | 0.01 | 17 → 2 | 530 → 20.7 | 10,599 → 445 |
| revert-large | 22,631 (19,301–26,996) | 72.2 (56.1–101) | 0.00 | 0 → 0 | 0.0 → 0.0 | 5,239 → 94.2 |

Memory kept after a checkout: 0.8 MB on 1.9.0, 0.8 MB on the fork.

## 10,000 elements, lan profile

3 JVMs of each version, 3 measured rounds each; 4 cores (Intel(R) Xeon(R) Processor @ 2.10GHz), 15 GB, 4g heap; 1.9.0 harness 44be6c2, fork e5d0a8b

| Scenario | 1.9.0, ms | Fork, ms | Fork / 1.9.0 | Round trips | KB sent and received | MB allocated, whole JVM |
|---|---:|---:|---:|---:|---:|---:|
| share | 461 (344–549) | 220 (197–261) | 0.48 | 14 → 5 | 2,412 → 152 | 77.9 → 23.6 |
| checkout | 226 (189–262) | 143 (118–161) | 0.63 | 18 → 2 | 2,423 → 150 | 45.4 → 23.8 |
| commit-small | 503 (433–576) | 208 (186–235) | 0.41 | 26 → 3 | 38.7 → 3.1 | 90.1 → 33.6 |
| update-small | 267 (216–323) | 133 (124–149) | 0.50 | 18 → 2 | 27.6 → 2.9 | 45.3 → 14.6 |
| commit-large | 756 (625–891) | 277 (244–309) | 0.37 | 26 → 3 | 543 → 22.4 | 262 → 74.5 |
| update-large | 312 (260–363) | 144 (121–154) | 0.46 | 18 → 2 | 533 → 24.1 | 60.8 → 20.7 |
| update-nothing | 34.5 (26.6–43.1) | 6.2 (5.2–6.5) | 0.18 | 14 → 1 | 16.1 → 1.2 | 3.6 → 0.2 |
| sync | 721 (603–836) | 384 (334–410) | 0.53 | 45 → 7 | 66.6 → 7.3 | 141 → 65.4 |
| merge-small | 305 (264–375) | 195 (159–225) | 0.64 | 18 → 2 | 27.7 → 2.9 | 53.1 → 35.4 |
| conflict-small | 316 (287–392) | 190 (168–214) | 0.60 | 18 → 2 | 27.6 → 2.9 | 57.3 → 35.5 |
| merge-large | 28,706 (28,111–34,815) | 679 (660–923) | 0.02 | 17 → 2 | 530 → 23.3 | 6,941 → 441 |
| conflict-large | 43,109 (40,794–49,954) | 798 (787–1,106) | 0.02 | 18 → 2 | 528 → 20.6 | 10,592 → 478 |
| revert-large | 22,899 (20,963–24,394) | 88.8 (63.5–121) | 0.00 | 0 → 0 | 0.0 → 0.0 | 5,243 → 94.3 |

Memory kept after a checkout: 8.0 MB on 1.9.0, 7.7 MB on the fork.

## 100,000 elements, lan profile

3 JVMs of each version, 2 measured rounds each; 4 cores (Intel(R) Xeon(R) Processor @ 2.10GHz), 15 GB, 4g heap; 1.9.0 harness 44be6c2, fork e5d0a8b

| Scenario | 1.9.0, ms | Fork, ms | Fork / 1.9.0 | Round trips | KB sent and received | MB allocated, whole JVM |
|---|---:|---:|---:|---:|---:|---:|
| share | 4,534 (4,394–4,970) | 1,801 (1,636–2,121) | 0.40 | 14 → 5 | 24,243 → 1,607 | 755 → 227 |
| checkout | 2,309 (1,947–2,463) | 1,406 (1,324–1,573) | 0.61 | 18 → 2 | 24,304 → 1,607 | 437 → 234 |
| commit-small | 4,718 (3,952–5,649) | 2,164 (2,101–2,422) | 0.46 | 27 → 3 | 38.7 → 3.2 | 815 → 317 |
| update-small | 3,080 (2,564–3,434) | 1,310 (1,224–1,408) | 0.43 | 18 → 2 | 27.6 → 2.9 | 403 → 132 |
| commit-large | 5,236 (4,519–5,979) | 2,320 (2,184–2,514) | 0.44 | 27 → 4 | 543 → 24.0 | 985 → 355 |
| update-large | 3,209 (2,552–3,895) | 795 (696–1,045) | 0.25 | 18 → 2 | 533 → 25.6 | 429 → 105 |
| update-nothing | 39.6 (35.3–44.7) | 5.4 (5.2–5.9) | 0.14 | 14 → 1 | 16.1 → 1.2 | 3.6 → 0.2 |
| sync | 7,839 (7,054–9,044) | 3,980 (3,319–5,047) | 0.51 | 45 → 6 | 66.6 → 7.2 | 1,225 → 578 |
| merge-small | 3,318 (2,550–3,558) | 1,937 (1,616–2,385) | 0.58 | 18 → 2 | 27.7 → 3.0 | 418 → 298 |
| conflict-small | 3,185 (2,704–3,767) | 1,858 (1,586–2,160) | 0.58 | 18 → 2 | 27.6 → 2.9 | 412 → 298 |
| revert-large | 23,746 (21,495–27,220) | 125 (83.5–180) | 0.01 | 0 → 0 | 0.0 → 0.0 | 5,239 → 95.0 |

Memory kept after a checkout: 84.5 MB on 1.9.0, 81.2 MB on the fork.

## 1,000 elements, wan profile

3 JVMs of each version, 3 measured rounds each; 4 cores (Intel(R) Xeon(R) Processor @ 2.10GHz), 15 GB, 4g heap; 1.9.0 harness 44be6c2, fork e5d0a8b

| Scenario | 1.9.0, ms | Fork, ms | Fork / 1.9.0 | Round trips | KB sent and received | MB allocated, whole JVM |
|---|---:|---:|---:|---:|---:|---:|
| share | 646 (632–671) | 303 (290–352) | 0.47 | 9 → 4 | 253 → 19.2 | 11.8 → 4.1 |
| checkout | 731 (716–740) | 160 (156–167) | 0.22 | 12 → 2 | 259 → 16.6 | 9.5 → 3.2 |
| commit-small | 785 (764–798) | 230 (223–249) | 0.29 | 18 → 3 | 38.6 → 3.1 | 18.1 → 5.5 |
| update-small | 516 (509–537) | 162 (147–166) | 0.31 | 12 → 2 | 27.5 → 2.9 | 10.1 → 3.1 |
| commit-large | 1,521 (1,460–1,640) | 348 (318–378) | 0.23 | 19 → 3 | 538 → 21.0 | 193 → 47.6 |
| update-large | 1,017 (997–1,032) | 212 (188–228) | 0.21 | 12 → 2 | 528 → 22.7 | 26.0 → 12.4 |
| update-nothing | 354 (351–363) | 58.5 (57.7–61.9) | 0.17 | 9 → 1 | 16.1 → 1.2 | 3.6 → 0.2 |
| sync | 1,320 (1,290–1,358) | 456 (432–494) | 0.35 | 30 → 6 | 66.5 → 7.2 | 36.3 → 14.6 |
| merge-small | 547 (539–573) | 175 (168–191) | 0.32 | 12 → 2 | 27.6 → 2.9 | 18.4 → 9.4 |
| conflict-small | 557 (537–578) | 176 (164–191) | 0.32 | 12 → 2 | 27.6 → 2.9 | 22.6 → 9.6 |
| revert-large | 21,917 (20,290–25,119) | 122 (74.8–231) | 0.01 | 0 → 0 | 0.0 → 0.0 | 5,200 → 94.8 |

Memory kept after a checkout: 0.8 MB on 1.9.0, 0.8 MB on the fork.

## 1,000 elements, slow profile

3 JVMs of each version, 3 measured rounds each; 4 cores (Intel(R) Xeon(R) Processor @ 2.10GHz), 15 GB, 4g heap; 1.9.0 harness 44be6c2, fork e5d0a8b

| Scenario | 1.9.0, ms | Fork, ms | Fork / 1.9.0 | Round trips | KB sent and received | MB allocated, whole JVM |
|---|---:|---:|---:|---:|---:|---:|
| share | 3,224 (3,206–3,231) | 1,020 (1,009–1,026) | 0.32 | 9 → 4 | 253 → 19.3 | 11.8 → 4.1 |
| checkout | 3,630 (3,626–3,648) | 567 (562–570) | 0.16 | 12 → 2 | 259 → 16.7 | 9.5 → 3.2 |
| commit-small | 2,806 (2,785–2,817) | 698 (685–704) | 0.25 | 18 → 3 | 38.6 → 3.1 | 18.4 → 5.5 |
| update-small | 1,876 (1,867–1,890) | 471 (465–479) | 0.25 | 12 → 2 | 27.5 → 2.9 | 10.2 → 3.1 |
| commit-large | 6,860 (6,821–6,983) | 900 (887–925) | 0.13 | 19 → 3 | 538 → 20.8 | 194 → 47.6 |
| update-large | 5,719 (5,706–5,732) | 648 (638–659) | 0.11 | 12 → 2 | 528 → 22.5 | 26.1 → 12.4 |
| update-nothing | 1,343 (1,339–1,345) | 215 (214–216) | 0.16 | 9 → 1 | 16.1 → 1.2 | 3.6 → 0.2 |
| sync | 4,719 (4,691–4,742) | 1,395 (1,372–1,471) | 0.30 | 30 → 6 | 66.5 → 7.1 | 36.7 → 14.6 |
| merge-small | 1,909 (1,896–1,932) | 489 (480–526) | 0.26 | 12 → 2 | 27.6 → 2.9 | 18.5 → 9.4 |
| conflict-small | 1,918 (1,910–1,937) | 488 (480–496) | 0.25 | 12 → 2 | 27.6 → 2.9 | 22.7 → 9.6 |
| revert-large | 23,622 (21,191–24,671) | 127 (75.1–180) | 0.01 | 0 → 0 | 0.0 → 0.0 | 5,202 → 94.9 |

Memory kept after a checkout: 0.8 MB on 1.9.0, 0.8 MB on the fork.

