package com.finmates.social.search;

import com.finmates.social.common.security.AuthenticatedUser;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Public search (guests and signed-in users). Each result follows the person's own settings; see {@link SearchService}.
 * Requests per minute: 60 per IP for guests, 120 per user when signed in.
 */
@RestController
@RequestMapping("/api/search")
@RequiredArgsConstructor
@Tag(name = "Search")
public class SearchController {

    static final int GUEST_PER_MINUTE = 60;
    static final int MEMBER_PER_MINUTE = 120;

    private final SearchService search;
    private final AuthenticatedUser auth;

    private final Cache<String, AtomicInteger> perMinute = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1))
            .maximumSize(100_000)
            .build();

    @GetMapping("/people")
    @PreAuthorize("permitAll()")
    @Operation(summary = "People by username or name, following each person's search and profile settings")
    public ResponseEntity<?> people(@RequestParam String q, @RequestParam(defaultValue = "8") int limit,
                                    HttpServletRequest request) {
        Long viewer = auth.currentUserIdOrNull();
        if (limited(viewer, request)) return tooMany();
        return ResponseEntity.ok(search.people(q, viewer, limit));
    }

    @GetMapping("/posts")
    @PreAuthorize("permitAll()")
    @Operation(summary = "Posts the viewer can open, best match first")
    public ResponseEntity<?> posts(@RequestParam String q, @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "10") int size, HttpServletRequest request) {
        Long viewer = auth.currentUserIdOrNull();
        if (limited(viewer, request)) return tooMany();
        return ResponseEntity.ok(search.posts(q, viewer, page, size));
    }

    private boolean limited(Long viewer, HttpServletRequest request) {
        String key = viewer != null ? "u" + viewer : "ip" + clientIp(request);
        int max = viewer != null ? MEMBER_PER_MINUTE : GUEST_PER_MINUTE;
        return perMinute.get(key, k -> new AtomicInteger()).incrementAndGet() > max;
    }

    /** ingress-nginx overwrites X-Real-IP, so a browser can't choose it; falls back to the socket address. */
    static String clientIp(HttpServletRequest request) {
        String real = request.getHeader("X-Real-IP");
        if (real != null && !real.isBlank() && real.length() <= 45) return real.strip();
        return request.getRemoteAddr();
    }

    private static ResponseEntity<?> tooMany() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "60")
                .body(Map.of("message", "Too many searches. Try again in a minute."));
    }
}
