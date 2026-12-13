package com.finmates.social.activity;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityFeedTest {

    static EmbeddedPostgres pg;
    static JdbcTemplate sql;
    static ActivityFeed feed;

    @BeforeAll
    static void start() throws Exception {
        pg = EmbeddedPostgres.start();
        Flyway.configure().dataSource(pg.getPostgresDatabase()).load().migrate();
        sql = new JdbcTemplate(pg.getPostgresDatabase());
        feed = new ActivityFeed(sql);
    }

    @AfterAll
    static void stop() throws Exception {
        pg.close();
    }

    @BeforeEach
    void clean() {
        sql.execute("TRUNCATE comments, posts, follows, profiles RESTART IDENTITY CASCADE");
    }

    @Test
    void shortFormOnlyNeverTheText() {
        sql.update("INSERT INTO posts (author_id, content, created_at) VALUES (3, 'Loading up on $eth and $Arb, secret plan', '2026-12-01T10:00:00Z')");
        sql.update("""
                INSERT INTO comments (author_id, author_username, target_type, target_id, content, extracted_cashtags, created_at)
                VALUES (3, 'mike', 'POST', 1, 'my private words $SOL', '{SOL}', '2026-12-01T10:01:00Z')""");
        sql.update("""
                INSERT INTO comments (author_id, author_username, target_type, target_symbol, content, extracted_cashtags, created_at)
                VALUES (3, 'mike', 'ASSET', 'ETH', 'words', '{ETH,BTC}', '2026-12-01T10:02:00Z')""");
        sql.update("INSERT INTO profiles (user_id, username) VALUES (9, 'alice')");
        sql.update("INSERT INTO follows (follower_id, followed_id, created_at) VALUES (3, 9, '2026-12-01T10:03:00Z')");
        sql.update("INSERT INTO follows (follower_id, followed_id, status, created_at) VALUES (3, 10, 'PENDING', '2026-12-01T10:04:00Z')");
        sql.update("INSERT INTO posts (author_id, content, status, created_at) VALUES (3, 'gone', 'REMOVED', '2026-12-01T10:05:00Z')");

        List<ActivityFeed.Event> e = feed.page(Instant.EPOCH, "", 3L, 50).events();

        assertThat(e).extracting(ActivityFeed.Event::text).containsExactly(
                "Posted on the feed about $ARB, $ETH",
                "Commented on a post about $SOL",
                "Commented on the $ETH page about $BTC",
                "Followed @alice");
        assertThat(e).extracting(ActivityFeed.Event::link).containsExactly("/post/1", "/post/1", "/token/eth", "/u/alice");
        assertThat(e.get(0).symbols()).containsExactly("ARB", "ETH");
        assertThat(e.get(2).symbols()).containsExactly("ETH", "BTC");
        assertThat(e).allSatisfy(x -> {
            assertThat(x.category()).isEqualTo("SOCIAL");
            assertThat(x.text()).doesNotContain("secret").doesNotContain("private");
        });
        assertThat(feed.page(Instant.EPOCH, "", 9L, 50).events()).isEmpty();
    }

    @Test
    void pagesInOrder() {
        for (int i = 0; i < 3; i++) {
            sql.update("INSERT INTO posts (author_id, content, created_at) VALUES (3, 'hi', '2026-12-01T10:00:00Z')");
        }
        ActivityFeed.Page first = feed.page(Instant.EPOCH, "", null, 2);
        assertThat(first.events()).extracting(ActivityFeed.Event::key).containsExactly("post:1", "post:2");
        assertThat(first.events().get(0).text()).isEqualTo("Posted on the feed");
        ActivityFeed.Page rest = feed.page(first.next().since(), first.next().after(), null, 2);
        assertThat(rest.events()).extracting(ActivityFeed.Event::key).containsExactly("post:3");
        assertThat(rest.next()).isNull();
    }
}
