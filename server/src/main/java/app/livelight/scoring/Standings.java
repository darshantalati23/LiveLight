package app.livelight.scoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.livelight.participant.Participant;

/** Adds up the score entries. Ties share a rank: 1, 2, 2, 4. */
public final class Standings {

    public record Row(UUID participantId, String name, long score, int rank, boolean tied) {
    }

    private Standings() {
    }

    public static List<Row> of(List<Participant> participants, List<ScoreEntry> entries) {
        Map<UUID, Long> totals = new HashMap<>();
        for (Participant p : participants) if (p.competing()) totals.put(p.id(), 0L);
        for (ScoreEntry e : entries) totals.computeIfPresent(e.participantId(), (id, sum) -> sum + e.delta());
        Map<Long, Integer> holders = new HashMap<>();
        totals.values().forEach(score -> holders.merge(score, 1, Integer::sum));

        List<Participant> ranked = participants.stream().filter(Participant::competing)
                .sorted(Comparator.comparingLong((Participant p) -> -totals.get(p.id()))
                        .thenComparing(Participant::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
        List<Row> rows = new ArrayList<>();
        for (Participant p : ranked) {
            long score = totals.get(p.id());
            boolean sameAsAbove = !rows.isEmpty() && rows.getLast().score() == score;
            rows.add(new Row(p.id(), p.name(), score, sameAsAbove ? rows.getLast().rank() : rows.size() + 1, holders.get(score) > 1));
        }
        return rows;
    }
}
