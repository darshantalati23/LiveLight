
#### Classic: one room, everyone presses every question

| Run | Players | Correct | Buzz ack p50 / p95 / p99 ms | Winner p95 | Loser p95 | Propagation p50 / p95 ms | Judge ack p95 | Judgements/s |
|---|---|---|---|---|---|---|---|---|
| p4-1r-a | 10 | yes | 36.6 / 63.1 / 66.6 | 14.3 | 63.3 | 8.4 / 39.7 | 14.8 | 6.1 |
| p4-1r-a | 50 | yes | 138 / 270 / 321 | 18.9 | 272 | 16.0 / 27.1 | 13.8 | 2.6 |
| p4-1r-b | — | no result | | | | | | |
| p5-1r-a | 10 | yes | 37.5 / 62.1 / 72.4 | 18.9 | 62.9 | 10.6 / 12.9 | 45.3 | 5.9 |
| p5-1r-a | 50 | yes | 153 / 274 / 290 | 20.5 | 275 | 20.6 / 35.2 | 15.3 | 2.3 |
| p5-1r-b | — | no result | | | | | | |
| p4-3r | — | no result | | | | | | |
| p5-3r | — | no result | | | | | | |

#### Ranked

| Run | Players | Correct | Buzz ack p50 / p95 / p99 ms | Winner p95 | Loser p95 | Propagation p50 / p95 ms | Judge ack p95 | Judgements/s |
|---|---|---|---|---|---|---|---|---|
| p4-1r-a | — | no result | | | | | | |
| p4-1r-b | — | no result | | | | | | |
| p5-1r-a | — | no result | | | | | | |
| p5-1r-b | — | no result | | | | | | |
| p4-3r | — | no result | | | | | | |
| p5-3r | — | no result | | | | | | |

#### Rebound: the first answer is wrong, the question reopens

| Run | Players | Correct | Buzz ack p50 / p95 / p99 ms | Winner p95 | Loser p95 | Propagation p50 / p95 ms | Judge ack p95 | Judgements/s |
|---|---|---|---|---|---|---|---|---|
| p4-1r-a | — | no result | | | | | | |
| p4-1r-b | — | no result | | | | | | |
| p5-1r-a | — | no result | | | | | | |
| p5-1r-b | — | no result | | | | | | |
| p4-3r | — | no result | | | | | | |
| p5-3r | — | no result | | | | | | |

#### Message size and REST snapshot after N questions

| Run | Questions | Host socket bytes | Public socket bytes | Host REST bytes | REST snapshot p50 / p95 ms | Statements per snapshot | Rows per snapshot | DB ms per snapshot |
|---|---|---|---|---|---|---|---|---|
| p4-1r-a | 0 | 2,949 | 1,183 | 2,697 | 18.5 / 34.6 | 14.3 | 8.5 | 0.6 |
| p4-1r-a | 10 | 22,708 | 1,189 | 22,455 | 17.8 / 31.4 | 13.8 | 58.2 | 0.8 |
| p4-1r-a | 40 | 82,249 | 1,190 | 81,995 | 16.7 / 25.8 | 13.8 | 208 | 1.1 |
| p4-1r-a | 200 | 400,882 | 1,193 | 400,628 | 25.8 / 44.7 | 14.1 | 1,008 | 3.7 |
| p4-1r-b | no result | | | | | | | |
| p5-1r-a | 0 | 2,709 | 1,183 | 2,457 | 18.8 / 27.6 | 15.9 | 10.3 | 0.6 |
| p5-1r-a | 10 | 12,121 | 1,189 | 11,868 | 17.5 / 22.4 | 15.9 | 38.3 | 0.9 |
| p5-1r-a | 40 | 17,311 | 1,190 | 17,057 | 18.9 / 28.8 | 15.9 | 48.3 | 1.2 |
| p5-1r-a | 200 | 20,033 | 1,193 | 19,779 | 16.7 / 26.7 | 15.9 | 48.2 | 1.4 |
| p5-1r-b | no result | | | | | | | |

