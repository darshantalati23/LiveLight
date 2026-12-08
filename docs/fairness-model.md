# Fairness model

**The rule:** the first eligible buzz to win arbitration in the database answers.

**What is guaranteed.** Exactly one winner per attempt, however many people press and however often a phone retries. Everyone is told the same name.

**What is not claimed.** That the winner was physically first to press. Between finger and database sit the touch screen, the browser, Wi-Fi, the network, server threads and the queue for the room's row lock. Any of these can reorder presses a few milliseconds apart (more on bad Wi-Fi). PostgreSQL does not promise strict arrival order among waiting transactions.

So:

- Client timestamps are never used. A phone could send any number it liked.
- There is no latency compensation.
- Times on the desk say when the server handled the press. They are not reaction times.

For close calls the host can void the attempt and reopen the question.
