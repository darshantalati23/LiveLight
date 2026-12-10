package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import app.livelight.support.Live;
import app.livelight.support.ServerTest;
import tools.jackson.databind.JsonNode;

/**
 * Phase 5: history stays true after the people in the room change (IND-02, IND-07), and the
 * live desk carries recent history only, with every older entry still one request away.
 */
class HistoryTest extends ServerTest {

    private static Map<String, Object> stage(String name) {
        return Map.of("name", name, "mode", "classic", "teamPolicy", "any", "questions", 10,
                "scoring", Map.of("correct", 10, "incorrect", -5, "partial", 5), "captureMs", 300, "qualifyCount", 0);
    }

    private static List<String> names(JsonNode rows) {
        List<String> names = new ArrayList<>();
        rows.forEach(r -> names.add(r.path("name").stringValue()));
        return names;
    }

    private static Map<String, Long> scores(JsonNode rows) {
        Map<String, Long> scores = new HashMap<>();
        rows.forEach(r -> scores.put(r.path("name").stringValue(), r.path("score").longValue()));
        return scores;
    }

    /** The newest line of the room's history. */
    private long lastSeq(Game game) {
        return jdbc.sql("SELECT max(seq) FROM room_events e JOIN rooms r ON r.id = e.room_id WHERE r.code = ? AND e.kind <> 'QUIET'")
                .param(game.code).query(Long.class).single();
    }

    private static JsonNode moment(Game game, long seq) {
        var r = game.hostBrowser.get("/rooms/" + game.code + "/timeline/" + seq);
        assertThat(r.status()).isEqualTo(200);
        return r.body();
    }

    private static String id(Live live) {
        return live.first().at("/me/id").stringValue();
    }

    // ---- IND-02 ----

    @Test
    void aReplayShowsTeamsAsTheyWereThenNotAsTheyAreNow() {
        Game game = new Game(Map.of("participation", "team", "teamNames", List.of("Blue", "Green")));
        Map<String, String> teams = new HashMap<>();
        game.host.until(s -> s.path("teams").size() == 2).path("teams").forEach(t -> teams.put(t.path("name").stringValue(), t.path("id").stringValue()));
        Live asha = game.playing("Asha"), bilal = game.playing("Bilal"), cara = game.playing("Cara");
        ok(game.host.send("team.assign", null, Map.of("participantIds", List.of(id(asha)), "teamId", teams.get("Blue"))));
        long ashaInBlue = lastSeq(game);
        ok(game.host.send("team.assign", null, Map.of("participantIds", List.of(id(bilal)), "teamId", teams.get("Green"))));
        long bothTeams = lastSeq(game);
        ok(game.host.send("team.assign", null, Map.of("participantIds", List.of(id(asha)), "teamId", teams.get("Green"))));
        long ashaMoved = lastSeq(game);
        ok(game.host.send("team.assign", null, Map.of("participantIds", List.of(id(cara)), "teamId", teams.get("Blue"))));
        long caraInBlue = lastSeq(game);
        ok(game.host.send("participant.status", null, Map.of("ids", List.of(id(cara)), "status", "removed")));
        long caraRemoved = lastSeq(game);
        game.start();
        String q1 = game.arm();
        ok(buzz(bilal, q1));
        ok(game.judge(q1, "correct"));
        long scored = lastSeq(game);
        String entry = game.host.until(s -> s.path("scores").size() == 1).at("/scores/0/id").stringValue();
        ok(game.host.send("score.undo", null, Map.of("entryId", entry)));
        long undone = lastSeq(game);

        // Before the fix every moment used today's teams: Blue at the first moment showed as Green.
        assertThat(names(moment(game, ashaInBlue).path("standings"))).containsExactly("Blue");
        assertThat(names(moment(game, bothTeams).path("standings"))).containsExactlyInAnyOrder("Blue", "Green");
        assertThat(names(moment(game, ashaMoved).path("standings"))).containsExactly("Green");
        assertThat(names(moment(game, caraInBlue).path("standings"))).containsExactlyInAnyOrder("Blue", "Green");
        // A removed member no longer holds a team that never scored.
        assertThat(names(moment(game, caraRemoved).path("standings"))).containsExactly("Green");
        assertThat(scores(moment(game, scored).path("standings"))).isEqualTo(Map.of("Green", 10L));
        // Undone to zero, and still listed.
        assertThat(scores(moment(game, undone).path("standings"))).isEqualTo(Map.of("Green", 0L));
        assertThat(moment(game, ashaInBlue).path("partial").booleanValue()).isFalse();

        // An assignment written before Phase 5 recorded no team. Nothing is invented: today's team stands in, and the moment says so.
        jdbc.sql("UPDATE room_events SET data = data - 'teamId' WHERE room_id = (SELECT id FROM rooms WHERE code = ?) AND data->>'action' = 'team.assign'")
                .param(game.code).update();
        JsonNode legacy = moment(game, ashaInBlue);
        assertThat(legacy.path("partial").booleanValue()).isTrue();
        assertThat(names(legacy.path("standings"))).containsExactly("Green");
    }

