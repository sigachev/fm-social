package com.finmates.social.profile;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Service-to-service (X-Internal-Secret): create profile rows before the user's first signed-in request.
 * finmates-main calls the single endpoint at sign-up; fm-admin calls the batch one to backfill older accounts.
 * Both are idempotent: an existing profile is left untouched.
 */
@RestController
@RequestMapping("/api/internal/profiles")
@RequiredArgsConstructor
@Tag(name = "Internal: profiles")
public class ProfileProvisionInternalController {

    static final int MAX_BATCH = 500;

    private final ProfileInitializationService profiles;

    public record ProvisionRequest(@Size(max = 200) String displayName, @Size(max = 64) String username) {}

    public record ProvisionEntry(Long userId, String displayName, String username) {}

    @PostMapping("/{userId}")
    @Operation(summary = "Create the user's profile if it doesn't exist (idempotent)")
    public ResponseEntity<Map<String, Object>> provision(@PathVariable Long userId,
                                                         @RequestBody(required = false) ProvisionRequest req) {
        boolean created = profiles.ensureProfileExists(userId, req == null ? null : trim(req.displayName()),
                req == null ? null : req.username(), true);
        return ResponseEntity.ok(Map.of("userId", userId, "created", created));
    }

    @PostMapping("/batch")
    @Operation(summary = "Create missing profiles for up to 500 users (idempotent); returns how many were created")
    public ResponseEntity<Map<String, Object>> provisionBatch(@RequestBody List<ProvisionEntry> entries) {
        if (entries == null || entries.size() > MAX_BATCH) {
            return ResponseEntity.badRequest().body(Map.of("error", "1-" + MAX_BATCH + " entries"));
        }
        int created = 0;
        for (ProvisionEntry e : entries) {
            if (e == null || e.userId() == null) continue;
            if (profiles.ensureProfileExists(e.userId(), trim(e.displayName()), e.username(), true)) created++;
        }
        return ResponseEntity.ok(Map.of("requested", entries.size(), "created", created));
    }

    private static String trim(String name) {
        if (name == null) return null;
        String t = name.strip();
        return t.length() > 64 ? t.substring(0, 64) : t;   // profiles.display_name is VARCHAR(64)
    }
}
