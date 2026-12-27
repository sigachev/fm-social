package com.finmates.social.userdata;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/** The real schema: nothing about user 7 is left after the erase, and user 8 keeps everything. */
class UserDataTest {

    /** Columns that point at a person. A table with one of these must be in {@link UserDataTables#erases()}. */
    static final Set<String> PERSON = Set.of("user_id", "author_id", "follower_id", "blocker_id", "actor_id", "reporter_id");
    /** Reviewed and left alone, with the reason. */
    static final Map<String, String> KEPT = Map.of();

    static final UserDataStore.Person SEVEN = new UserDataStore.Person(7L, "seven", "seven@example.com", "kc-7");

    static final com.finmates.social.upload.S3Service files = org.mockito.Mockito.mock(com.finmates.social.upload.S3Service.class);
    static EmbeddedPostgres pg;
    static JdbcTemplate sql;
    static UserDataTables data;

    @BeforeAll
    static void start() throws Exception {
        pg = EmbeddedPostgres.start();
        Flyway.configure().dataSource(pg.getPostgresDatabase()).load().migrate();
        sql = new JdbcTemplate(pg.getPostgresDatabase());
        data = new UserDataTables(pg.getPostgresDatabase(), files);
    }

    @AfterAll
    static void stop() throws Exception {
        pg.close();
    }

    @Test
    void everyTableWithSomeonesDataIsErased() {
        String all = String.join("\n", data.erases().values()).toLowerCase();
        Set<String> missing = new TreeSet<>();
        sql.query("""
                SELECT c.table_name, c.column_name FROM information_schema.columns c JOIN information_schema.tables t USING (table_schema, table_name)
                WHERE c.table_schema = 'public' AND t.table_type = 'BASE TABLE'""", rs -> {
            String table = rs.getString(1);
            if (PERSON.contains(rs.getString(2)) && !KEPT.containsKey(table)
                    && !java.util.regex.Pattern.compile("\\b" + table + "\\b").matcher(all).find()) missing.add(table);
        });
        assertThat(missing).as("tables with user data that account deletion forgets").isEmpty();
    }

    @Test
    void theCopyHasTheirDataAndTheEraseLeavesNothing() {
        for (int u : new int[]{7, 8}) {
            row("profiles", "user_id", u, "username", "name" + u, "avatar_key", "avatars/" + u + ".png");
            row("notifications", "user_id", u, "title", "hello" + u);
            row("notification_prefs", "user_id", u);
            row("notification_settings", "user_id", u);
            row("push_subscriptions", "user_id", u, "endpoint", "e" + u, "auth", "pushkey" + u);
            row("ai_agent_permissions", "user_id", u);
            row("reports", "reporter_id", u, "target_type", "POST", "details", "why" + u);
        }
        row("posts", "id", 70, "author_id", 7, "content", "my post", "media_keys", "[\"posts/70.png\"]", "comment_count", 1);
        row("posts", "id", 80, "author_id", 8, "content", "their post", "comment_count", 3, "reaction_count", 2);
        row("comments", "id", 1, "author_id", 8, "target_type", "POST", "target_id", 70);
        row("comments", "id", 2, "author_id", 7, "target_type", "POST", "target_id", 80, "content", "answered");
        row("comments", "id", 3, "author_id", 7, "target_type", "POST", "target_id", 80, "parent_id", 2, "content", "answered below");
        row("comments", "id", 4, "author_id", 8, "target_type", "POST", "target_id", 80, "parent_id", 3, "content", "their reply");
        row("comments", "id", 5, "author_id", 7, "target_type", "ASSET", "target_symbol", "BTC", "content", "alone");
        row("comment_edits", "comment_id", 2, "previous_content", "first version");
        row("reactions", "user_id", 7, "target_type", "POST", "target_id", 80, "reaction_type", "FIRE");
        row("reactions", "user_id", 8, "target_type", "POST", "target_id", 80, "reaction_type", "FIRE");
        row("reactions", "user_id", 8, "target_type", "POST", "target_id", 70, "reaction_type", "FIRE");
        row("notifications", "user_id", 8, "actor_id", 7, "title", "seven liked it");
        row("follows", "follower_id", 7, "followed_id", 8);
        row("follows", "follower_id", 9, "followed_id", 7);
        row("follows", "follower_id", 9, "followed_id", 8);
        row("blocks", "blocker_id", 9, "blocked_id", 7);
        String copy = data.export(SEVEN);
        assertThat(copy).startsWith("{").endsWith("}").contains("my post", "name7", "hello7", "alone").doesNotContain("their post", "hello8", "pushkey7");

        data.erase(SEVEN);
        data.erase(SEVEN); // finmates-main may ask twice

        org.mockito.Mockito.verify(files).deleteOrThrow("posts/70.png");
        org.mockito.Mockito.verify(files).deleteOrThrow("avatars/7.png");
        org.mockito.Mockito.verifyNoMoreInteractions(files);
        for (String t : List.of("profiles", "notifications", "notification_prefs", "notification_settings", "push_subscriptions", "ai_agent_permissions", "reactions")) {
            assertThat(count(t, "user_id = 7")).as(t).isZero();
            assertThat(count(t, "user_id = 8")).as(t).isEqualTo(1);
        }
        assertThat(count("notifications", "actor_id = 7")).isZero();
        assertThat(count("posts", "author_id = 7")).isZero();
        assertThat(count("posts", "id = 80 AND comment_count = 1 AND reaction_count = 1")).as("their post, with the counts put right").isEqualTo(1);
        assertThat(count("comments", "author_id = 7 OR content LIKE 'answered%'")).isZero();
        assertThat(count("comments", "id = 4")).as("their reply survives").isEqualTo(1);
        assertThat(count("comments", "id IN (1, 5)")).isZero();
        assertThat(count("comment_edits", "true")).isZero();
        assertThat(count("follows", "true")).isEqualTo(1);
        assertThat(count("blocks", "true")).isZero();
        assertThat(count("reports", "reporter_id = 0 AND details IS NULL")).isEqualTo(1);
    }

