package com.finmates.social.search;

import com.finmates.social.access.AudienceService;
import com.finmates.social.block.BlockRepository;
import com.finmates.social.client.UserLookupCache;
import com.finmates.social.client.UserLookupCache.UserSummary;
import com.finmates.social.follow.FollowRepository;
import com.finmates.social.post.Post;
import com.finmates.social.post.PostRepository;
import com.finmates.social.post.PostService;
import com.finmates.social.post.PostVisibility;
import com.finmates.social.profile.Profile;
import com.finmates.social.profile.ProfileInitializationService;
import com.finmates.social.profile.ProfileRepository;
import com.finmates.social.profile.ProfileService;
import com.finmates.social.profile.ProfileVisibility;
import com.finmates.social.profile.SearchVisibility;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SearchServiceTest {

    final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    final FollowRepository follows = mock(FollowRepository.class);
    final BlockRepository blocks = mock(BlockRepository.class);
    final ProfileRepository profileRepo = mock(ProfileRepository.class);
    final UserLookupCache users = mock(UserLookupCache.class);
    final ProfileService profiles = mock(ProfileService.class);
    final ProfileInitializationService init = mock(ProfileInitializationService.class);
    final PostRepository posts = mock(PostRepository.class);
    final PostService postService = mock(PostService.class);
    final SearchService search = new SearchService(jdbc, new AudienceService(follows, blocks, profileRepo),
            users, profiles, init, posts, postService);

    Profile profile(long id, String username, String display) {
        Profile p = new Profile();
        p.setUserId(id);
        p.setUsername(username);
        p.setDisplayName(display);
        p.setBio("Long-term holder");
        when(profileRepo.findById(id)).thenReturn(Optional.of(p));
        when(users.getByUserId(id)).thenReturn(Optional.of(new UserSummary(id, username, true, true)));
        return p;
    }

    void candidates(long... ids) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (long id : ids) rows.add(Map.of("user_id", id, "followers", 3L));
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class))).thenReturn(rows);
    }

    @Test
    void queryIsTrimmedLowercasedAndLosesTheAt() {
        assertThat(SearchService.personQuery("  @Mike ")).isEqualTo("mike");
        assertThat(SearchService.personQuery(" @ ")).isNull();
        assertThat(SearchService.likeEscape("a_b%c\\")).isEqualTo("a\\_b\\%c\\\\");
    }

    @Test
    void dropsBlockedUnverifiedAndInactiveAccounts() {
        profile(1, "mike", "Mike");
        profile(2, "mike2", "Blocked");
        profile(3, "mike3", "Unverified");
        profile(4, "mike4", "Gone");
        when(blocks.existsBlockInEitherDirection(9L, 2L)).thenReturn(true);
        when(users.getByUserId(3L)).thenReturn(Optional.of(new UserSummary(3L, "mike3", false, true)));
        when(users.getByUserId(4L)).thenReturn(Optional.of(new UserSummary(4L, "mike4", true, false)));
        candidates(1, 2, 3, 4);

        var hits = search.people("mike", 9L, 8);

        assertThat(hits).extracting(SearchService.PersonHit::username).containsExactly("mike");
    }

    @Test
    void matesOnlySearchSettingHidesFromEveryoneButMates() {
        profile(1, "mike", "Mike").setSearchVisibility(SearchVisibility.MATES);
        candidates(1);
        when(follows.findAllMateIds(anyLong())).thenReturn(Set.of());
        assertThat(search.people("mike", 9L, 8)).isEmpty();

        when(follows.findAllMateIds(8L)).thenReturn(Set.of(1L));
        assertThat(search.people("mike", 8L, 8)).hasSize(1).first()
                .satisfies(h -> assertThat(h.mate()).isTrue());
    }

    @Test
    void bioOnlyForViewersWhoMaySeeTheProfile_realNameOnlyWhenShown() {
        Profile p = profile(1, "mike", null);
        p.setProfileVisibility(ProfileVisibility.MATES);
        p.setFirstName("Mikhail");
        p.setLastName("Ivanov");
        candidates(1);

        var guest = search.people("mike", null, 8).get(0);
        assertThat(guest.bio()).isNull();
        assertThat(guest.displayName()).isNull();

        p.setShowRealName(true);
        assertThat(search.people("mike", null, 8).get(0).displayName()).isEqualTo("Mikhail Ivanov");
    }

    @Test
    void usesTheUsernameFromFinmatesMainAndFixesTheStoredOne() {
        profile(1, "oldname", "Mike");
        when(users.getByUserId(1L)).thenReturn(Optional.of(new UserSummary(1L, "newname", true, true)));
        candidates(1);

        assertThat(search.people("old", null, 8).get(0).username()).isEqualTo("newname");
        verify(init).setUsername(1L, "newname", true);
    }

    @Test
    void stopsAtTheLimit() {
        long[] ids = LongStream.rangeClosed(1, 10).toArray();
        for (long id : ids) profile(id, "u" + id, null);
        candidates(ids);
        assertThat(search.people("u", null, 3)).hasSize(3);
    }

    Post post(long id, long author, PostVisibility v) {
        Post p = new Post();
        ReflectionTestUtils.setField(p, "id", id);
        p.setAuthorId(author);
        p.setContent("bitcoin");
        p.setVisibility(v);
        return p;
    }

    @Test
    void postsPassTheAudienceCheckAndPage() {
        profile(1, "a", "A");
        profile(2, "b", "B");
        List<Long> ids = List.of(11L, 12L, 13L);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(ids);
        // 12 is mates-only and the guest is nobody's mate: filtered out.
        when(posts.findAllById(ids)).thenReturn(List.of(post(11, 1, PostVisibility.PUBLIC),
                post(12, 2, PostVisibility.MATES), post(13, 2, PostVisibility.PUBLIC)));
        when(postService.toResponse(any())).thenReturn(null);

        var first = search.posts("bitcoin", null, 0, 1);
        assertThat(first.items()).hasSize(1);
        assertThat(first.hasMore()).isTrue();
        var second = search.posts("bitcoin", null, 1, 1);
        assertThat(second.items()).hasSize(1);
        assertThat(second.hasMore()).isFalse();
        verify(postService, never()).toResponse(argThat(p -> p != null && p.getId() == 12L));
    }

    @Test
    void emptyQueryDoesNotHitTheDatabase() {
        assertThat(search.people("  ", null, 8)).isEmpty();
        assertThat(search.posts(" ", null, 0, 10).items()).isEmpty();
        verifyNoInteractions(jdbc);
    }
}
