package com.finmates.social.post;

import com.finmates.social.client.ShareCardClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A post can carry only its author's own, live card, and never one more private than the post. */
class PostCardTest {

    PostService posts;
    ShareCardClient cards;

    @BeforeEach
    void setUp() {
        posts = new PostService(null, null, null, null, null, null, null, null, null, null);
        cards = mock(ShareCardClient.class);
        ReflectionTestUtils.setField(posts, "shareCards", cards);
        when(cards.card("open1234")).thenReturn(Optional.of(new ShareCardClient.CardInfo("open1234", "TOKEN", "alice", 1L, "PUBLIC", "ETH")));
        when(cards.card("mates123")).thenReturn(Optional.of(new ShareCardClient.CardInfo("mates123", "RETURNS", "alice", 1L, "MATES", "+3%")));
        when(cards.card("gone1234")).thenReturn(Optional.empty());
        when(cards.card("down1234")).thenThrow(new ShareCardClient.Unavailable());
    }

    @Test
    void noCardIsFine() {
        assertThat(posts.checkCard(null, "alice", PostVisibility.PUBLIC)).isNull();
        assertThat(posts.checkCard(" ", "alice", PostVisibility.PUBLIC)).isNull();
    }

    @Test
    void ownLiveCardsAreAccepted() {
        assertThat(posts.checkCard("open1234", "alice", PostVisibility.PUBLIC)).isEqualTo("open1234");
        assertThat(posts.checkCard("open1234", "Alice", PostVisibility.MATES)).isEqualTo("open1234");
        assertThat(posts.checkCard("mates123", "alice", PostVisibility.MATES)).isEqualTo("mates123");
        assertThat(posts.checkCard("mates123", "alice", PostVisibility.PRIVATE)).isEqualTo("mates123");
    }

    @Test
    void someoneElsesOrAGoneCardIsRefused() {
        assertThatThrownBy(() -> posts.checkCard("open1234", "bob", PostVisibility.PUBLIC))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("isn't one of your");
        assertThatThrownBy(() -> posts.checkCard("gone1234", "alice", PostVisibility.PUBLIC))
                .hasMessageContaining("isn't one of your");
    }

    @Test
    void aMatesOnlyCardCantGoInAnEveryonePost() {
        assertThatThrownBy(() -> posts.checkCard("mates123", "alice", PostVisibility.PUBLIC))
                .hasMessageContaining("mates only");
    }

    @Test
    void whenCardsCantBeCheckedThePostWaits() {
        assertThatThrownBy(() -> posts.checkCard("down1234", "alice", PostVisibility.PUBLIC))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
