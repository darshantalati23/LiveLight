# Manual acceptance testing

**Nothing here has been done yet.** Automated tests never fill in this page. Only a person with real devices does.

Start at the hosted address, or at `http://<your computer>:8000` after `docker compose up --build --wait`. Tests marked **hosted** need the HTTPS site. Use made-up names.

Build: ________ Address: ________ Date: ________ Tester: ________

To play several people on one computer, use a different browser or a private window for each. One browser is one player.

## Core walkthrough, 30 to 45 minutes

**You need:** a laptop for the host, a second browser for the co-host, a projector or second screen, and four phones. Put two phones on Wi-Fi and two on mobile data. On a local build, all four use Wi-Fi.

Two teams of two: **Asha** and **Ben** are Red, **Chen** and **Dia** are Blue.

| ID | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|
| C01 | Host: create an account and sign in | Your name is at the top. Your events is empty | | ☐ |
| C02 | Create an advanced team event. Stage 1 is Classic with 2 questions, stage 2 is Ranked with 2 | The lobby opens and says it is saved to your account | | ☐ |
| C03 | Open the big screen on the projector | Code and QR are readable from the back of the room | | ☐ |
| C04 | All four phones scan the QR and join | Each name appears on the desk within a second or two | | ☐ |
| C05 | Put the players in their teams | Phones and projector agree | | ☐ |
| C06 | Crew: invite a Scorekeeper. Open the link in the second browser | The co-host sees the desk, without **Open buzzer** or **Finish** | | ☐ |
| C07 | Start a practice question. Everyone presses | One winner. No points | | ☐ |
| C08 | Start. Open question 1. All four press together | One winner, the same on every screen | | ☐ |
| C09 | Host and co-host press **Correct** at the same moment | Points are given once. One of them is told it was already judged | | ☐ |
| C10 | Question 2: Red answers wrong. Reopen. Both Red phones press, then Blue | Red is locked out. Blue gets the answer | | ☐ |
| C11 | Finish stage 1 and move both teams to stage 2 | All screens show the new stage. Scores carry over | | ☐ |
| C12 | Ranked question: one phone from each team presses. Judge first wrong, second correct | The queue keeps its order. Blue or Red gets the second chance | | ☐ |
| C13 | During the last question, turn one phone's connection off for 10 seconds, then on | It says it is offline, then returns with the right state | | ☐ |
| C14 | Reload the host page while an answer is waiting | Same question, same answer waiting | | ☐ |
| C15 | Co-host: undo one score and add it again | Both desks and the projector agree. History names the co-host | | ☐ |
| C16 | Host: remove the co-host | Their desk closes at once | | ☐ |
| C17 | Finish the event | Phones and projector show the result | | ☐ |
| C18 | Open the report. Add up one team's points by hand | The same total as the projector | | ☐ |
| C19 | Replay: step to the undo from C15 | The score is right before and after it. Nothing in the event changes | | ☐ |
| C20 | Download the standings CSV and open it in a spreadsheet | Names and numbers in the right columns | | ☐ |
| C21 | Use the event again from Your events | Same stages and teams. No players, no scores, a new code | | ☐ |

If C08, C09, C14 or C18 fails, stop and report it. Those are the promises everything else rests on.

## Extended tests

Do them in any order.

### 1. Homepage and first visit

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X01 | Never visited | 1 phone | Open the address | Joining and creating are both obvious without scrolling far | | ☐ |
| X02 | None | 1 phone | Press Practice and try the buzzer | It works without a room | | ☐ |

### 2. Guest hosting

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X03 | Signed out, guest rooms on | Host | Create an event | It opens with a recovery key and no account | | ☐ |
| X04 | X03, lobby open | Host | Sign in, then save the event to the account | It appears in Your events. Saving again is not offered | | ☐ |
| X05 | Guest rooms off in the console | Signed-out host | Try to create an event | A clear message that an account is needed | | ☐ |

### 3. Accounts

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X06 | Invitations only | Admin, new organiser | Make an invitation. Open it, register, then open it again | Works once. The second try is refused | | ☐ |
| X07 | An account | Organiser | Sign in with a wrong password, then an unknown email | The same message both times | | ☐ |
| X08 | An account you can lose | Organiser | Delete the account | Signed out. Its events are gone | | ☐ |

### 4. Account and session recovery

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X09 | Signed in on two browsers, both at one desk | Organiser | Change the password in the first | The second is signed out and its desk closes | | ☐ |
| X10 | Forgotten password | Admin, organiser | Admin makes a reset link. Organiser uses it twice | Works once. The old password stops working | | ☐ |
| X11 | A guest event and its key | 2 host browsers | Recover in browser two, then act in browser one | Browser two is the host. Browser one is out | | ☐ |

