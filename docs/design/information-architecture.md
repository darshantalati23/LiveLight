# Information architecture

## Roles and what each one gets

| Role | Entry | Job | Navigation | Surface |
|---|---|---|---|---|
| Participant | code, QR or link | Buzz at the right moment | None. One screen and a sheet | Dark, mobile-first |
| Host | create, account, or recovery key | Run the competition | Desk with a side panel; never leaves the page | Light, desktop-first |
| Co-host | invitation link | Do the delegated part | The host desk with unpermitted controls removed | Same as host |
| Projector | `/display/:code` | Show the room | None | Dark, 16:9 |
| Spectator | `/watch/:code` | Follow along | None | Light, mobile |
| Platform administrator | `/admin` | Keep the service healthy and safe | Conventional side navigation and tables | Light with a dark title bar |

A **host** controls one competition. An **administrator** operates the service and has no scoring or round controls at all. The administrator console is not linked from the homepage.

## Map

```
/                         join · create · practise · returning hosts
├─ /join/:code            name, passcode, team
│   └─ /play/:code        buzzer · standings and settings sheet
├─ /create                quick play | advanced
│   └─ /host/:code        lobby → desk → results
│        └─ side panel    Scores · People/Teams · Stages · Screen · Crew
├─ /cohost/:code#invite   accept → desk (filtered)
├─ /display/:code         scenes, driven by the host
├─ /watch/:code           read-only
├─ /workspace             events · templates
│   ├─ /reports/:code
│   └─ /replay/:code
├─ /recover               guest host
├─ /account               sign in · register · password · delete
├─ /privacy               what is kept, and for how long
└─ /admin                 overview · rooms · accounts · settings · limits · audit
```

## The competition state model

Phases are exclusive. `paused`, `practice` and `hostAway` are flags that overlay them.

```
lobby ──start──▶ ready ──open──▶ armed ──accepted buzz──▶ answering
                  ▲               │                           │
                  │            close / time out           judge: correct, partial,
                  │               ▼                           │      incorrect, pass, void
                  └───next──── resolved ◀─────────────────────┘
                                  │  └─reopen (same question, attempt + 1)──▶ armed
                                  └─finish──▶ finished
```

Ranked mode stays in `answering` and promotes the next queued buzz after an incorrect answer or a pass. Correct, partial and void resolve the question: a void closes the queue (LL-006, as `RoundService.judge` does).

## One next action

| State | Primary key | Also offered |
|---|---|---|
| ready | Open buzzer | Start timer, practice, pause |
| armed | Close buzzer | Pause |
| answering | Correct | Incorrect, partial, custom, void, pause |
| resolved | Next question (rebound after a miss: Reopen) | Reopen, undo, end stage or finish on the last question |
| paused | Resume | — |
