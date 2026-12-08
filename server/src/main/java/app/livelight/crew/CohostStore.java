package app.livelight.crew;

import static app.livelight.shared.Sql.instant;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import app.livelight.session.Permission;

/** Reads co-hosts for snapshots. Changing them is in `Cohosts`. */
@Repository
public class CohostStore {

    /** One co-host as the host sees them. `inviteExpiresAt` is null once the link has been used. */
    public record Cohost(UUID id, String name, String role, List<String> permissions, boolean accepted, Long inviteExpiresAt) {
        public boolean may(Permission permission) {
            return permissions.contains(permission.key());
        }
    }

    private final JdbcClient jdbc;

    CohostStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Everyone with access or an open invitation. */
    public List<Cohost> all(UUID roomId) {
        return jdbc.sql("SELECT * FROM cohosts WHERE room_id = ? AND revoked_at IS NULL ORDER BY created_at, id").param(roomId)
                .query((rs, i) -> new Cohost(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("role"),
                        List.of((String[]) rs.getArray("permissions").getArray()), rs.getObject("accepted_at") != null,
                        rs.getString("invite_hash") == null ? null : instant(rs, "invite_expires_at").toEpochMilli())).list();
    }
}
