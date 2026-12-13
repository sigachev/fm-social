package com.finmates.social.search;

import com.finmates.social.access.AudienceService;
import com.finmates.social.client.UserLookupCache;
import com.finmates.social.post.Post;
import com.finmates.social.post.PostRepository;
import com.finmates.social.post.PostService;
import com.finmates.social.post.dto.PostResponse;
import com.finmates.social.profile.Profile;
import com.finmates.social.profile.ProfileInitializationService;
import com.finmates.social.profile.ProfileService;
import com.finmates.social.profile.SearchVisibility;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * People and post search. Every result passes the same checks the profile page and the feed use
 * ({@link AudienceService}), plus each person's own search setting:
 * <ul>
 *   <li>People: verified, active accounts with a stored username; search setting EVERYONE, MEMBERS for signed-in
 *       viewers, MATES for people they follow back; profile not "Only me"; no block either way. Real names are matched and shown only when the person
 *       shows their real name; the bio only to viewers who may see the whole profile.</li>
 *   <li>Posts: ACTIVE posts the viewer could open ({@code Viewer.canSee}).</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class SearchService {

    static final int MAX_QUERY = 100;
    private static final int POST_CHUNK = 60;
    private static final int POST_CHUNKS = 5;

    private final NamedParameterJdbcTemplate jdbc;
    private final AudienceService audience;
    private final UserLookupCache users;
    private final ProfileService profiles;
    private final ProfileInitializationService profileInit;
    private final PostRepository posts;
    private final PostService postService;

    public record PersonHit(Long userId, String username, String displayName, String avatarUrl, String bio,
                            long followers, boolean privateAccount, boolean you, boolean following, boolean mate) {}

    public record PostPage(List<PostResponse> items, int page, int size, boolean hasMore) {}

    /** Trimmed, lower-cased query without a leading @, or null when there is nothing to search for. */
    static String personQuery(String raw) {
        if (raw == null) return null;
        String q = raw.strip();
        if (q.startsWith("@")) q = q.substring(1);
        q = q.strip().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return null;
        return q.length() > 64 ? q.substring(0, 64) : q;
    }

    static String likeEscape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    public List<PersonHit> people(String raw, Long viewerId, int limit) {
        String q = personQuery(raw);
        if (q == null) return List.of();
        int size = Math.max(1, Math.min(limit, 20));
        String esc = likeEscape(q);
        var p = new MapSqlParameterSource()
                .addValue("exact", q)
                .addValue("prefix", esc + "%")
                .addValue("wordPrefix", "% " + esc + "%")
                .addValue("contains", "%" + esc + "%")
                .addValue("signedIn", viewerId != null)
                .addValue("n", size * 3);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT p.user_id,
                       (SELECT count(*) FROM follows f WHERE f.followed_id = p.user_id AND f.status = 'ACTIVE') AS followers
                FROM profiles p
                WHERE p.username IS NOT NULL
                  AND p.profile_visibility <> 'PRIVATE'
                  AND (p.search_visibility = 'EVERYONE'
                       OR (p.search_visibility IN ('MEMBERS', 'MATES') AND :signedIn))
                  AND (lower(p.username) LIKE :contains ESCAPE '\\'
                       OR lower(coalesce(p.display_name, '')) LIKE :contains ESCAPE '\\'
                       OR (p.show_real_name
                           AND lower(coalesce(p.first_name, '') || ' ' || coalesce(p.last_name, '')) LIKE :contains ESCAPE '\\'))
                ORDER BY CASE WHEN lower(p.username) = :exact THEN 0
                              WHEN lower(p.username) LIKE :prefix ESCAPE '\\' THEN 1
                              WHEN lower(coalesce(p.display_name, '')) LIKE :prefix ESCAPE '\\'
                                OR lower(coalesce(p.display_name, '')) LIKE :wordPrefix ESCAPE '\\' THEN 2
                              ELSE 3 END,
                         followers DESC, p.user_id
                LIMIT :n""", p);

        var viewer = audience.viewer(viewerId);
        List<PersonHit> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (out.size() >= size) break;
            Long id = ((Number) row.get("user_id")).longValue();
            if (viewer.blockedWith(id)) continue;
            Profile profile = viewer.profile(id).orElse(null);
            if (profile == null) continue;
            if (profile.getSearchVisibility() == SearchVisibility.MATES && !viewer.isOwner(id) && !viewer.isMate(id)) continue;
            // finmates-main decides whether the account still exists and is verified (cached 5 min).
            var summary = users.getByUserId(id).orElse(null);
            if (summary == null || !summary.emailVerified() || !summary.isActive() || summary.username() == null) continue;
            if (!summary.username().equals(profile.getUsername())) profileInit.setUsername(id, summary.username(), true);
            out.add(new PersonHit(
                    id,
                    summary.username(),
                    shownName(profile),
                    profiles.resolveAvatarUrl(profile),
                    viewer.canSeeAccount(id) ? shortBio(profile.getBio()) : null,
                    ((Number) row.get("followers")).longValue(),
                    profile.isPrivate(),
                    viewer.isOwner(id),
                    viewer.follows(id),
                    viewer.isMate(id)));
        }
        return out;
    }

    /** The chosen display name; the real name only when the person shows it. */
    static String shownName(Profile p) {
        if (p.getDisplayName() != null && !p.getDisplayName().isBlank()) return p.getDisplayName().strip();
        if (!p.isShowRealName()) return null;
        String full = ((p.getFirstName() == null ? "" : p.getFirstName()) + " "
                + (p.getLastName() == null ? "" : p.getLastName())).strip();
        return full.isEmpty() ? null : full;
    }

    static String shortBio(String bio) {
        if (bio == null || bio.isBlank()) return null;
        String b = bio.strip().replaceAll("\\s+", " ");
        return b.length() > 160 ? b.substring(0, 157).strip() + "…" : b;
    }

    public PostPage posts(String raw, Long viewerId, int page, int size) {
        String q = raw == null ? "" : raw.strip();
        int pageSize = Math.max(1, Math.min(size, 30));
        int pageNo = Math.max(0, Math.min(page, 20));
        if (q.isEmpty()) return new PostPage(List.of(), pageNo, pageSize, false);
        if (q.length() > MAX_QUERY) q = q.substring(0, MAX_QUERY);

        int needed = (pageNo + 1) * pageSize + 1;
        var viewer = audience.viewer(viewerId);
        List<Post> visible = new ArrayList<>();
        for (int chunk = 0; chunk < POST_CHUNKS && visible.size() < needed; chunk++) {
            List<Long> ids = jdbc.queryForList("""
                    SELECT id FROM posts
                    WHERE status = 'ACTIVE'
                      AND to_tsvector('simple', content) @@ websearch_to_tsquery('simple', :q)
                      AND (visibility = 'PUBLIC' OR (CAST(:viewer AS BIGINT) IS NOT NULL
                           AND (visibility = 'MATES' OR author_id = :viewer)))
                    ORDER BY ts_rank(to_tsvector('simple', content), websearch_to_tsquery('simple', :q)) DESC,
                             created_at DESC, id DESC
                    LIMIT :n OFFSET :o""",
                    new MapSqlParameterSource().addValue("q", q).addValue("viewer", viewerId, java.sql.Types.BIGINT)
                            .addValue("n", POST_CHUNK).addValue("o", chunk * POST_CHUNK), Long.class);
            if (ids.isEmpty()) break;
            Map<Long, Post> byId = new HashMap<>();
            posts.findAllById(ids).forEach(post -> byId.put(post.getId(), post));
            for (Long id : ids) {
                Post post = byId.get(id);
                if (post != null && viewer.canSee(post)) visible.add(post);
            }
            if (ids.size() < POST_CHUNK) break;
        }
        int from = pageNo * pageSize;
        if (from >= visible.size()) return new PostPage(List.of(), pageNo, pageSize, false);
        int to = Math.min(visible.size(), from + pageSize);
        List<PostResponse> items = visible.subList(from, to).stream().map(postService::toResponse).toList();
        return new PostPage(items, pageNo, pageSize, visible.size() > to);
    }
}