    // ---- IND-07 ----

    @Test
    void aCompletedStageKeepsItsRosterWhenPeopleJoinLater() {
        Game game = new Game(Map.of("stages", List.of(stage("Initial"), stage("Semi"), stage("Final"))));
        Live initial = game.playing("Initial"), gone = game.playing("Gone");
        game.playing("Zero");
        game.start();
        String q1 = game.arm();
        ok(buzz(initial, q1));
        ok(game.judge(q1, "correct"));                  // Initial +10
        game.next(q1);
        String q2 = game.arm();
        ok(buzz(gone, q2));
        ok(game.judge(q2, "incorrect"));                // Gone −5, then removed: someone who scored stays in the stage
        ok(game.host.send("participant.status", null, Map.of("ids", List.of(id(gone)), "status", "removed")));
        game.next(q2);
        String first = game.host.first().at("/game/stageId").stringValue();
        ok(game.host.send("stage.complete", null, Map.of("stageId", first)));
        JsonNode completed = game.host.until(s -> s.at("/game/stageStatus").asString("").equals("completed"));
        long completion = lastSeq(game);
        Map<String, Long> table = scores(completed.at("/stageBoards/" + first));
        assertThat(table).isEqualTo(Map.of("Initial", 10L, "Zero", 0L, "Gone", -5L));

        // Joined after the first stage ended: not in it, and cannot qualify from it.
        Live late = game.playing("Late");
        String semi = completed.at("/stages/1/id").stringValue();
        assertThat(game.host.send("stage.advance", null, Map.of("stageId", first, "nextStageId", semi,
                "contestantIds", List.of(id(initial), id(late)))).code()).isEqualTo("INVALID");
        ok(game.host.send("stage.advance", null, Map.of("stageId", first, "nextStageId", semi, "contestantIds", List.of(id(initial)))));
        game.playing("After qualifier");
        JsonNode during = game.host.until(s -> s.path("people").size() == 5);
        assertThat(scores(during.at("/stageBoards/" + first))).isEqualTo(table);

        // A correction to the finished stage still counts; it changes points, not who took part.
        String entry = null;
        for (JsonNode e : during.path("scores")) if (e.path("delta").intValue() == 10) entry = e.path("id").stringValue();
        ok(game.host.send("score.undo", null, Map.of("entryId", entry)));
        JsonNode corrected = game.host.until(s -> scores(s.at("/stageBoards/" + first)).getOrDefault("Initial", -1L) == 0L);
        assertThat(scores(corrected.at("/stageBoards/" + first))).isEqualTo(Map.of("Initial", 0L, "Zero", 0L, "Gone", -5L));

        // The report, its download and a replay agree with the desk.
        JsonNode report = game.hostBrowser.get("/rooms/" + game.code + "/report").body();
        assertThat(scores(report.at("/stages/0/standings"))).isEqualTo(Map.of("Initial", 0L, "Zero", 0L, "Gone", -5L));
        String csv = game.hostBrowser.download("/rooms/" + game.code + "/export/stages.csv");
        assertThat(csv).doesNotContain("Late", "After qualifier").contains("Initial,classic,3,Gone,-5");
        assertThat(scores(moment(game, completion).path("stageStandings"))).isEqualTo(table);
        // Just before, the stage was still being played: its table was the people competing then, without the removed player.
        assertThat(names(moment(game, completion - 1).path("stageStandings"))).containsExactlyInAnyOrder("Initial", "Zero");
    }

