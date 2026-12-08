package app.livelight.admin;

import java.time.Clock;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import app.livelight.account.AccountSession;
import app.livelight.live.RoomPublisher;
import app.livelight.room.Change;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomStore;
import app.livelight.room.Timer;
import app.livelight.shared.AuditLog;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** What an administrator can change. Each change and its audit entry are one transaction. */
@Service
class AdminRooms {

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final RoomStore rooms;
    private final RoomEvents events;
    private final RoomPublisher publisher;
    private final PlatformSettings platform;
    private final AuditLog audit;

    AdminRooms(JdbcClient jdbc, TransactionTemplate transaction, Clock clock, RoomStore rooms, RoomEvents events, RoomPublisher publisher,
               PlatformSettings platform, AuditLog audit) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
        this.rooms = rooms;
        this.events = events;
        this.publisher = publisher;
        this.platform = platform;
        this.audit = audit;
    }

    /** Freezes a room exactly as it is, running timer included, or lets it continue from there. */
    void setSuspended(AccountSession admin, String code, boolean suspended, String reason) {
        Room found = rooms.requireByCode(code);
        transaction.executeWithoutResult(tx -> {
            Room room = rooms.lock(found.id());
            if (room.suspended() == suspended) throw new Rejection(RejectionCode.ALREADY_DONE);
            Change change = new Change(room, clock.instant(), null, "Administrator", admin.accountId(), suspended ? "room.suspended" : "room.restored");
            jdbc.sql("UPDATE rooms SET suspended = ? WHERE id = ?").param(suspended).param(room.id()).update();
            Timer timer = room.timer();
            if (timer != null && suspended && !room.paused()) rooms.saveTimer(room.id(), timer.hold(change.now(), true));
            if (timer != null && !suspended && !room.paused() && timer.heldByPause()) rooms.saveTimer(room.id(), timer.run(change.now()));
            events.append(change, RoomEvents.Kind.EVENT, suspended ? "Event suspended by an administrator" : "Event restored by an administrator");
            audit.record(admin.accountId(), admin.name(), change.action(), room.code(), reason);
            publisher.publishAfterCommit(room.id());
        });
    }

    void saveSettings(AccountSession admin, PlatformSettings.Values values) {
        transaction.executeWithoutResult(tx -> {
            PlatformSettings.Values before = platform.get();
            platform.save(values);
            audit.record(admin.accountId(), admin.name(), "settings.changed", null, "From " + describe(before) + " to " + describe(values));
        });
    }

    private static String describe(PlatformSettings.Values values) {
        return values.toString().replace("Values", "");
    }
}
