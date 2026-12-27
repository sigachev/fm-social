package com.finmates.social.userdata;

import com.finmates.social.upload.S3Service;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

/** Profile, posts, comments, follows and notifications. Replies other people wrote under a deleted comment stay. A new table with user data goes in here: {@code UserDataTest} fails until it does. */
@Component
public class UserDataTables extends UserDataStore {

    private final S3Service files;

    public UserDataTables(DataSource dataSource, S3Service files) {
        super(dataSource);
        this.files = files;
    }

    @Override
    protected Map<String, String> exports() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("profile", """
                SELECT username, display_name, first_name, last_name, bio, location, website, timezone, twitter_handle, discord_handle, telegram_handle, instagram_handle,
                       facebook_handle, linkedin_handle, whatsapp_handle, avatar_key, cover_key, profile_visibility, portfolio_visibility, is_private,
                       search_visibility, search_engines, created_at, updated_at
                FROM profiles WHERE user_id = :userId""");
        m.put("posts", """
                SELECT id, content, media_keys, visibility, status, reaction_count, comment_count, created_at, last_edited_at FROM posts WHERE author_id = :userId ORDER BY id""");
        m.put("comments", """
                SELECT id, target_type, target_id, target_symbol, parent_id, content, status, created_at, last_edited_at FROM comments WHERE author_id = :userId ORDER BY id""");
        m.put("likes", """
                SELECT target_type, target_id, reaction_type, created_at FROM reactions WHERE user_id = :userId ORDER BY id""");
        m.put("following", """
                SELECT f.followed_id AS user_id, p.username, f.status, f.created_at FROM follows f LEFT JOIN profiles p ON p.user_id = f.followed_id WHERE f.follower_id = :userId ORDER BY f.id""");
        m.put("followers", """
                SELECT f.follower_id AS user_id, p.username, f.status, f.created_at FROM follows f LEFT JOIN profiles p ON p.user_id = f.follower_id WHERE f.followed_id = :userId ORDER BY f.id""");
        m.put("blocked", """
                SELECT b.blocked_id AS user_id, p.username, b.created_at FROM blocks b LEFT JOIN profiles p ON p.user_id = b.blocked_id WHERE b.blocker_id = :userId ORDER BY b.id""");
        m.put("reportsYouSent", """
                SELECT target_type, target_id, reason, details, status, created_at FROM reports WHERE reporter_id = :userId ORDER BY id""");
        m.put("notifications", """
                SELECT type, title, body, link, created_at, read_at FROM notifications WHERE user_id = :userId ORDER BY id""");
        m.put("notificationSettings", "SELECT category, enabled, push, email FROM notification_settings WHERE user_id = :userId");
        m.put("notificationTimes", """
                SELECT quiet_start, quiet_end, time_zone, digest, digest_hour FROM notification_prefs WHERE user_id = :userId""");
        m.put("aiPermissions", "SELECT capability, allowed, updated_at FROM ai_agent_permissions WHERE user_id = :userId");
        return m;
    }

    @Override
    protected Map<String, String> erases() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("likesOnYourPosts", """
                DELETE FROM reactions WHERE target_type = 'POST' AND target_id IN (SELECT id FROM posts WHERE author_id = :userId)""");
        m.put("likesUnderYourPosts", """
                DELETE FROM reactions WHERE target_type = 'COMMENT' AND target_id IN (SELECT c.id FROM comments c
                    WHERE c.author_id = :userId OR (c.target_type = 'POST' AND c.target_id IN (SELECT id FROM posts WHERE author_id = :userId)))""");
        m.put("postLikeCounts", """
                UPDATE posts p SET reaction_count = GREATEST(0, p.reaction_count - r.n) FROM (SELECT target_id, count(*)::int AS n FROM reactions
                    WHERE user_id = :userId AND target_type = 'POST' GROUP BY target_id) r WHERE p.id = r.target_id""");
        m.put("commentLikeCounts", """
                UPDATE comments c SET reaction_count = GREATEST(0, c.reaction_count - r.n) FROM (SELECT target_id, count(*)::int AS n FROM reactions
                    WHERE user_id = :userId AND target_type = 'COMMENT' GROUP BY target_id) r WHERE c.id = r.target_id""");
        m.put("likes", "DELETE FROM reactions WHERE user_id = :userId");
        m.put("commentsUnderYourPosts", """
                DELETE FROM comments WHERE target_type = 'POST' AND target_id IN (SELECT id FROM posts WHERE author_id = :userId)""");
        m.put("commentsOnYourPortfolio", "DELETE FROM comments WHERE target_type = 'PORTFOLIO' AND target_id = :userId");
        m.put("posts", "DELETE FROM posts WHERE author_id = :userId");
        m.put("postCommentCounts", """
                UPDATE posts p SET comment_count = GREATEST(0, p.comment_count - c.n) FROM (SELECT target_id, count(*)::int AS n FROM comments
                    WHERE author_id = :userId AND target_type = 'POST' AND status = 'ACTIVE' GROUP BY target_id) c WHERE p.id = c.target_id""");
        m.put("commentEdits", """
                DELETE FROM comment_edits WHERE comment_id IN (SELECT id FROM comments WHERE author_id = :userId)""");
        m.put("comments", """
                WITH RECURSIVE keep AS (
                        SELECT parent_id AS id FROM comments WHERE author_id <> :userId AND parent_id IS NOT NULL
                        UNION SELECT c.parent_id FROM comments c JOIN keep k ON c.id = k.id WHERE c.parent_id IS NOT NULL)
                    DELETE FROM comments WHERE author_id = :userId AND id NOT IN (SELECT id FROM keep)""");
        m.put("commentsWithReplies", """
                UPDATE comments SET content = '', author_id = 0, author_username = 'deleted', status = 'REMOVED', extracted_cashtags = '{}', updated_at = now()
                    WHERE author_id = :userId""");
        m.put("follows", "DELETE FROM follows WHERE follower_id = :userId OR followed_id = :userId");
        m.put("blocks", "DELETE FROM blocks WHERE blocker_id = :userId OR blocked_id = :userId");
        m.put("notifications", "DELETE FROM notifications WHERE user_id = :userId OR actor_id = :userId");
        m.put("reportsYouSent", "UPDATE reports SET reporter_id = 0, details = NULL WHERE reporter_id = :userId");
        m.put("push_subscriptions", "DELETE FROM push_subscriptions WHERE user_id = :userId");
        m.put("notification_settings", "DELETE FROM notification_settings WHERE user_id = :userId");
        m.put("notification_prefs", "DELETE FROM notification_prefs WHERE user_id = :userId");
        m.put("ai_agent_permissions", "DELETE FROM ai_agent_permissions WHERE user_id = :userId");
        m.put("profile", "DELETE FROM profiles WHERE user_id = :userId");
        return m;
    }

    /** Photos in posts, the avatar and the cover. Fails loudly, so the rows that name the files stay until they are gone. */
    @Override
    protected void beforeErase(Person p) {
        db.queryForList("""
                SELECT jsonb_array_elements_text(media_keys) FROM posts WHERE author_id = :userId
                UNION SELECT avatar_key FROM profiles WHERE user_id = :userId AND avatar_key IS NOT NULL
                UNION SELECT cover_key FROM profiles WHERE user_id = :userId AND cover_key IS NOT NULL
                UNION SELECT thumbnail_key FROM profiles WHERE user_id = :userId AND thumbnail_key IS NOT NULL""", params(p), String.class)
                .stream().filter(k -> !k.isBlank()).forEach(files::deleteOrThrow);
    }

    @Override
    protected Map<String, String> follows() {
        return Map.of("notificationTimes", """
                UPDATE notification_prefs SET time_zone = :timeZone, updated_at = now() WHERE user_id = :userId AND :timeZone::text IS NOT NULL""");
    }
}
