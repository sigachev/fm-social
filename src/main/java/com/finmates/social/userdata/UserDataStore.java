package com.finmates.social.userdata;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What this service keeps about one person: a copy for "Download my data" and the erase when their account is deleted.
 * finmates-main asks every service (see its CLAUDE.md "Account deletion"). Canonical copy: finmates-main
 * {@code docs/user-data}; keep the copies identical apart from the package line. The tables are in {@link UserDataTables}.
 */
public abstract class UserDataStore {

    /** {@code username}, {@code email} and {@code keycloakId} may be null; {@code userId} never is. */
    public record Person(Long userId, String username, String email, String keycloakId) {}

    protected static final Logger log = LoggerFactory.getLogger(UserDataStore.class);

    protected final NamedParameterJdbcTemplate db;
    private final TransactionTemplate tx;

    protected UserDataStore(DataSource dataSource) {
        this.db = new NamedParameterJdbcTemplate(dataSource);
        this.tx = new TransactionTemplate(new JdbcTransactionManager(dataSource));
    }

    /** Section name to SELECT. Parameters: {@code :userId :username :email :keycloakId}. Leave out keys and tokens. */
    protected abstract Map<String, String> exports();

    /** Label to DELETE / UPDATE, run in this order in one transaction. Must be safe to run again. */
    protected abstract Map<String, String> erases();

    /** Sections that aren't a plain SELECT (already JSON). */
    protected Map<String, String> moreExports(Person p) {
        return Map.of();
    }

    /**
     * Copies of account facts to change along: label to UPDATE. Parameters: {@code :userId :timeZone :email :active}, null
     * when that fact didn't change.
     */
    protected Map<String, String> follows() {
        return Map.of();
    }

    /** Runs before the rows go, e.g. to delete files. An exception stops the erase, and finmates-main asks again. */
    protected void beforeErase(Person p) {
    }

    /** One JSON object: section name to rows. Built by PostgreSQL, so every column type is readable. */
    public final String export(Person p) {
        Map<String, String> out = new LinkedHashMap<>();
        exports().forEach((name, sql) -> out.put(name, db.queryForObject(
                "SELECT coalesce(json_agg(t), '[]'::json)::text FROM (" + sql + ") t", params(p), String.class)));
        out.putAll(moreExports(p));
        StringBuilder json = new StringBuilder("{");
        out.forEach((name, rows) -> json.append(json.length() > 1 ? "," : "").append('"').append(name).append("\":").append(rows));
        return json.append('}').toString();
    }

    public final Map<String, Integer> erase(Person p) {
        beforeErase(p);
        Map<String, Integer> done = tx.execute(s -> {
            Map<String, Integer> n = new LinkedHashMap<>();
            erases().forEach((name, sql) -> n.put(name, db.update(sql, params(p))));
            return n;
        });
        log.info("event=user_data_erased user={} rows={}", p.userId(), done);
        return done;
    }

    /** {@code active} is false once the account waits to be deleted. */
    public record AccountChange(Long userId, String timeZone, String email, Boolean active) {}

    public final void follow(AccountChange c) {
        var params = new MapSqlParameterSource().addValue("userId", c.userId())
                .addValue("timeZone", c.timeZone(), java.sql.Types.VARCHAR)
                .addValue("email", c.email(), java.sql.Types.VARCHAR)
                .addValue("active", c.active(), java.sql.Types.BOOLEAN);
        follows().values().forEach(sql -> db.update(sql, params));
    }

    protected static MapSqlParameterSource params(Person p) {
        return new MapSqlParameterSource().addValue("userId", p.userId())
                .addValue("username", p.username(), java.sql.Types.VARCHAR)
                .addValue("email", p.email(), java.sql.Types.VARCHAR)
                .addValue("keycloakId", p.keycloakId(), java.sql.Types.VARCHAR);
    }
}
