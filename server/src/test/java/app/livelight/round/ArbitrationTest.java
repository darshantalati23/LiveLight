package app.livelight.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;

import app.livelight.room.RoomStore;
import app.livelight.support.Live;
import app.livelight.support.Live.Ack;
import app.livelight.support.ServerTest;

/** Correctness under contention. Not a benchmark: everything runs on one machine. */
class ArbitrationTest extends ServerTest {

    private static final int PLAYERS = 50;
    private static final int TRIALS = 5;

    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private RoomStore rooms;
    @Autowired
    private RoundStore rounds;

    @Test
    void fiftySocketsPressAtOnceAndExactlyOneWins() throws Exception {
        Game game = new Game();
        List<Live> players = new ArrayList<>();
        for (int i = 0; i < PLAYERS; i++) players.add(game.playing("Player " + i));
        game.start();

        for (int trial = 1; trial <= TRIALS; trial++) {
            String attempt = game.arm();
            List<UUID> ids = players.stream().map(p -> UUID.randomUUID()).toList();
            List<Ack> first = allAtOnce(PLAYERS, i -> players.get(i).send(ids.get(i), "buzz", attempt, Map.of()));

            assertThat(first).filteredOn(Ack::accepted).hasSize(1);
            assertThat(first).filteredOn(a -> !a.accepted()).hasSize(PLAYERS - 1).allMatch(a -> a.code().equals("BEATEN"));
            String winner = winnerOf(attempt);

            // Every phone resends the same press: same answers, same winner.
            List<Ack> retry = allAtOnce(PLAYERS, i -> players.get(i).send(ids.get(i), "buzz", attempt, Map.of()));
            for (int i = 0; i < PLAYERS; i++) {
                assertThat(retry.get(i).duplicate()).isTrue();
                assertThat(retry.get(i).accepted()).isEqualTo(first.get(i).accepted());
            }
            assertThat(winnerOf(attempt)).isEqualTo(winner);
            assertThat(game.count("buzzes")).isEqualTo(trial);

            // Everyone is shown the same person.
            for (Live player : players)
                assertThat(player.until(s -> s.at("/game/round/id").asString("").equals(attempt) && s.at("/game/round/buzz").isObject())
                        .at("/game/round/buzz/participantId").stringValue()).isEqualTo(winner);

            ok(game.judge(attempt, "correct"));
            game.next(attempt);
        }
        assertThat(game.count("score_entries")).isEqualTo(TRIALS);
    }