### 5. Workspace

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X12 | Lobby, live and finished events | Organiser | Search, filter, open each | The right action for each | | ☐ |
| X13 | A live event | Organiser, new device | Sign in and open it | The desk continues where it was | | ☐ |
| X14 | A finished event | Organiser | Delete it | Asks first, then it is gone. Its report no longer opens | | ☐ |

### 6. Templates and reuse

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X15 | A three-stage event with a passcode | Organiser | Save as template, create from it | Stages, scoring and team names match. The passcode is empty | | ☐ |
| X16 | X15 | Organiser | Change the new event's stages | The template and the first event stay the same | | ☐ |
| X16a | An advanced team event with teams `Blue, Red`, `Élan d’Or` and an emoji | Organiser | Use it again | Every team name is the same, each in its own field (IND-05) | | ☐ |
| X16b | Create page, a passcode typed, event not created | Organiser | Reload the page | Your choices are back. The passcode field is empty (IND-08) | | ☐ |

### 7. Joining

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X17 | Passcode and approval on | Host, phone | Wrong passcode, right passcode, then wait for approval | Refused, then waiting, then in | | ☐ |
| X18 | Lobby open | 2 phones | Join with the same name | The second is asked for another name | | ☐ |
| X19 | Entries locked | New phone | Try to join | Told that joining is closed | | ☐ |

### 8. Classic

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X20 | 3 players | Host, 3 phones | Press before opening, then after | Early presses do nothing | | ☐ |
| X21 | 20 s question timer, 10 s answer timer | Host, 2 phones | Pause and resume, then let each run out | Pausing keeps the time left. Running out closes the buzzer or waits for the host, as shown | | ☐ |

### 9. Ranked

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X22 | 5 s window | Host, 4 phones | Three press. Judge wrong, pass, correct | The queue keeps its order. Each phone shows its own place | | ☐ |
| X22a | 5 s window, three in the queue | Host | Judge the first Void | The question ends; nobody else is asked (LL-006) | | ☐ |
| X23 | Window open | Host | Close the host browser, wait, return | The queue closed on time without the host | | ☐ |

### 10. Rebound

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X24 | 3 players | Host, 3 phones | First misses, reopen, second misses, reopen | Each who missed stays out of this question and returns for the next | | ☐ |

### 11. Teams

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X25 | Players pick their team | 4 phones | Choose, then change before the start. Try after the start | Allowed before, locked after | | ☐ |

### 12. Who may press

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X26 | Captain-only stage | Host, 2 teammates | Both press. Change captain. Both press on the next question | Only the captain counts. The other phone says why | | ☐ |
| X27 | Selected-player stage | Host, 2 teammates | Choose a different player for each question | Only the chosen phone can press | | ☐ |

### 13. Stages

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X28 | 4 players, top 2 advance, tie for second | Host, 4 phones | End the stage | Everyone tied at the cut is suggested. You choose | | ☐ |
| X29 | X28 | Knocked-out phone | Reload during the next stage | Still locked, with the reason | | ☐ |
| X29a | X28, the first stage completed | New phone, host | Join now. Open Stages, the report and replay | The newcomer is in none of the first stage's tables and cannot be chosen to advance (IND-07) | | ☐ |

### 14. Co-host invitations and permissions

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X30 | A room | Host, 2 browsers | Invite once, open the link in both | Only the first gets in | | ☐ |
| X31 | Assistant, scores hidden | Host, co-host | Look for scores and judging | Not shown. Players, teams and big screen work | | ☐ |
| X32 | Co-host connected | Host, co-host | Change their permissions | Their desk changes without a reload | | ☐ |

### 15. Several organisers at once

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X33 | Quizmaster and Scorekeeper | 3 desks | One judges Correct as another judges Incorrect | One result counts. The other person is told | | ☐ |
| X34 | One score in history | 2 desks | Both undo it together | Undone once | | ☐ |

### 16. Scores and corrections

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X35 | Two stages played | Host | Partial, custom points, bonus, penalty, then undo an early one | Stage and overall totals match the history added by hand | | ☐ |
| X36 | Finished event | Host | Correct a score | Report and projector both change | | ☐ |
| X36a | More than 50 scores in history | Host | Open Score history, Show older entries, undo an old one | Older entries load; the undone one is marked and every total changes | | ☐ |

### 17. Reports

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X37 | You noted every answer on paper | Organiser | Compare with the report | Counts per person, team and stage match. Practice is not counted | | ☐ |
| X38 | The report's address | Player, other account | Open it | Refused | | ☐ |

### 18. Replay

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X39 | An event with a removed player | Organiser | Step past the removal, drag, play, hold | The player is in the standings before it and not after | | ☐ |
| X39a | A team event where a player changed team before the start | Organiser | Step to before the change | The player is shown in their first team (IND-02) | | ☐ |