    /** Inserts a row, filling the required columns the test doesn't care about. */
    static void row(String table, Object... values) {
        List<String> cols = new ArrayList<>();
        List<Object> vals = new ArrayList<>();
        for (int i = 0; i < values.length; i += 2) {
            cols.add((String) values[i]);
            vals.add(values[i + 1]);
        }
        List<String> marks = new ArrayList<>();
        Map<String, String> types = new java.util.HashMap<>();
        sql.query("SELECT column_name, data_type, is_nullable, column_default, is_generated, is_identity FROM information_schema.columns WHERE table_schema = 'public' AND table_name = ?", rs -> {
            String c = rs.getString(1);
            types.put(c, rs.getString(2));
            if ("NO".equals(rs.getString(3)) && rs.getString(4) == null && "NEVER".equals(rs.getString(5)) && "NO".equals(rs.getString(6)) && !cols.contains(c)) {
                cols.add(c);
                String t = rs.getString(2);
                vals.add(t.startsWith("timestamp") ? "2026-12-01" : t.equals("date") ? "2026-12-01" : t.equals("boolean") ? "false" : t.equals("uuid") ? java.util.UUID.randomUUID().toString()
                        : t.startsWith("json") ? "{}" : t.equals("bytea") ? "" : t.startsWith("character") || t.equals("text") ? "x" : "1");
            }
        }, table);
        cols.forEach(c -> marks.add(types.get(c).equals("ARRAY") ? "?::text[]" : "?::" + types.get(c)));
        sql.update("INSERT INTO " + table + " (" + String.join(", ", cols) + ") VALUES (" + String.join(", ", marks) + ")",
                vals.stream().map(v -> v == null ? null : v.toString()).toArray());
    }

    @Test
    void quietHoursFollowTheTimeZone() {
        row("notification_prefs", "user_id", 9, "time_zone", "UTC");
        data.follow(new UserDataStore.AccountChange(9L, null, "x@example.com", null));
        assertThat(count("notification_prefs", "user_id = 9 AND time_zone = 'UTC'")).isEqualTo(1);
        data.follow(new UserDataStore.AccountChange(9L, "Europe/Paris", null, null));
        assertThat(count("notification_prefs", "user_id = 9 AND time_zone = 'Europe/Paris'")).isEqualTo(1);
    }

    static int count(String table, String where) {
        return sql.queryForObject("SELECT count(*)::int FROM " + table + " WHERE " + where, Integer.class);
    }
}
