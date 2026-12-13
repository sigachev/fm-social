package com.finmates.social.activity;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.finmates.social.util.CashtagExtractor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Users' social actions for My agent's timeline (fm-agent reads it through {@link ActivityController}): posts,
 * comments and follows. Short form only: never what a post or comment said, just where it was and which $cashtags
 * it mentioned (taken from the text here, the text itself never leaves this service).
 */
@Component
public class ActivityFeed {

    public record Event(String key, long userId, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant at, String kind,
                        String category, String text, String link, List<String> symbols, BigDecimal valueUsd) {
    }

    public record Next(@JsonFormat(shape = JsonFormat.Shape.STRING) Instant since, String after) {
    }

    public record Page(List<Event> events, Next next) {
    }

    /** body = post text only, read to find cashtags; never returned. */
    private static final String SQL = """
            SELECT * FROM (
              SELECT 'post:' || p.id AS k, p.author_id AS user_id, p.created_at AS at, 'POSTED' AS kind,
                     p.id AS ref, NULL::varchar AS target, NULL::bigint AS target_id, NULL::varchar AS target_symbol,
                     FALSE AS reply, NULL::text[] AS tags, p.content AS body
              FROM posts p WHERE p.status = 'ACTIVE' AND p.created_at >= ?
              UNION ALL
              SELECT 'comment:' || c.id, c.author_id, c.created_at, 'COMMENTED', c.id, c.target_type, c.target_id,
                     c.target_symbol, c.parent_id IS NOT NULL, c.extracted_cashtags, NULL
              FROM comments c WHERE c.status = 'ACTIVE' AND c.created_at >= ?
              UNION ALL
              SELECT 'follow:' || f.id, f.follower_id, f.created_at, 'FOLLOWED', f.followed_id, pr.username, NULL, NULL,
                     FALSE, NULL, NULL
              FROM follows f LEFT JOIN profiles pr ON pr.user_id = f.followed_id
              WHERE f.status = 'ACTIVE' AND f.created_at >= ?
            ) e
            WHERE (at > ? OR (at = ? AND k COLLATE "C" > ?))
              AND (CAST(? AS BIGINT) IS NULL OR user_id = CAST(? AS BIGINT))
            ORDER BY at, k COLLATE "C"
            LIMIT ?""";

    private final JdbcTemplate jdbc;

    public ActivityFeed(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Page page(Instant since, String after, Long userId, int limit) {
        Timestamp from = Timestamp.from(since);
        List<Event> events = new ArrayList<>();
        Instant[] lastAt = {null};
        String[] lastKey = {null};
        int[] rows = {0};
        jdbc.query(SQL, rs -> {
            rows[0]++;
            lastKey[0] = rs.getString("k");
            lastAt[0] = rs.getTimestamp("at").toInstant();
            Array tags = rs.getArray("tags");
            Event e = event(lastKey[0], rs.getLong("user_id"), lastAt[0], rs.getString("kind"), rs.getLong("ref"),
                    rs.getString("target"), (Long) rs.getObject("target_id"), rs.getString("target_symbol"),
                    rs.getBoolean("reply"), tags == null ? List.of() : List.of((String[]) tags.getArray()), rs.getString("body"));
            if (e != null) events.add(e);
        }, from, from, from, from, from, after == null ? "" : after, userId, userId, limit);
        return new Page(events, rows[0] < limit ? null : new Next(lastAt[0], lastKey[0]));
    }

    Event event(String key, long userId, Instant at, String kind, long ref, String target, Long targetId,
                String targetSymbol, boolean reply, List<String> tags, String body) {
        switch (kind) {
            case "POSTED" -> {
                List<String> symbols = symbols(body == null ? List.of() : CashtagExtractor.extract(body));
                return new Event(key, userId, at, kind, "SOCIAL", "Posted on the feed" + about(symbols), "/post/" + ref, symbols, null);
            }
            case "COMMENTED" -> {
                List<String> all = new ArrayList<>();
                if (targetSymbol != null) all.add(targetSymbol);
                all.addAll(tags);
                List<String> symbols = symbols(all);
                String verb = reply ? "Replied to a comment" : "Commented";
                return switch (target == null ? "" : target) {
                    case "POST" -> new Event(key, userId, at, kind, "SOCIAL", verb + " on a post" + about(symbols),
                            "/post/" + targetId, symbols, null);
                    case "ASSET" -> {
                        String s = targetSymbol == null ? "" : targetSymbol.toUpperCase(Locale.ROOT);
                        List<String> rest = symbols.stream().filter(x -> !x.equals(s)).toList();
                        yield new Event(key, userId, at, kind, "SOCIAL", verb + " on the $" + s + " page" + about(rest),
                                "/token/" + s.toLowerCase(Locale.ROOT), symbols, null);
                    }
                    case "PORTFOLIO" -> new Event(key, userId, at, kind, "SOCIAL", verb + " on a portfolio" + about(symbols),
                            "/portfolio/public/" + targetId, symbols, null);
                    default -> null;
                };
            }
            case "FOLLOWED" -> {
                boolean named = target != null && target.matches("[A-Za-z0-9._-]{1,64}");
                return new Event(key, userId, at, kind, "SOCIAL", named ? "Followed @" + target : "Followed a member",
                        named ? "/u/" + target : null, List.of(), null);
            }
            default -> {
                return null;
            }
        }
    }

    private static String about(List<String> symbols) {
        if (symbols.isEmpty()) return "";
        return " about " + String.join(", ", symbols.stream().map(s -> "$" + s).toList());
    }

    private static List<String> symbols(List<String> in) {
        List<String> out = new ArrayList<>();
        for (String s : in) {
            if (s == null) continue;
            String u = s.toUpperCase(Locale.ROOT);
            if (u.matches("[A-Z0-9.]{1,20}") && !out.contains(u)) out.add(u);
            if (out.size() == 5) break;
        }
        return out;
    }
}
