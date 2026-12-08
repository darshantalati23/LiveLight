package app.livelight.account;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.room.RoomSetup;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Saved event setups. A template is the validated JSON that creates a room, so it can
 * hold nothing about players or results. If `RoomSetup` ever changes shape, raise
 * `config_version` and convert the old ones here when they are read.
 */
@RestController
@RequestMapping("/api/v1/account/templates")
class TemplateController {

    private static final int MAX_TEMPLATES = 50;

    record TemplateRequest(@NotBlank @Size(max = 60) @Pattern(regexp = "\\P{Cntrl}*") String name, @NotNull @Valid RoomSetup config) {
    }

    record Template(UUID id, String name, JsonNode config, long updatedAt) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final JsonMapper json;
    private final Clock clock;
    private final AccountService accounts;

    TemplateController(JdbcClient jdbc, TransactionTemplate transaction, JsonMapper json, Clock clock, AccountService accounts) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.json = json;
        this.clock = clock;
        this.accounts = accounts;
    }

    @GetMapping
    List<Template> list(HttpServletRequest request) {
        return jdbc.sql("SELECT * FROM templates WHERE account_id = ? ORDER BY lower(name), id").param(accounts.require(request).accountId())
                .query((rs, i) -> new Template(rs.getObject("id", UUID.class), rs.getString("name"), json.readTree(rs.getString("config")),
                        instant(rs, "updated_at").toEpochMilli())).list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    void create(@Valid @RequestBody TemplateRequest body, HttpServletRequest request) {
        UUID account = accounts.require(request).accountId();
        transaction.executeWithoutResult(tx -> {
            // Locking the account keeps two requests at once from both taking the last place.
            jdbc.sql("SELECT id FROM accounts WHERE id = ? FOR UPDATE").param(account).query(UUID.class).single();
            if (jdbc.sql("SELECT count(*) FROM templates WHERE account_id = ?").param(account).query(Integer.class).single() >= MAX_TEMPLATES)
                throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "You can keep " + MAX_TEMPLATES + " templates. Delete one first");
            jdbc.sql("INSERT INTO templates (id, account_id, name, config, updated_at) VALUES (?, ?, ?, ?::jsonb, ?)")
                    .param(UUID.randomUUID()).param(account).param(body.name().strip()).param(config(body)).param(time(clock.instant())).update();
        });
    }

    // The account is part of every statement, so someone else's template looks like one that does not exist.

    @PutMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void update(@PathVariable UUID id, @Valid @RequestBody TemplateRequest body, HttpServletRequest request) {
        requireOne(jdbc.sql("UPDATE templates SET name = ?, config = ?::jsonb, updated_at = ? WHERE id = ? AND account_id = ?")
                .param(body.name().strip()).param(config(body)).param(time(clock.instant())).param(id)
                .param(accounts.require(request).accountId()).update());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id, HttpServletRequest request) {
        requireOne(jdbc.sql("DELETE FROM templates WHERE id = ? AND account_id = ?").param(id).param(accounts.require(request).accountId()).update());
    }

    private static void requireOne(int rows) {
        if (rows == 0) throw new Rejection(RejectionCode.NOT_FOUND, "That template no longer exists");
    }

    private String config(TemplateRequest body) {
        return json.writeValueAsString(body.config().withoutPasscode());
    }
}
