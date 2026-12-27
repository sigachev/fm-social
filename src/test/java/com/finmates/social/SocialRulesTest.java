package com.finmates.social;

import com.finmates.social.access.AudienceService;
import com.finmates.social.client.UserLookupCache;
import com.finmates.social.comment.CommentService;
import com.finmates.social.comment.CommentTargetType;
import com.finmates.social.comment.dto.CommentCreateRequest;
import com.finmates.social.comment.dto.CommentResponse;
import com.finmates.social.comment.dto.CommentUpdateRequest;
import com.finmates.social.common.exception.ForbiddenActionException;
import com.finmates.social.common.exception.ResourceNotFoundException;
import com.finmates.social.common.security.AuthenticatedUser;
import com.finmates.social.feed.FeedController;
import com.finmates.social.feed.FeedService;
import com.finmates.social.feed.FollowingFeedService;
import com.finmates.social.follow.FollowService;
import com.finmates.social.post.PostService;
import com.finmates.social.post.dto.PostResponse;
import com.finmates.social.post.dto.PostUpdateRequest;
import com.finmates.social.profile.ProfileService;
import com.finmates.social.profile.dto.PublicProfileResponse;
import com.finmates.social.reaction.ReactionService;
import com.finmates.social.reaction.ReactionTargetType;
import com.finmates.social.reaction.ReactionType;
import com.finmates.social.reaction.dto.ReactionCreateRequest;
import com.finmates.social.upload.S3Service;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/** Comments, counts, blocks, the feed after an unfollow and what a profile says to a visitor; on a real PostgreSQL. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({CommentService.class, AudienceService.class, ReactionService.class, PostService.class, ProfileService.class, FeedController.class})
class SocialRulesTest {

    static final long ANN = 1, BOB = 2, CARL = 3;
    static final EmbeddedPostgres PG = start();

    static EmbeddedPostgres start() {
        try {
            return EmbeddedPostgres.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl("postgres", "postgres"));
        r.add("spring.datasource.username", () -> "postgres");
        r.add("spring.datasource.password", () -> "postgres");
    }

    @AfterAll
    static void stop() throws IOException {
        PG.close();
    }

    @Autowired CommentService comments;
    @Autowired PostService posts;
    @Autowired ProfileService profiles;
    @Autowired ReactionService reactions;
    @Autowired FeedController feed;
    @Autowired JdbcTemplate sql;
    @MockBean S3Service s3;
    @MockBean FeedService feedStore;
    @MockBean FollowingFeedService followingFeed;
    @MockBean FollowService follows;
    @MockBean UserLookupCache users;
    @MockBean AuthenticatedUser me;
    @MockBean(name = "cryptoServiceWebClient") WebClient crypto;

    @BeforeEach
    void clean() {
        sql.execute("TRUNCATE comments, posts, follows, blocks, reactions, profiles RESTART IDENTITY CASCADE");
        sql.update("INSERT INTO profiles (user_id, username) VALUES (1, 'ann'), (2, 'bob'), (3, 'carl')");
        sql.update("INSERT INTO posts (author_id, author_username, content) VALUES (1, 'ann', 'hello')");   // post 1
    }

    CommentResponse comment(long author, Long parent, String text) {
        CommentCreateRequest r = new CommentCreateRequest();
        r.setTargetType(CommentTargetType.POST);
        r.setTargetId(1L);
        r.setParentId(parent);
        r.setContent(text);
        return comments.createComment(author, "u" + author, r);
    }

    int count() {
        return sql.queryForObject("SELECT comment_count FROM posts WHERE id = 1", Integer.class);
    }

    List<String> seenBy(Long viewer) {
        return comments.getCommentsByPost(1L, PageRequest.of(0, 20), viewer).content().stream().map(CommentResponse::content).toList();
    }

    void follow(long a, long b, String status) {
        sql.update("INSERT INTO follows (follower_id, followed_id, status) VALUES (?, ?, ?)", a, b, status);
    }

    PublicProfileResponse annSeenBy(Long viewer) {
        return profiles.buildPublicProfileResponse(viewer, ANN, new UserLookupCache.UserSummary(ANN, "ann", true, true)).orElseThrow();
    }

    @Test
    void theCommentCountFollowsDeletesRemovalsAndRestores() {
        Long a = comment(BOB, null, "one").id(), b = comment(CARL, null, "two").id();
        assertThat(count()).isEqualTo(2);
        comments.deleteComment(a, BOB);
        comments.deleteComment(a, BOB);
        assertThat(count()).as("a second delete doesn't count again").isEqualTo(1);
        comments.adminRemoveComment(b, 99L, "spam");
        comments.adminRemoveComment(b, 99L, "spam");
        assertThat(count()).isZero();
        comments.adminRestoreComment(b, 99L);
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void theMigrationRepairsCountsThatHadDrifted() throws IOException {
        comment(BOB, null, "one");
        sql.update("UPDATE posts SET comment_count = -3");
        sql.execute(new ClassPathResource("db/migration/V27__fix_post_comment_counts.sql").getContentAsString(StandardCharsets.UTF_8));
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void removedThingsCantBeEditedAnsweredOrLiked() {
        Long c = comment(BOB, null, "one").id();
        comments.adminRemoveComment(c, 99L, "spam");
        CommentUpdateRequest edit = new CommentUpdateRequest();
        edit.setContent("changed");
        assertThatThrownBy(() -> comments.updateComment(c, BOB, edit)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> comment(CARL, c, "reply")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> like(CARL, ReactionTargetType.COMMENT, c)).isInstanceOf(ResourceNotFoundException.class);

        posts.adminRemovePost(1L, 99L, "spam");
        PostUpdateRequest p = new PostUpdateRequest();
        p.setContent("changed");
        assertThatThrownBy(() -> posts.updatePost(1L, ANN, p)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void blockedPeopleDontSeeOrAnswerEachOthersComments() {
        Long bobs = comment(BOB, null, "from bob").id();
        comment(CARL, null, "from carl");
        sql.update("INSERT INTO blocks (blocker_id, blocked_id) VALUES (3, 2)");

        assertThat(seenBy(CARL)).containsExactly("from carl");
        assertThat(seenBy(BOB)).containsExactly("from bob");
        assertThat(seenBy(ANN)).containsExactly("from carl", "from bob");
        assertThat(seenBy(null)).hasSize(2);
        assertThatThrownBy(() -> comment(CARL, bobs, "hey")).isInstanceOf(ForbiddenActionException.class);
    }

    @Test
    void afterAnUnfollowTheirStoredPostsLeaveTheFeed() {
        follow(BOB, ANN, "ACTIVE");
        when(me.currentUserId()).thenReturn(BOB);
        when(feedStore.getFeed(any(), anyLong(), anyInt())).thenReturn(List.of(1L));
        when(feedStore.getPostTimestamp(any(), any())).thenReturn(5L);
        assertThat(feed.getFeed(Long.MAX_VALUE, 20, false).getBody().posts()).extracting(PostResponse::id).containsExactly(1L);

        sql.update("DELETE FROM follows");
        var after = feed.getFeed(Long.MAX_VALUE, 20, false).getBody();
        assertThat(after.posts()).isEmpty();
        assertThat(after.nextCursor()).as("paging still moves on").isEqualTo(5L);

        when(me.currentUserId()).thenReturn(ANN);
        assertThat(feed.getFeed(Long.MAX_VALUE, 20, false).getBody().posts()).as("your own posts stay").hasSize(1);
    }

    @Test
    void aProfileCountsOnlyThePostsTheVisitorCanOpen() {
        sql.update("INSERT INTO posts (author_id, content, visibility) VALUES (1, 'mates', 'MATES'), (1, 'me', 'PRIVATE')");
        follow(BOB, ANN, "ACTIVE");
        follow(ANN, BOB, "ACTIVE");
        assertThat(annSeenBy(null).stats().postsCount()).isEqualTo(1);
        assertThat(annSeenBy(CARL).stats().postsCount()).isEqualTo(1);
        assertThat(annSeenBy(BOB).stats().postsCount()).isEqualTo(2);
        assertThat(annSeenBy(ANN).stats().postsCount()).isEqualTo(3);
    }

    @Test
    void aProfileSaysWhetherYouAskedToFollowAndMayWrite() {
        follow(CARL, ANN, "PENDING");
        assertThat(annSeenBy(CARL).followRequested()).isTrue();
        assertThat(annSeenBy(CARL).isFollowing()).isFalse();
        assertThat(annSeenBy(BOB).followRequested()).isFalse();
        assertThat(annSeenBy(BOB).canMessage()).isTrue();

        sql.update("UPDATE profiles SET allow_messages = 'MATES' WHERE user_id = 1");
        assertThat(annSeenBy(BOB).canMessage()).isFalse();
        follow(BOB, ANN, "ACTIVE");
        follow(ANN, BOB, "ACTIVE");
        assertThat(annSeenBy(BOB).canMessage()).isTrue();
        sql.update("UPDATE profiles SET allow_messages = 'NOONE' WHERE user_id = 1");
        assertThat(annSeenBy(BOB).canMessage()).isFalse();
    }

    void like(long user, ReactionTargetType type, Long id) {
        ReactionCreateRequest r = new ReactionCreateRequest();
        r.setTargetType(type);
        r.setTargetId(id);
        r.setReactionType(ReactionType.FIRE);
        reactions.toggleReaction(user, r);
    }

    @Test
    void myLikesForAPageComeInOneAnswer() {
        Long c = comment(CARL, null, "one").id(), d = comment(CARL, null, "two").id();
        like(BOB, ReactionTargetType.COMMENT, d);
        like(CARL, ReactionTargetType.COMMENT, c);
        assertThat(reactions.mine(BOB, ReactionTargetType.COMMENT, ReactionType.FIRE, List.of(c, d))).containsExactly(d);
        assertThat(reactions.mine(BOB, ReactionTargetType.POST, ReactionType.FIRE, List.of(1L))).isEmpty();
        assertThat(reactions.mine(BOB, ReactionTargetType.POST, ReactionType.FIRE, List.of())).isEmpty();
    }

    void account(long id, boolean verified, boolean active) {
        when(users.getByUserId(id)).thenReturn(java.util.Optional.of(new UserLookupCache.UserSummary(id, "u" + id, verified, active)));
    }

    List<String> guestFeed(long author) {
        return posts.getUserPostsFeed(author, null, 20, null).posts().stream().map(PostResponse::content).toList();
    }

    @Test
    void guestsReadOnlyEveryonePosts() {
        account(ANN, true, true);
        sql.update("INSERT INTO posts (author_id, content, visibility, status) VALUES (1, 'mates', 'MATES', 'ACTIVE'), "
                + "(1, 'me', 'PRIVATE', 'ACTIVE'), (1, 'gone', 'PUBLIC', 'REMOVED')");   // posts 2 to 4
        assertThat(posts.getPost(1L, null).content()).isEqualTo("hello");
        for (long id = 2; id <= 4; id++) {
            long hidden = id;
            assertThatThrownBy(() -> posts.getPost(hidden, null)).isInstanceOf(ResourceNotFoundException.class);
        }
        assertThat(guestFeed(ANN)).containsExactly("hello");
    }

    @Test
    void guestsReadNothingFromPrivateHiddenOrUnverifiedAccounts() {
        account(ANN, true, true);
        for (String closed : List.of("is_private = TRUE", "profile_visibility = 'MATES'", "profile_visibility = 'PRIVATE'")) {
            sql.update("UPDATE profiles SET is_private = FALSE, profile_visibility = 'PUBLIC' WHERE user_id = 1");
            sql.update("UPDATE profiles SET " + closed + " WHERE user_id = 1");
            assertThatThrownBy(() -> posts.getPost(1L, null)).as(closed).isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> guestFeed(ANN)).as(closed).isInstanceOf(ForbiddenActionException.class);
        }
        sql.update("UPDATE profiles SET is_private = FALSE, profile_visibility = 'PUBLIC' WHERE user_id = 1");
        account(ANN, false, true);
        assertThatThrownBy(() -> posts.getPost(1L, null)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> guestFeed(ANN)).isInstanceOf(ForbiddenActionException.class);
        account(ANN, true, false);
        assertThatThrownBy(() -> posts.getPost(1L, null)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(posts.getPost(1L, BOB).content()).isEqualTo("hello");   // members: as before
    }

    @Test
    void guestsGetTryAgainWhenAccountsCantBeChecked() {
        when(users.getByUserId(ANN)).thenReturn(java.util.Optional.empty());
        assertThatThrownBy(() -> posts.getPost(1L, null)).hasMessageContaining("503");
    }

    @Test
    void searchEnginesMayListAPostOnlyWhenItsAuthorAllowsIt() {
        sql.update("INSERT INTO posts (author_id, content, visibility) VALUES (1, 'mates', 'MATES'), (2, 'bob', 'PUBLIC')");
        sql.update("UPDATE profiles SET search_engines = FALSE WHERE user_id = 2");
        // Straight from the row: author details are cached for 30 seconds across these tests.
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                org.springframework.test.util.ReflectionTestUtils.getField(target(posts), "authorCache"), "invalidateAll");
        assertThat(posts.getPost(1L, ANN).searchEngines()).isTrue();
        assertThat(posts.getPost(2L, ANN).searchEngines()).isFalse();
        assertThat(posts.getPost(3L, ANN).searchEngines()).isFalse();
    }

    static Object target(Object bean) {
        return org.springframework.test.util.AopTestUtils.getUltimateTargetObject(bean);
    }
}
