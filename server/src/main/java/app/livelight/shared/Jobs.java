package app.livelight.shared;

import static app.livelight.shared.Sql.time;

import java.time.Clock;
import java.time.Duration;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Lets one replica at a time do a background job that every replica schedules.
 *
 * A claim is one conditional UPDATE: the first replica to move the row's next run
 * time forward does the job, and the others find nothing to update. No lock is held
 * while the job runs, so a replica that dies half way blocks nobody; the job simply
 * runs again when its time comes. Every job claimed this way must be safe to repeat.
 * This is all the coordination LiveLight's background work needs; there is no leader.
 */
@Component
public class Jobs {

    private final JdbcClient jdbc;
    private final Clock clock;

    Jobs(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** True if this replica should run the job now. Nobody else will be told yes for `quiet`. */
    public boolean claim(String job, Duration quiet) {
        var now = clock.instant();
        return jdbc.sql("UPDATE jobs SET next_run_at = ? WHERE name = ? AND next_run_at <= ?")
                .param(time(now.plus(quiet))).param(job).param(time(now)).update() == 1;
    }
}
