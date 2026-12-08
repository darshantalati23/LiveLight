package app.livelight.admin;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import app.livelight.shared.Settings;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** Settings an administrator can change while the server runs. Read fresh each time, so a change applies at once. */
@Repository
public class PlatformSettings {

    /**
     * Capacity, room limit and retention apply to rooms created afterwards.
     * `maintenance` refuses new rooms and lets running ones finish.
     */
    public record Values(boolean maintenance, boolean guestRooms, @NotNull @Pattern(regexp = "open|invite|closed") String registration,
                         boolean spectators, @Min(2) @Max(500) int maxCapacity, @Min(1) @Max(100_000) int maxActiveRooms,
                         @Min(1) @Max(365) int guestRetentionDays, @Min(1) @Max(3650) int ownerRetentionDays) {
    }

    private final JdbcClient jdbc;
    private final Settings defaults;

    PlatformSettings(JdbcClient jdbc, Settings defaults) {
        this.jdbc = jdbc;
        this.defaults = defaults;
    }

    public Values get() {
        return jdbc.sql("SELECT *, COALESCE(guest_rooms, ?) AS guests, COALESCE(registration, ?) AS who FROM platform_settings")
                .param(defaults.guestRooms()).param(defaults.registration())
                .query((rs, i) -> new Values(rs.getBoolean("maintenance"), rs.getBoolean("guests"), rs.getString("who"),
                        rs.getBoolean("spectators"), rs.getInt("max_capacity"), rs.getInt("max_active_rooms"),
                        rs.getInt("guest_retention_days"), rs.getInt("owner_retention_days"))).single();
    }

    void save(Values v) {
        jdbc.sql("""
                UPDATE platform_settings SET maintenance = ?, guest_rooms = ?, registration = ?, spectators = ?, max_capacity = ?,
                       max_active_rooms = ?, guest_retention_days = ?, owner_retention_days = ?""")
                .param(v.maintenance()).param(v.guestRooms()).param(v.registration()).param(v.spectators()).param(v.maxCapacity())
                .param(v.maxActiveRooms()).param(v.guestRetentionDays()).param(v.ownerRetentionDays()).update();
    }
}
