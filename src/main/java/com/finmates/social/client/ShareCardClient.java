package com.finmates.social.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Optional;

/**
 * fm-messaging's share cards (X-Internal-Secret): who owns a card and who may see it, checked before a card is attached
 * to a post. Empty = no such card (missing, revoked or private); an outage throws, so a post is never saved unchecked.
 */
@Slf4j
@Component
public class ShareCardClient {

    /** visibility PUBLIC or MATES. */
    public record CardInfo(String code, String kind, String ownerUsername, Long ownerUserId, String visibility, String label) {}

    public static class Unavailable extends RuntimeException {
        public Unavailable() {
            super("Cards can't be checked right now");
        }
    }

    private final RestClient client;

    public ShareCardClient(@Value("${finmates.services.messaging-url:http://messaging}") String url,
                           @Value("${finmates.internal.shared-secret:}") String secret) {
        var f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout((int) Duration.ofSeconds(3).toMillis());
        f.setReadTimeout((int) Duration.ofSeconds(5).toMillis());
        this.client = RestClient.builder().baseUrl(url).requestFactory(f).defaultHeader("X-Internal-Secret", secret).build();
    }

    public Optional<CardInfo> card(String code) {
        try {
            return Optional.ofNullable(client.get().uri("/api/internal/share-cards/{c}", code).retrieve().body(CardInfo.class));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (Exception e) {
            log.warn("event=share_card_check_failed error={}", e.toString());
            throw new Unavailable();
        }
    }
}
