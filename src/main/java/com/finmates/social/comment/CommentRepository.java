package com.finmates.social.comment;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface CommentRepository extends JpaRepository<Comment, Long> {

    // The lists leave out comments by people the viewer blocked, or who blocked the viewer (viewerId null = signed out,
    // nothing left out).

    @Query("SELECT c FROM Comment c WHERE c.targetType = 'POST' AND c.targetId = :targetId AND c.status = 'ACTIVE' "
            + "AND NOT EXISTS (SELECT 1 FROM Block b WHERE (b.blockerId = :viewerId AND b.blockedId = c.authorId) "
            + "OR (b.blockerId = c.authorId AND b.blockedId = :viewerId)) ORDER BY c.createdAt DESC, c.id DESC")
    Page<Comment> findActiveByPostId(@Param("targetId") Long targetId, @Param("viewerId") Long viewerId, Pageable pageable);

    @Query("SELECT c FROM Comment c WHERE c.targetType = 'PORTFOLIO' AND c.targetId = :targetId AND c.status = 'ACTIVE' "
            + "AND NOT EXISTS (SELECT 1 FROM Block b WHERE (b.blockerId = :viewerId AND b.blockedId = c.authorId) "
            + "OR (b.blockerId = c.authorId AND b.blockedId = :viewerId)) ORDER BY c.createdAt DESC, c.id DESC")
    Page<Comment> findActiveByPortfolioOwnerId(@Param("targetId") Long targetId, @Param("viewerId") Long viewerId, Pageable pageable);

    @Query("SELECT c FROM Comment c WHERE c.targetType = 'ASSET' AND c.targetSymbol = :symbol AND c.status = 'ACTIVE' "
            + "AND NOT EXISTS (SELECT 1 FROM Block b WHERE (b.blockerId = :viewerId AND b.blockedId = c.authorId) "
            + "OR (b.blockerId = c.authorId AND b.blockedId = :viewerId)) ORDER BY c.createdAt DESC, c.id DESC")
    Page<Comment> findActiveByAssetSymbol(@Param("symbol") String symbol, @Param("viewerId") Long viewerId, Pageable pageable);

    @Modifying
    @Query("UPDATE Comment c SET c.reactionCount = c.reactionCount + :delta WHERE c.id = :id")
    void adjustReactionCount(@Param("id") Long id, @Param("delta") int delta);

    /**
     * Mentions tab: top-level ACTIVE comments cashtagging {@code currentSymbol}
     * authored on surfaces OTHER than the current asset page. v1 scope is
     * ASSET + POST targets only — PORTFOLIO comments are indexed (their
     * extracted_cashtags is populated) but not surfaced here. See Phase 2.A
     * scope decision in {@code fm-social/CLAUDE.md}.
     *
     * <p><b>Predicate form is critical for index usage.</b> Postgres's GIN
     * indexes on {@code text[]} support the containment operators
     * ({@code @>}, {@code <@}, {@code &&}), NOT {@code val = ANY(col)}.
     * {@code val = ANY(arr)} desugars to an OR-chain over equalities and
     * bypasses the GIN entirely (verified by EXPLAIN). We use
     * {@code col @> ARRAY[val]::text[]} so the planner picks
     * {@code comments_extracted_cashtags_gin}. The slice test
     * {@code ginIndexUsedForOuterScan} asserts this contract.</p>
     *
     * <p>The two correlated subqueries that compute the reply counters are
     * served by {@code idx_comments_parent} (V2). The LEFT JOIN to
     * {@code posts} populates {@code postAuthorUsername} for POST targets;
     * ASSET rows get NULL in that column and the DTO mapper ignores it.</p>
     *
     * <p>Secondary sort {@code c.id DESC} is a stable tiebreaker against
     * pagination drift when two comments share the same {@code created_at}.</p>
     */
    @Query(value = """
        SELECT c.id              AS id,
               c.author_id       AS authorId,
               c.author_username AS authorUsername,
               c.target_type     AS targetType,
               c.target_id       AS targetId,
               c.target_symbol   AS targetSymbol,
               c.parent_id       AS parentId,
               c.content         AS content,
               c.status          AS status,
               c.reaction_count  AS reactionCount,
               c.edit_count      AS editCount,
               c.last_edited_at  AS lastEditedAt,
               c.created_at      AS createdAt,
               c.updated_at      AS updatedAt,
               c.extracted_cashtags AS extractedCashtags,
               p.author_username AS postAuthorUsername,
               (SELECT COUNT(*) FROM comments r
                WHERE r.parent_id = c.id AND r.status = 'ACTIVE')      AS replyCount,
               (SELECT COUNT(*) FROM comments r
                WHERE r.parent_id = c.id
                  AND r.status = 'ACTIVE'
                  AND r.extracted_cashtags @> ARRAY[CAST(:currentSymbol AS TEXT)]) AS replyCountAlsoMentioning
        FROM comments c
        LEFT JOIN posts p ON c.target_type = 'POST' AND c.target_id = p.id
        WHERE c.extracted_cashtags @> ARRAY[CAST(:currentSymbol AS TEXT)]
          AND c.parent_id IS NULL
          AND c.status = 'ACTIVE'
          AND c.target_type IN ('ASSET', 'POST')
          AND NOT (c.target_type = 'ASSET' AND c.target_symbol = :currentSymbol)
          -- comments on posts only when anyone could see the post (public post, public account)
          AND (c.target_type <> 'POST' OR EXISTS (
                SELECT 1 FROM posts vp WHERE vp.id = c.target_id AND vp.status = 'ACTIVE' AND vp.visibility = 'PUBLIC'
                  AND NOT EXISTS (SELECT 1 FROM profiles vpr WHERE vpr.user_id = vp.author_id
                                  AND (vpr.is_private OR vpr.profile_visibility <> 'PUBLIC'))))
        ORDER BY c.created_at DESC, c.id DESC
        LIMIT :limit OFFSET :offset
        """, nativeQuery = true)
    List<MentionRow> findMentionsForSymbol(
            @Param("currentSymbol") String currentSymbol,
            @Param("limit") int limit,
            @Param("offset") int offset);

    /** Total count for the same predicate as {@link #findMentionsForSymbol}. */
    @Query(value = """
        SELECT COUNT(*) FROM comments c
        WHERE c.extracted_cashtags @> ARRAY[CAST(:currentSymbol AS TEXT)]
          AND c.parent_id IS NULL
          AND c.status = 'ACTIVE'
          AND c.target_type IN ('ASSET', 'POST')
          AND NOT (c.target_type = 'ASSET' AND c.target_symbol = :currentSymbol)
          -- comments on posts only when anyone could see the post (public post, public account)
          AND (c.target_type <> 'POST' OR EXISTS (
                SELECT 1 FROM posts vp WHERE vp.id = c.target_id AND vp.status = 'ACTIVE' AND vp.visibility = 'PUBLIC'
                  AND NOT EXISTS (SELECT 1 FROM profiles vpr WHERE vpr.user_id = vp.author_id
                                  AND (vpr.is_private OR vpr.profile_visibility <> 'PUBLIC'))))
        """, nativeQuery = true)
    long countMentionsForSymbol(@Param("currentSymbol") String currentSymbol);

    /**
     * Discussion-panel counts: total ACTIVE comments on the given asset's
     * page (top-level threads + nested replies, flat). Mirrors the
     * "Comments" tab on the token detail page.
     *
     * <p><b>Predicate matches {@link #findActiveByAssetSymbol} exactly</b>
     * — no {@code parent_id IS NULL} filter. The existing list endpoint
     * returns a flat page (top-level + replies as siblings) and the FE
     * groups by {@code parentId} client-side for nested rendering. If the
     * count filtered to threads only, "Comments (5)" in the tab label would
     * disagree with the 12 items the user actually sees in the list. This
     * count and the list endpoint's {@code Page.totalElements} must stay
     * aligned.</p>
     *
     * <p>This is a deliberate asymmetry against
     * {@link #countMentionsForSymbol} — Mentions counts top-level only
     * (it's a feed of threads, not individual messages). Same table,
     * different UI semantics on different surfaces. Both choices are
     * intentional and match what the user reads next to each tab label.</p>
     *
     * <p>Predicate is JPQL — served by {@code idx_comments_target_asset}
     * (V2 partial index, status=ACTIVE branch).</p>
     */
    @Query("""
        SELECT COUNT(c) FROM Comment c
        WHERE c.targetType = 'ASSET'
          AND c.targetSymbol = :symbol
          AND c.status = 'ACTIVE'
          AND NOT EXISTS (SELECT 1 FROM Block b WHERE (b.blockerId = :viewerId AND b.blockedId = c.authorId)
                          OR (b.blockerId = c.authorId AND b.blockedId = :viewerId))
        """)
    long countActiveByAssetSymbol(@Param("symbol") String symbol, @Param("viewerId") Long viewerId);
}
