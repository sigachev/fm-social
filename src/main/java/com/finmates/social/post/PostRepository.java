package com.finmates.social.post;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface PostRepository extends JpaRepository<Post, Long> {

    /** Page-based query — used internally by getPostsByUser. */
    @Query("SELECT p FROM Post p WHERE p.authorId = :authorId AND p.status = 'ACTIVE' ORDER BY p.createdAt DESC")
    Page<Post> findActiveByAuthorId(@Param("authorId") Long authorId, Pageable pageable);

    /** Cursor-based: first page — ordered by id DESC for stable keyset pagination. */
    @Query("SELECT p FROM Post p WHERE p.authorId = :authorId AND p.status = 'ACTIVE' ORDER BY p.id DESC")
    List<Post> findActiveByAuthorIdDesc(@Param("authorId") Long authorId, Pageable pageable);

    /** Cursor-based: subsequent pages — only posts with id strictly less than the cursor. */
    @Query("SELECT p FROM Post p WHERE p.authorId = :authorId AND p.status = 'ACTIVE' AND p.id < :cursor ORDER BY p.id DESC")
    List<Post> findActiveByAuthorIdBeforeCursor(@Param("authorId") Long authorId,
                                                @Param("cursor") Long cursor,
                                                Pageable pageable);

    /** Everyone's public posts, newest first, skipping private accounts (keyset on id). */
    @Query("SELECT p FROM Post p WHERE p.status = 'ACTIVE' AND p.visibility = com.finmates.social.post.PostVisibility.PUBLIC "
            + "AND p.id < :cursor AND NOT EXISTS (SELECT 1 FROM Profile pr WHERE pr.userId = p.authorId "
            + "AND (pr.isPrivate = true OR pr.profileVisibility <> com.finmates.social.profile.ProfileVisibility.PUBLIC)) "
            + "ORDER BY p.id DESC")
    List<Post> findPublicBeforeCursor(@Param("cursor") Long cursor, Pageable pageable);

    long countByAuthorIdAndStatusAndVisibilityIn(Long authorId, PostStatus status, Collection<PostVisibility> visibility);

    @Modifying
    @Query("UPDATE Post p SET p.commentCount = p.commentCount + :delta WHERE p.id = :id")
    void adjustCommentCount(@Param("id") Long id, @Param("delta") int delta);

    @Modifying
    @Query("UPDATE Post p SET p.reactionCount = p.reactionCount + :delta WHERE p.id = :id")
    void adjustReactionCount(@Param("id") Long id, @Param("delta") int delta);

    // ── Cashtag search (native SQL — engagement-weighted sort) ──────────────
    //
    // No post_cashtags join table or tsvector index exists (cashtags live as
    // plain text in posts.content). This is the agreed-upon scale-bounded
    // mitigation; a post_cashtags migration is tracked as follow-up work in
    // CLAUDE.md. The :pattern parameter is built by the service as a quoted
    // form like '%$btc%' (lowercase) and matched against LOWER(content) for
    // case-insensitive search anchored on the cashtag '$' prefix.
    //
    // Engagement-weighted sort: for posts created in the last 24h, score is
    // (reaction_count + comment_count * 2). Older posts score 0 and fall
    // through to createdAt DESC. JPQL CASE+INTERVAL is awkward across
    // dialects — native PostgreSQL is the right call here and matches other
    // native methods in this codebase (BlockRepository.existsBlockInEitherDirection).

    @Query(value = """
            SELECT * FROM posts
            WHERE status = 'ACTIVE'
              AND LOWER(content) LIKE :pattern
              AND visibility = 'PUBLIC'
              AND NOT EXISTS (SELECT 1 FROM profiles pr WHERE pr.user_id = posts.author_id
                              AND (pr.is_private OR pr.profile_visibility <> 'PUBLIC'))
            ORDER BY
              CASE WHEN created_at >= NOW() - INTERVAL '24 hours'
                   THEN (reaction_count + comment_count * 2)
                   ELSE 0
              END DESC,
              created_at DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<Post> findByCashtagGlobal(@Param("pattern") String pattern,
                                   @Param("limit") int limit);

    @Query(value = """
            SELECT * FROM posts
            WHERE status = 'ACTIVE'
              AND LOWER(content) LIKE :pattern
              AND author_id IN (:authorIds)
            ORDER BY
              CASE WHEN created_at >= NOW() - INTERVAL '24 hours'
                   THEN (reaction_count + comment_count * 2)
                   ELSE 0
              END DESC,
              created_at DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<Post> findByCashtagNetwork(@Param("pattern") String pattern,
                                    @Param("authorIds") Collection<Long> authorIds,
                                    @Param("limit") int limit);

    // ── Cashtag count variants (for Discussion-panel counts endpoint) ──────
    //
    // Predicates mirror findByCashtagGlobal / findByCashtagNetwork above
    // (minus ORDER BY and LIMIT — counts don't care about ranking). Service
    // passes the same pre-built `'%$btc%'` pattern as the list calls so
    // case-insensitive cashtag-prefix anchoring stays consistent.
    //
    // Performance note: these queries inherit the same scale ceiling as the
    // list endpoint — full seq scan on posts.content with LOWER(...) LIKE
    // until the planned post_cashtags join table lands (tracked as follow-up
    // in CLAUDE.md). Acceptable at current scale; revisit when post volume
    // grows or counts traffic spikes (every token-page mount fires this).

    @Query(value = """
            SELECT COUNT(*) FROM posts
            WHERE status = 'ACTIVE'
              AND LOWER(content) LIKE :pattern
              AND visibility = 'PUBLIC'
              AND NOT EXISTS (SELECT 1 FROM profiles pr WHERE pr.user_id = posts.author_id
                              AND (pr.is_private OR pr.profile_visibility <> 'PUBLIC'))
            """, nativeQuery = true)
    long countByCashtagGlobal(@Param("pattern") String pattern);

    @Query(value = """
            SELECT COUNT(*) FROM posts
            WHERE status = 'ACTIVE'
              AND LOWER(content) LIKE :pattern
              AND author_id IN (:authorIds)
              AND visibility = 'PUBLIC'
              AND NOT EXISTS (SELECT 1 FROM profiles pr WHERE pr.user_id = posts.author_id AND pr.profile_visibility <> 'PUBLIC')
            """, nativeQuery = true)
    long countByCashtagAndAuthors(@Param("pattern") String pattern,
                                  @Param("authorIds") Collection<Long> authorIds);
}
