package app.livelight.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import app.livelight.room.RoomEvents;
import app.livelight.support.Live;
import app.livelight.support.ServerTest;
import tools.jackson.databind.JsonNode;

/**
 * The snapshot reads its counts in fewer statements since the Phase 5 follow-up. Each one must
 * still equal what its own query used to return; those queries are kept here as the reference.
 */
class SnapshotLoaderTest extends ServerTest {

    @Autowired
    SnapshotLoader loader;
    @Autowired
    RoomEvents events;

    @Test
    void foldedReadsGiveWhatTheSeparateQueriesGave() {
        Game game = new Game(Map.of("questions", 20));
        Live asha = game.playing("Asha"), bilal = game.playing("Bilal");
        game.start();
        // Answered, missed, voided, and a practice question that counts for nothing.
        String q1 = game.arm();
        ok(buzz(asha, q1));
        buzz(bilal, q1);
        ok(game.judge(q1, "correct"));
        game.next(q1);
        String q2 = game.arm();
        ok(buzz(bilal, q2));
        ok(game.judge(q2, "incorrect"));
        game.next(q2);
        String q3 = game.arm();
        ok(buzz(asha, q3));
        ok(game.judge(q3, "void"));
        game.next(q3);
        ok(game.host.send("round.arm", null, Map.of("practice", true)));
        String practice = game.host.untilPhase("armed").at("/game/round/id").stringValue();
        ok(buzz(bilal, practice));
        ok(game.judge(practice, "correct"));
        game.next(practice);

        // 22 adjustments, the newest 21 undone: every line on the desk is an undo, so the undo
        // target is found beyond the desk's window.
        String ashaId = asha.first().at("/me/id").stringValue();
        for (int i = 0; i < 22; i++)
            ok(game.host.send("score.adjust", null, Map.of("participantId", ashaId, "delta", 1, "action", "bonus", "note", "a" + i)));
        List<String> adjustments = new ArrayList<>();
        game.hostBrowser.get("/rooms/" + game.code + "/scores?limit=100").body().path("scores")
                .forEach(e -> { if (e.path("action").stringValue().equals("bonus")) adjustments.add(e.path("id").stringValue()); });
        assertThat(adjustments).hasSize(22);
        Live desk = game.hostBrowser.live(game.code, "host");
        desk.first();
        for (String id : adjustments.subList(0, 21)) ok(desk.send("score.undo", null, Map.of("entryId", id)));

        UUID room = jdbc.sql("SELECT id FROM rooms WHERE code = ?").param(game.code).query(UUID.class).single();
        UUID stage = jdbc.sql("SELECT id FROM stages WHERE room_id = ?").param(room).query(UUID.class).single();
        Views.Snapshot s = loader.load(room, SnapshotLoader.Needs.ALL);

        assertThat(s.desk().scoreCount()).isEqualTo(jdbc.sql("SELECT count(*) FROM score_entries WHERE room_id = ?").param(room).query(Long.class).single());
        assertThat(s.desk().judgedQuestions()).isEqualTo(jdbc.sql("""
                SELECT count(DISTINCT (d.stage_id, d.question_number)) FROM rounds d JOIN attempts a ON a.round_id = d.id
                JOIN buzzes b ON b.attempt_id = a.id WHERE d.room_id = ? AND NOT d.practice AND b.result IS NOT NULL""").param(room).query(Integer.class).single());
        Map<Integer, String> outcomes = new TreeMap<>();
        jdbc.sql("""
                SELECT d.question_number, bool_or(b.result IN ('CORRECT', 'PARTIAL')) AS answered, bool_or(a.status = 'RESOLVED') AS resolved
                FROM rounds d JOIN attempts a ON a.round_id = d.id LEFT JOIN buzzes b ON b.attempt_id = a.id
                WHERE d.stage_id = ? AND NOT d.practice GROUP BY d.question_number""").param(stage).query((rs, i) -> {
            if (rs.getBoolean("answered")) outcomes.put(rs.getInt("question_number"), "answered");
            else if (rs.getBoolean("resolved")) outcomes.put(rs.getInt("question_number"), "missed");
            return null;
        }).list();
        assertThat(s.desk().outcomes()).isEqualTo(outcomes).containsEntry(1, "answered").hasSizeGreaterThanOrEqualTo(2);
        Map<UUID, Long> presses = new HashMap<>();
        jdbc.sql("""
                SELECT b.participant_id, count(*) AS n FROM rounds d JOIN attempts a ON a.round_id = d.id JOIN buzzes b ON b.attempt_id = a.id
                WHERE d.room_id = ? AND NOT d.practice GROUP BY b.participant_id""").param(room)
                .query((rs, i) -> presses.put(rs.getObject("participant_id", UUID.class), rs.getLong("n"))).list();
        assertThat(s.buzzCounts()).isEqualTo(presses).hasSize(2);

        // The undo target lies beyond the 20 newest lines: the oldest adjustment, the only one not undone.
        assertThat(s.desk().scores()).allMatch(l -> l.entry().action().equals("undo"));
        assertThat(s.desk().undoable().entry().id().toString()).isEqualTo(adjustments.get(21));
        assertThat(s.desk().undoable().entry().id()).isEqualTo(jdbc.sql("""
                SELECT e.id FROM score_entries e WHERE e.room_id = ? AND e.action <> 'undo'
                AND NOT EXISTS (SELECT 1 FROM score_entries u WHERE u.reverses_id = e.id) ORDER BY e.seq DESC, e.id DESC LIMIT 1""")
                .param(room).query(UUID.class).single());

        // The log and the event behind this version, as their own queries return them.
        List<Long> log = jdbc.sql("SELECT seq FROM (SELECT seq FROM room_events WHERE room_id = ? AND kind <> 'QUIET' ORDER BY seq DESC LIMIT 20) r ORDER BY seq")
                .param(room).query(Long.class).list();
        assertThat(s.desk().log().stream().map(RoomEvents.Event::seq).toList()).isEqualTo(log);
        assertThat(s.cause()).isEqualTo(events.last(room));
        // Players alone are sent no desk, and still their own presses.
        Views.Snapshot forPlayers = loader.load(room, new SnapshotLoader.Needs(false, true));
        assertThat(forPlayers.desk()).isNull();
        assertThat(forPlayers.buzzCounts()).isEqualTo(presses);
        assertThat(forPlayers.cause()).isEqualTo(events.last(room));

        JsonNode hostView = desk.until(v -> v.path("scoreCount").longValue() == s.desk().scoreCount());
        assertThat(hostView.at("/undoable/id").stringValue()).isEqualTo(adjustments.get(21));
    }
}