#### Six independent rooms of ten

| Run | Workload | Correct | Buzz ack p50 / p95 / p99 ms | Propagation p50 / p95 / p99 ms | Judgements/s | Other |
|---|---|---|---|---|---|---|
| p4-1r-a | independent | yes | 169 / 397 / 516 | 31.0 / 89.5 / 183 | 6.6 |  |
| p4-1r-b | independent | yes | 184 / 293 / 333 | 59.6 / 101 / 155 | 7.4 |  |
| p5-1r-a | independent | yes | 191 / 379 / 505 | 75.7 / 106 / 129 | 6.9 |  |
| p5-1r-b | independent | yes | 186 / 374 / 445 | 76.7 / 124 / 185 | 6.9 |  |
| p4-3r | independent | yes | 228 / 618 / 837 | 64.3 / 169 / 304 | 6.3 |  |
| p5-3r | independent | yes | 237 / 529 / 766 | 73.2 / 204 / 285 | 6.2 |  |

#### A 50-player room alone, then while reports and downloads run

| Run | Workload | Correct | Buzz ack p50 / p95 / p99 ms | Propagation p50 / p95 / p99 ms | Judgements/s | Other |
|---|---|---|---|---|---|---|

#### Spectator sockets while each room plays

| Run | Workload | Correct | Buzz ack p50 / p95 / p99 ms | Propagation p50 / p95 / p99 ms | Judgements/s | Other |
|---|---|---|---|---|---|---|

#### Replica loss

| Run | Workload | Correct | Buzz ack p50 / p95 / p99 ms | Propagation p50 / p95 / p99 ms | Judgements/s | Other |
|---|---|---|---|---|---|---|

#### Sustained play, per minute

**p5-sustained**: correct True [], 4315 questions, 4.8 judgements/s overall

| Minute | Buzz ack p50 / p95 / p99 ms | Propagation p50 / p95 ms | Judgements/s | Host message bytes |
|---|---|---|---|---|
| 1 | 171 / 360 / 438 | 25.7 / 88.7 | 4.8 | 29,573 |
| 2 | 163 / 372 / 499 | 29.2 / 90.4 | 4.8 | 30,857 |
| 3 | 137 / 268 / 344 | 23.0 / 54.5 | 4.8 | 32,097 |
| 4 | 126 / 218 / 304 | 23.2 / 44.7 | 4.8 | 33,386 |
| 5 | 131 / 246 / 329 | 27.9 / 57.2 | 4.8 | 34,612 |
| 6 | 133 / 252 / 363 | 29.0 / 58.6 | 4.8 | 35,830 |
| 7 | 171 / 423 / 563 | 39.4 / 92.0 | 4.8 | 37,073 |
| 8 | 172 / 347 / 440 | 39.2 / 95.1 | 4.8 | 38,310 |
| 9 | 138 / 266 / 340 | 33.1 / 75.9 | 4.7 | 39,508 |
| 10 | 146 / 285 / 397 | 37.6 / 78.8 | 4.8 | 40,742 |
| 11 | 147 / 264 / 316 | 41.6 / 92.7 | 4.8 | 41,963 |
| 12 | 158 / 281 / 337 | 47.3 / 99.8 | 4.7 | 43,182 |
| 13 | 163 / 276 / 332 | 49.1 / 104 | 4.8 | 44,395 |
| 14 | 185 / 369 / 480 | 63.6 / 120 | 4.8 | 45,410 |
| 15 | 186 / 356 / 436 | 54.3 / 121 | 4.8 | 47,004 |


#### Containers: peak memory and mean CPU per run