    // ---- Bounded live snapshots ----

    @Test
    void theHostDeskStaysTheSameSizeHoweverLongTheEventRuns() {
        Game game = new Game(Map.of("questions", 100));
        var ashaBrowser = game.player("Asha");
        Live asha = ashaBrowser.live(game.code, "participant");
        game.start();
        Map<Integer, Integer> bytes = new HashMap<>();
        Live host = game.host;
        for (int q = 1; q <= 40; q++) {
            // A socket may send 40 commands in ten seconds; a fresh desk every 12 questions stays under it.
            if (q % 12 == 0) {
                host = game.hostBrowser.live(game.code, "host");
                host.first();
                asha = ashaBrowser.live(game.code, "participant");
            }
            ok(host.send("round.arm", null, Map.of("practice", false)));
            String attempt = host.untilPhase("armed").at("/game/round/id").stringValue();
            ok(buzz(asha, attempt));
            ok(host.send("judge", attempt, Map.of("result", "correct")));
            ok(host.send("round.next", attempt, Map.of()));
            int question = q + 1;
            host.until(s -> s.at("/game/round/question").asInt() == question);
            bytes.put(q, host.lastSnapshotBytes());
        }
        // Phase 4, same fixture: 22,590 bytes at 10 questions and 82,430 at 40 (QA DIST-09).
        System.out.println("Host snapshot bytes by questions played: " + bytes);
        assertThat(bytes.get(40)).isLessThan(20_000);
        // Once the recent window is full, ten more questions add only their answered marks.
        assertThat(bytes.get(40) - bytes.get(30)).isLessThan(600);

        JsonNode desk = game.host.until(s -> s.path("scoreCount").longValue() == 40);
        assertThat(desk.path("scores").size()).isEqualTo(20);
        assertThat(desk.path("log").size()).isEqualTo(20);
        assertThat(desk.path("outcomes").size()).isEqualTo(40);
        assertThat(desk.path("judgedQuestions").intValue()).isEqualTo(40);

        // Every entry, newest first, in pages that never repeat or skip one.
        List<JsonNode> all = new ArrayList<>();
        String before = "";
        do {
            JsonNode page = game.hostBrowser.get("/rooms/" + game.code + "/scores?limit=15" + before).body();
            page.path("scores").forEach(all::add);
            before = page.path("next").isNull() ? null : "&before=" + page.path("next").longValue();
        } while (before != null);
        assertThat(all).hasSize(40);
        assertThat(all.stream().map(e -> e.path("seq").longValue()).toList()).doesNotHaveDuplicates()
                .isSortedAccordingTo(Comparator.reverseOrder());

        // The oldest entry is no longer on the desk, and can still be undone.
        String oldest = all.getLast().path("id").stringValue();
        assertThat(desk.path("scores").toString()).doesNotContain(oldest);
        ok(game.host.send("score.undo", null, Map.of("entryId", oldest)));
        game.host.until(s -> s.path("scoreCount").longValue() == 41);
        JsonNode newest = game.hostBrowser.get("/rooms/" + game.code + "/scores?limit=1").body();
        assertThat(newest.at("/scores/0/reverses").stringValue()).isEqualTo(oldest);
        assertThat(newest.path("total").longValue()).isEqualTo(41);
        assertThat(game.score("Asha")).isEqualTo(390);

        // Players see none of it, and a stranger cannot page it.
        assertThat(asha.lastEvent().path("payload").has("scores")).isFalse();
        assertThat(browser().get("/rooms/" + game.code + "/scores").status()).isEqualTo(401);
    }
}
