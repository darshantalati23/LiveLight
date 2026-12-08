# 13. Co-hosts have permissions, not roles

**Context.** Hosts want help judging, scoring or letting people in, without handing over the room.

**Options.** Fixed roles checked everywhere; a general role framework; a short list of permissions checked in one place.

**Decision.** Nine permissions (`Permission`). `CommandGateway` maps each command to the one it needs. Profiles such as Scorekeeper are only names for a set. Finishing, inviting, recovery and claiming stay with the host.

**Consequences.** One table answers "who may do this?". Permissions are read again inside every command transaction and for every snapshot, so a change works on open connections at once.

**Reconsider when** rooms need rules that depend on more than the command, such as one stage only.