| Run | Server peak memory | Server mean CPU % | PostgreSQL peak memory | PostgreSQL mean CPU % |
|---|---|---|---|---|
| p4-1r-a | 312 MiB | 30 | 102 MiB | 29 |
| p4-1r-b | 303 MiB | 186 | 91 MiB | 75 |
| p4-3r | 262 MiB, 263 MiB, 264 MiB | 88, 101, 85 | 170 MiB | 77 |
| p5-1r-a | 300 MiB | 36 | 107 MiB | 28 |
| p5-1r-b | 301 MiB | 185 | 94 MiB | 83 |
| p5-3r | 276 MiB, 276 MiB, 277 MiB | 95, 92, 73 | 191 MiB | 73 |
| p5-sustained | 358 MiB | 84 | 168 MiB | 102 |

#### Server side, Phase 5 (Micrometer histograms; one workload = difference of the dumps before and after it)

| Run | Workload | Metric | Count | p50 ms | p95 ms | p99 ms | Mean ms |
|---|---|---|---|---|---|---|---|
| p5-1r-a | classic | buzz command | 1,700 | 141 | 405 | 486 | 143 |
| p5-1r-a | classic | judge command | 310 | 12.4 | 62.9 | 74.0 | 17.0 |
| p5-1r-a | classic | room lock wait | 2,639 | 0.7 | 3.8 | 37.4 | 1.5 |
| p5-1r-a | classic | command transaction | 2,639 | 9.6 | 73.5 | 98.4 | 18.8 |
| p5-1r-a | classic | snapshot read | 2,372 | 8.5 | 69.7 | 95.6 | 16.3 |
| p5-1r-a | classic | broadcast | 2,372 | 9.2 | 81.9 | 98.8 | 20.1 |
| p5-1r-a | classic | commit to Redis | 1,370 | 4.2 | 54.5 | 85.7 | 10.7 |
| p5-1r-b | independent | buzz command | 900 | 176 | 443 | 492 | 180 |
| p5-1r-b | independent | judge command | 90 | 30.7 | 95.5 | 127 | 42.1 |
| p5-1r-b | independent | room lock wait | 1,176 | 1.2 | 6.4 | 47.0 | 2.8 |
| p5-1r-b | independent | command transaction | 1,176 | 19.0 | 90.4 | 133 | 32.7 |
| p5-1r-b | independent | snapshot read | 731 | 25.5 | 92.8 | 136 | 36.7 |
| p5-1r-b | independent | broadcast | 731 | 33.4 | 99.7 | 148 | 45.4 |
| p5-1r-b | independent | commit to Redis | 426 | 16.8 | 90.2 | 98.8 | 29.8 |
| p5-3r | independent | buzz command | 900 | 228 | 531 | 906 | 245 |
| p5-3r | independent | judge command | 90 | 52.6 | 108 | 205 | 58.1 |
| p5-3r | independent | room lock wait | 1,176 | 39.4 | 153 | 276 | 51.5 |
| p5-3r | independent | command transaction | 1,176 | 84.5 | 229 | 428 | 97.2 |
| p5-3r | independent | snapshot read | 1,494 | 42.1 | 139 | 338 | 52.7 |
| p5-3r | independent | broadcast | 1,494 | 51.6 | 150 | 366 | 62.8 |
| p5-3r | independent | commit to Redis | 426 | 16.0 | 48.5 | 89.5 | 19.9 |
| p5-sustained | sustained | buzz command | 107,875 | 149 | 402 | 485 | 155 |
| p5-sustained | sustained | judge command | 4,315 | 15.9 | 33.6 | 59.9 | 16.7 |
| p5-sustained | sustained | room lock wait | 120,824 | 0.6 | 2.0 | 8.1 | 1.0 |
| p5-sustained | sustained | command transaction | 120,824 | 8.6 | 32.7 | 61.0 | 11.2 |
| p5-sustained | sustained | snapshot read | 27,590 | 21.9 | 62.5 | 87.1 | 25.4 |
| p5-sustained | sustained | broadcast | 27,590 | 26.6 | 67.8 | 93.0 | 29.5 |
| p5-sustained | sustained | commit to Redis | 17,364 | 8.6 | 30.5 | 56.1 | 11.3 |