### 19. Downloads

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X40 | A player called `=1+1`, another with an accent or Hindi letters | Organiser | Open every CSV in Excel or Sheets | Both names are plain text. Nothing is calculated | | ☐ |

### 20. Administration

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X41 | Signed in as administrator | Admin | Open `/admin`. Come back after an hour | The password is asked each time | | ☐ |
| X42 | Live room, timer running | Admin, host, phone | Suspend, wait, restore | All screens freeze and say so. The timer continues from where it was | | ☐ |
| X43 | Ordinary account | Organiser | Open `/admin` | Refused | | ☐ |
| X44 | X42 done | Admin | Open the audit page | Both actions are there, with your name | | ☐ |

### 21. Network interruptions

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X45 | Buzzer open | Phone | Go offline, press, come back | The press is not sent later | | ☐ |
| X46 | Answer waiting | Host | Restart the server: `docker compose restart server` | All screens return by themselves. Nothing lost | | ☐ |

### 22. Refresh and back

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X47 | Mid-question | Every screen | Reload, then go back and forward | Same person, same state | | ☐ |

### 23. Several physical phones

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X48 | 8 or more phones, one Wi-Fi | Host, players | Ten questions, all pressing together | One winner each time. Nobody is told "too many tries" | | ☐ |

### 24. Different networks (hosted)

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X49 | Phones on Wi-Fi and two mobile networks | Players | Play, then switch one phone from Wi-Fi to mobile data mid-question | It reconnects as the same player | | ☐ |

The winner is whoever the server hears first, so a slower network is a real disadvantage. See [fairness](fairness-model.md).

### 25. iPhone Safari and Android Chrome

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X50 | Lobby open | Both phones | Scan, join, rotate, lock the screen for a minute, return | Everything fits. The buzzer comes back | | ☐ |
| X51 | An account | Both phones | Open Your events, a report and a desk | Usable without sideways scrolling | | ☐ |

### 26. Projector

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X52 | Event with scores | Projector | Show each scene. Hide and show scores | Readable from the back row. Hidden means hidden | | ☐ |

### 27. Accessibility

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X53 | Any event | Host, no mouse | Create, run and judge by keyboard | Focus is always visible. Shortcuts stay quiet while typing | | ☐ |
| X54 | VoiceOver, TalkBack or NVDA | Player | Join and play one question | Open, locked and "you're first" are spoken | | ☐ |
| X55 | Text size 200% | Every page | Look around | Nothing is cut off | | ☐ |

### 28. Hosted security (hosted)

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X56 | Deployed | Any computer | Run `sh deploy/check.sh https://<site>` | Every line says ok | | ☐ |
| X57 | Deployed | Browser | Open `http://<site>` | Moves to HTTPS with no warning | | ☐ |
| X58 | Deployed | Any computer | Try `http://<address>:8000`, `:8080` and `:5432` | None answers | | ☐ |
| X59 | Administrator exists | Anyone | Use the setup code again | Refused | | ☐ |
| X60 | A backup file | Admin | Restore it on staging | Events return. The site is healthy | | ☐ |

### 29. Several replicas (local, optional)

Start three replicas as in [deployment](deployment.md#one-replica-or-three), in a practice project.

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X61 | Three replicas, event live | Admin | Open the console overview | Three replicas listed, each with its count | | ☐ |
| X62 | Several phones joined | Host, phones | `docker kill` one server container | Some screens reconnect within seconds, as the same people. The event carries on | | ☐ |
| X63 | Event live | Everyone | `docker pause` the Redis container, play a question, unpause | "Updates may lag" while paused; play continues; the note clears | | ☐ |

### 30. Monitoring (local, optional)

Start with `--profile monitoring` as in [observability](observability.md#starting-it).

| ID | Before | Who | Do | Expect | Actual | Pass / fail |
|---|---|---|---|---|---|---|
| X64 | Monitoring on, three replicas | You | Open http://127.0.0.1:3000 | The Overview opens without signing in and shows three replicas. You cannot edit or save a dashboard | | ☐ |
| X65 | X64 | You | Open http://localhost:8000/actuator/prometheus | The app's page, not metrics | | ☐ |
| X66 | X64, an event live | You | `docker kill` one server, wait a minute, start it again | "Replica missing" fires in Prometheus' Alerts, then clears | | ☐ |
| X67 | X64, an event live | You | `docker pause` Redis for 40 s while playing, unpause | "Redis degraded" and "Outbox behind" fire, then clear within seconds | | ☐ |

## Reporting a problem

Write down the test ID, room code, time, device and browser, what you saw, and a screenshot. Leave out recovery keys, invitation links and passwords.
