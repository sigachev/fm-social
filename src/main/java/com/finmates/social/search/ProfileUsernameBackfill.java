package com.finmates.social.search;

import com.finmates.social.client.UserLookupCache;
import com.finmates.social.profile.ProfileInitializationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Fills profiles.username (used by people search) for profiles created before V25. Asks finmates-main about each one
 * and stores the name only for verified, active accounts. Runs a few minutes after start and every 6 hours, a batch
 * at a time, paced; profiles that stay without a username (unverified, deleted) are tried again next run.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProfileUsernameBackfill {

    private final JdbcTemplate jdbc;
    private final UserLookupCache users;
    private final ProfileInitializationService profiles;

    @Value("${finmates.search.username-backfill.batch:1000}")
    private int batch;

    @Value("${finmates.search.username-backfill.pause-ms:100}")
    private long pauseMs;

    @Scheduled(initialDelayString = "${finmates.search.username-backfill.initial-delay-ms:180000}",
               fixedDelayString = "${finmates.search.username-backfill.every-ms:21600000}")
    public void run() {
        List<Long> ids = jdbc.queryForList(
                "SELECT user_id FROM profiles WHERE username IS NULL ORDER BY user_id LIMIT ?", Long.class, batch);
        if (ids.isEmpty()) return;
        int filled = 0;
        for (Long id : ids) {
            try {
                var summary = users.getByUserId(id).orElse(null);
                if (summary != null && summary.emailVerified() && summary.isActive() && summary.username() != null) {
                    profiles.setUsername(id, summary.username(), true);
                    filled++;
                }
                if (pauseMs > 0) Thread.sleep(pauseMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.debug("Username backfill skipped user {}: {}", id, e.getMessage());
            }
        }
        log.info("event=username_backfill checked={} filled={}", ids.size(), filled);
    }
}
