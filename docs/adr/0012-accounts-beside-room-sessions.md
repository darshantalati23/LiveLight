# 12. Accounts sit beside room sessions

**Context.** Organisers want their events on every device. Players and guest hosts must not need an account.

**Options.** Replace room sessions with accounts; let an account act in rooms directly; let an account issue room sessions.

**Decision.** An account owns rooms (`rooms.owner_id`). Opening an owned room issues an ordinary host session linked to the account session (`sessions.account_session_id`, deleted by cascade). The live code still knows only room sessions.

**Consequences.** Signing out, changing the password or disabling the account ends every room session it issued, in one delete. Ownership is set at creation or by claiming, which needs a live host session as well as the account. It cannot be transferred. In an owned room the account always wins: opening it signs out any host who got in another way.

**Reconsider when** events need several owners or organisations.
