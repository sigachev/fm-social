package com.finmates.social.activity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Who may read {@code GET /api/internal/activity}: My agent's backend with its own Keycloak service token
 * (client credentials of client {@code fm-agent}), sent as {@code X-Service-Token}. The token must be signed by the
 * realm, not expired, from an allowed client ({@code azp}) and carry the role {@code activity-reader} in the
 * {@code finmates_service_roles} claim. Only the service account has that role, so a user token that went through
 * fm-agent (same azp) is refused. A custom header keeps it away from the resource server's azp guard, which would
 * reject azp=fm-agent on a Bearer token.
 *
 * <p>While rolling out, the shared {@code X-Internal-Secret} is still accepted ({@code finmates.activity.allow-secret},
 * default true) and each use is logged at most hourly, so the switch-off can be checked. Canonical copy: fm-ai-agent
 * {@code docs/service-token/ActivityAccess.java}; keep the copies identical apart from the package line.
 */
@Component
public class ActivityAccess {

    public static final String TOKEN_HEADER = "X-Service-Token";
    public static final String SECRET_HEADER = "X-Internal-Secret";

    public enum Result { TOKEN, SECRET, DENIED }

    private static final Logger log = LoggerFactory.getLogger(ActivityAccess.class);

    private final JwtDecoder decoder;
    private final Set<String> clients;
    private final String claim;
    private final String role;
    private final byte[] secret;
    private final boolean allowSecret;
    private volatile Instant lastSecretLog = Instant.EPOCH;

    @Autowired
    public ActivityAccess(
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri:https://auth.finmates.com/realms/finmates}") String issuer,
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri:https://auth.finmates.com/realms/finmates/protocol/openid-connect/certs}") String jwkSetUri,
            @Value("${finmates.activity.service-token.clients:fm-agent}") String clients,
            @Value("${finmates.activity.service-token.claim:finmates_service_roles}") String claim,
            @Value("${finmates.activity.service-token.role:activity-reader}") String role,
            @Value("${finmates.internal.shared-secret:}") String secret,
            @Value("${finmates.activity.allow-secret:true}") boolean allowSecret) {
        NimbusJwtDecoder d = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
        d.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        this.decoder = d;
        this.clients = Arrays.stream(clients.split(",")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        this.claim = claim;
        this.role = role;
        this.secret = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        this.allowSecret = allowSecret;
    }

    /** For tests: a decoder of your own. */
    public ActivityAccess(JwtDecoder decoder, Set<String> clients, String claim, String role, String secret, boolean allowSecret) {
        this.decoder = decoder;
        this.clients = clients;
        this.claim = claim;
        this.role = role;
        this.secret = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        this.allowSecret = allowSecret;
    }

    /** Blocking (the first call fetches the realm's keys); call it off the event loop in reactive code. */
    public Result check(String token, String givenSecret) {
        if (token != null && !token.isBlank()) {
            return tokenAllowed(token) ? Result.TOKEN : Result.DENIED;
        }
        if (allowSecret && secret.length > 0 && givenSecret != null
                && MessageDigest.isEqual(secret, givenSecret.getBytes(StandardCharsets.UTF_8))) {
            Instant now = Instant.now();
            if (Duration.between(lastSecretLog, now).toHours() >= 1) {
                lastSecretLog = now;
                log.warn("event=activity_read_with_shared_secret (switch the caller to its service token, then set "
                        + "finmates.activity.allow-secret=false)");
            }
            return Result.SECRET;
        }
        return Result.DENIED;
    }

    private boolean tokenAllowed(String token) {
        if (token.length() > 8192) return false;
        try {
            Jwt jwt = decoder.decode(token);
            if (!clients.contains(jwt.getClaimAsString("azp"))) return false;
            List<String> roles = jwt.getClaimAsStringList(claim);
            return roles != null && roles.contains(role);
        } catch (RuntimeException e) { // bad signature, expired, wrong issuer, keys unreachable, wrong claim type
            return false;
        }
    }
}
