package app.livelight.scoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import app.livelight.participant.Participant;
import app.livelight.participant.TeamService;
import app.livelight.room.Stage;

/** Adds up the score entries. Ties share a rank: 1, 2, 2, 4. */
public final class Standings {

    public record Row(UUID participantId, String name, long score, int rank, boolean tied) {
    }

    public record Contestant(UUID id, String name) {}

    private Standings() {
    }

    public static List<Row> of(List<Participant> participants, List<ScoreEntry> entries) {
        return rank(participants.stream().filter(Participant::competing).map(p -> new Contestant(p.id(), p.name())).toList(), entries);
    }

    public static List<Row> rank(List<Contestant> contestants, List<ScoreEntry> entries) {
        Map<UUID, Long> totals = new HashMap<>();
        for (ScoreEntry e : entries) totals.merge(e.contestantId(), (long) e.delta(), Long::sum);
        return rankTotals(contestants, totals);
    }

    /**
     * Ranks contestants by totals already added up, usually by PostgreSQL (ScoreService.totals).
     * A contestant with no total has 0. Totals of anyone not listed are ignored.
     */
    public static List<Row> rankTotals(List<Contestant> contestants, Map<UUID, Long> totals) {
        Map<UUID, Long> score = new HashMap<>();
        for (Contestant c : contestants) score.put(c.id(), totals.getOrDefault(c.id(), 0L));
        Map<Long, Integer> holders = new HashMap<>();
        score.values().forEach(s -> holders.merge(s, 1, Integer::sum));

        List<Contestant> ranked = contestants.stream()
                .sorted(Comparator.comparingLong((Contestant p) -> score.get(p.id())).reversed()
                        .thenComparing(Contestant::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Contestant::id))
                .toList();
        List<Row> rows = new ArrayList<>();
        for (Contestant p : ranked) {
            long s = score.get(p.id());
            boolean sameAsAbove = !rows.isEmpty() && rows.getLast().score() == s;
            rows.add(new Row(p.id(), p.name(), s, sameAsAbove ? rows.getLast().rank() : rows.size() + 1, holders.get(s) > 1));
        }
        return rows;
    }

    /**
     * Who belongs in a table of standings, worked out from the people in the room: used for the
     * whole event, for a stage still being played, and once when a stage completes, to freeze
     * its roster (StageService). One definition, so a frozen roster is exactly what the live
     * table showed at that moment.
     *
     * @param stage     null for the whole event
     * @param scored    contestants with any entry in the scope (an entry undone to 0 still counts)
     * @param qualified the stage's qualifiers; ignored for the first stage and the whole event
     */
    public static List<Contestant> contestants(boolean teamPlay, Stage stage, List<Participant> participants,
                                               List<TeamService.Team> teams, Set<UUID> scored, Set<UUID> qualified) {
        List<Contestant> contestants;
        if (teamPlay) {
            Set<UUID> occupied = participants.stream().filter(Participant::competing).map(Participant::teamId)
                    .filter(Objects::nonNull).collect(Collectors.toSet());
            contestants = teams.stream().filter(t -> occupied.contains(t.id()) || scored.contains(t.id()))
                    .map(t -> new Contestant(t.id(), t.name())).toList();
        } else {
            // Someone removed after scoring in a stage that has ended still appears in it.
            contestants = participants.stream().filter(p -> p.competing()
                            || (stage != null && stage.status() == Stage.Status.COMPLETED && scored.contains(p.id())))
                    .map(p -> new Contestant(p.id(), p.name())).toList();
        }
        if (stage != null && stage.ordinal() > 1) contestants = contestants.stream().filter(c -> qualified.contains(c.id())).toList();
        return contestants;
    }
}