    /** The room lock is taken away on purpose, to prove the other two defences work alone. */
    @Test
    void withoutTheRoomLockTheDatabaseStillAllowsOneWinner() throws Exception {
        Game game = new Game();
        Live player = game.playing("Asha");
        game.start();
        UUID attempt = UUID.fromString(game.arm());
        UUID room = rooms.requireByCode(game.code).id();
        UUID asha = UUID.fromString(player.first().at("/me/id").stringValue());

        List<Boolean> claims = allAtOnce(PLAYERS, i -> transaction.execute(tx -> rounds.claim(attempt)));
        assertThat(claims).filteredOn(won -> won).hasSize(1);

        rounds.insertBuzz(room, attempt, asha, 1, Instant.now());
        assertThatThrownBy(() -> rounds.insertBuzz(room, attempt, asha, 2, Instant.now())).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void twoJudgementsAtOnceScoreOnce() throws Exception {
        Game game = new Game();
        Live asha = game.playing("Asha");
        game.start();
        String attempt = game.arm();
        ok(buzz(asha, attempt));
        List<Live> desks = List.of(game.host, game.hostBrowser.live(game.code, "host"));
        List<Ack> acks = allAtOnce(2, i -> desks.get(i).send("judge", attempt, Map.of("result", i == 0 ? "correct" : "incorrect")));
        assertThat(acks).filteredOn(Ack::accepted).hasSize(1);
        assertThat(acks).filteredOn(a -> !a.accepted()).allMatch(a -> a.code().equals("ALREADY_DONE"));
        assertThat(game.count("score_entries")).isEqualTo(1);
    }

    @Test
    void fiftyTeamMembersCanOnlyWinOnceInClassicAndQueueOncePerTeamInRanked() throws Exception {
        for (String mode : List.of("classic", "ranked")) {
            Game game = new Game(Map.of("participation", "team", "selfSelectTeams", true,
                    "teamNames", List.of("Alpha", "Beta", "Gamma", "Delta", "Epsilon"),
                    "stages", List.of(Map.of("name", "Race", "mode", mode, "teamPolicy", "any", "questions", 5,
                            "captureMs", 5000, "qualifyCount", 0, "scoring", Map.of("correct", 10, "incorrect", -5, "partial", 5)))));
            var teams = game.host.first().path("teams");
            List<Live> players = new ArrayList<>();
            for (int i = 0; i < PLAYERS; i++) {
                Live player = game.playing("Team player " + i);
                ok(player.send("team.select", null, Map.of("teamId", teams.get(i % teams.size()).path("id").stringValue())));
                players.add(player);
            }
            game.start();
            String attempt = game.arm();
            var results = allAtOnce(PLAYERS, i -> buzz(players.get(i), attempt));
            int expected = mode.equals("ranked") ? teams.size() : 1;
            assertThat(results).filteredOn(Ack::accepted).hasSize(expected);
            assertThat(game.count("buzzes")).isEqualTo(expected);
            assertThat(jdbc.sql("SELECT count(DISTINCT contestant_id) FROM buzzes WHERE attempt_id = ?::uuid")
                    .param(attempt).query(Long.class).single()).isEqualTo(expected);
        }
    }

    @Test
    void aBusyRoomDoesNotHoldUpAnother() {
        Game busy = new Game(), other = new Game();
        Live asha = other.playing("Asha");
        // More players than there are database connections.
        List<Live> crowd = new ArrayList<>();
        for (int i = 0; i < 15; i++) crowd.add(busy.playing("Player " + i));
        transaction.executeWithoutResult(tx -> {
            rooms.lock(rooms.requireByCode(busy.code).id());
            for (Live player : crowd) player.sendAsync(UUID.randomUUID(), "buzz", null, Map.of());
            // `busy` cannot change until this block ends, yet `other` plays a whole round.
            other.start();
            String attempt = other.arm();
            ok(buzz(asha, attempt));
            ok(other.judge(attempt, "correct"));
        });
        assertThat(other.score("Asha")).isEqualTo(10);
        assertThat(busy.count("rounds")).isZero();
    }

    @Test
    void theLastSeatsAreNeverOversold() throws Exception {
        Game game = new Game(Map.of("capacity", 3));
        List<Integer> statuses = allAtOnce(20, i -> browser().join(game.code, "Player " + i).status());
        assertThat(statuses).filteredOn(s -> s == 204).hasSize(3);
        assertThat(statuses).filteredOn(s -> s == 409).hasSize(17);
        assertThat(game.count("participants")).isEqualTo(3);
    }

    private String winnerOf(String attempt) {
        // single() fails unless there is exactly one row.
        return jdbc.sql("SELECT participant_id::text FROM buzzes WHERE attempt_id = ?::uuid").param(attempt).query(String.class).single();
    }

    private interface Action<T> {
        T run(int index) throws Exception;
    }

    /** Lines every thread up at a latch, then lets them all go. */
    private static <T> List<T> allAtOnce(int count, Action<T> action) throws Exception {
        try (var threads = Executors.newFixedThreadPool(count)) {
            CountDownLatch ready = new CountDownLatch(count), go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int index = i;
                Callable<T> task = () -> {
                    ready.countDown();
                    go.await();
                    return action.run(index);
                };
                futures.add(threads.submit(task));
            }
            ready.await();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) results.add(f.get());
            return results;
        }
    }
}
