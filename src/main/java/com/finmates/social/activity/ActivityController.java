package com.finmates.social.activity;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * Service-to-service (fm-agent; /api/internal/** is guarded by InternalSecretFilter): users' social actions in
 * (at, key) order, strictly after {@code since}/{@code after}, optionally for one user. Same contract in every
 * service that feeds My agent's timeline.
 */
@RestController
public class ActivityController {

    private final ActivityFeed feed;

    public ActivityController(ActivityFeed feed) {
        this.feed = feed;
    }

    @GetMapping("/api/internal/activity")
    public ResponseEntity<?> activity(@RequestParam String since, @RequestParam(defaultValue = "") String after,
                                      @RequestParam(required = false) Long userId,
                                      @RequestParam(defaultValue = "500") int limit) {
        Instant from;
        try {
            from = Instant.parse(since);
        } catch (DateTimeParseException e) {
            return ResponseEntity.badRequest().body(Map.of("message", "Bad 'since'"));
        }
        if (after.length() > 120) {
            return ResponseEntity.badRequest().body(Map.of("message", "Bad 'after'"));
        }
        return ResponseEntity.ok(feed.page(from, after, userId, Math.max(1, Math.min(1000, limit))));
    }
}
