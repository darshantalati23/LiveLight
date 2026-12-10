# Fairness model

The first eligible buzz to win arbitration answers in Classic and Rebound. Ranked gives each contestant one queue position in acceptance order under the room lock.

Classic and Rebound accept at most one winner per attempt. In Ranked, the first accepted buzz starts the configured 100–5,000 ms capture window. Acceptance ends at the server deadline, exclusive. The server checks it before each command and in the timer sweep. Qualified teams get one position each, regardless of which member presses.

**What is not claimed.** That the winner was physically first to press. Between finger and database sit the touch screen, the browser, Wi-Fi, the network, server threads and the queue for the room's row lock. Any of these can reorder presses a few milliseconds apart (more on bad Wi-Fi). PostgreSQL does not promise strict arrival order among waiting transactions.

So:

- Client timestamps are never used. A phone could send any number it liked.
- There is no latency compensation.
- Times on the desk say when the server handled the press. They are not reaction times.

In Classic and Rebound a void attempt can be reopened. Rebound keeps exclusions from earlier incorrect answers and passes. Ranked keeps the captured order even after reconnect: an incorrect answer or a pass moves to the next in the queue, and a correct, partial or void answer ends the question. Each Ranked judgement names the answer it judges, so a late click cannot judge the next person in the queue. (Until Phase 5 the design notes and the demonstration said a void also moved on; the server never did, LL-006.)

**Qualification.** A completed stage's contestants are frozen when it completes ([ADR 33](adr/0033-frozen-stage-rosters.md)), so only someone who took part can be advanced, and nobody who joined later appears in a finished table.

**Phase 5 changed nothing in arbitration.** The room lock, the deadline check with the database's clock, the eligibility rules and the constraints are as before. Performance work touched what is read after a commit, not how a winner is decided.

## With several replicas

The rule does not change: the first eligible press to win the room's row lock in PostgreSQL is accepted, whichever replica carried it. Presses that reach different replicas travel different paths: another nginx connection, another JVM, another place in a queue for a database connection. So neither the physical order of presses nor the order in which they reached the building is promised. Each replica also queues one room's commands in memory before they take a connection; that orders presses within a replica, not across replicas.

Deadlines are the database's time on every replica ([ADR 28](adr/0028-database-time-and-background-jobs.md)), so a replica whose own clock is wrong neither cuts a question short nor lets a late press in. `ClusterTest` checks this with clocks four seconds fast and four seconds slow.
