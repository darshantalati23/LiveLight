package app.livelight.scoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import app.livelight.participant.Participant;
import app.livelight.participant.Participant.Status;

class StandingsTest {

    @Test
    void tiedPlayersShareARankAndTheNextRankIsSkipped() {
        Participant a = player("Asha", Status.ACTIVE), b = player("Bilal", Status.SUSPENDED), c = player("Chen", Status.ACTIVE),
                d = player("Dev", Status.ACTIVE), gone = player("Gone", Status.REMOVED);
        var rows = Standings.of(List.of(d, c, b, a, gone),
                List.of(entry(a, 20), entry(b, 10), entry(c, 15), entry(c, -5), entry(d, -5), entry(gone, 99)));
        assertThat(rows).extracting(Standings.Row::name, Standings.Row::score, Standings.Row::rank, Standings.Row::tied)
                .containsExactly(tuple("Asha", 20L, 1, false), tuple("Bilal", 10L, 2, true), tuple("Chen", 10L, 2, true), tuple("Dev", -5L, 4, false));
    }

    private static Participant player(String name, Status status) {
        return new Participant(UUID.randomUUID(), name, status, false, 0);
    }

    private static ScoreEntry entry(Participant p, int delta) {
        return new ScoreEntry(UUID.randomUUID(), 1, p.id(), 1, "bonus", delta, "", null, Instant.EPOCH);
    }
}
