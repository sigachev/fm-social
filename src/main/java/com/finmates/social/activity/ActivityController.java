package com.finmates.social.activity;

import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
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
    private final ActivityAccess access;

    public ActivityController(ActivityFeed feed, ActivityAccess access) {
        this.feed = feed;
        this.access = access;
    }

    @GetMapping("/api/internal/activity")
    public ResponseEntity<?> activity(@RequestHeader(value = ActivityAccess.TOKEN_HEADER, required = false) String token,
                                      @RequestHeader(value = ActivityAccess.SECRET_HEADER, required = false) String givenSecret,
                                      @RequestParam String since, @RequestParam(defaultValue = "") String after,
                                      @RequestParam(required = false) Long userId,
                                      @RequestParam(defaultValue = "500") int limit) {
        if (access.check(token, givenSecret) == ActivityAccess.Result.DENIED) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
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
