package com.finmates.social.activity;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityAccessTest {

    static Jwt jwt(Map<String, Object> claims) {
        Jwt.Builder b = Jwt.withTokenValue("t").header("alg", "RS256").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
        claims.forEach(b::claim);
        return b.build();
    }

    static ActivityAccess with(Jwt token, boolean allowSecret) {
        JwtDecoder decoder = value -> {
            if (token == null) throw new JwtException("bad");
            return token;
        };
        return new ActivityAccess(decoder, Set.of("fm-agent"), "finmates_service_roles", "activity-reader", "s3cret", allowSecret);
    }

    @Test
    void theAgentServiceAccountWithTheRoleIsAllowed() {
        var a = with(jwt(Map.of("azp", "fm-agent", "finmates_service_roles", List.of("activity-reader"))), false);
        assertThat(a.check("token", null)).isEqualTo(ActivityAccess.Result.TOKEN);
    }

    @Test
    void aUserTokenFromTheSameClientIsRefused() {
        var a = with(jwt(Map.of("azp", "fm-agent", "sub", "user-1")), true);
        assertThat(a.check("token", "s3cret")).isEqualTo(ActivityAccess.Result.DENIED); // a token never falls back
    }

    @Test
    void anotherClientOrABadTokenIsRefused() {
        assertThat(with(jwt(Map.of("azp", "finmates-app", "finmates_service_roles", List.of("activity-reader"))), true)
                .check("token", null)).isEqualTo(ActivityAccess.Result.DENIED);
        assertThat(with(null, true).check("token", null)).isEqualTo(ActivityAccess.Result.DENIED);
        assertThat(with(null, true).check("x".repeat(9000), null)).isEqualTo(ActivityAccess.Result.DENIED);
    }

    @Test
    void theSharedSecretWorksOnlyWhileAllowed() {
        assertThat(with(null, true).check(null, "s3cret")).isEqualTo(ActivityAccess.Result.SECRET);
        assertThat(with(null, true).check(null, "wrong")).isEqualTo(ActivityAccess.Result.DENIED);
        assertThat(with(null, false).check(null, "s3cret")).isEqualTo(ActivityAccess.Result.DENIED);
        assertThat(with(null, true).check(null, null)).isEqualTo(ActivityAccess.Result.DENIED);
    }

    @Test
    void springCanCreateIt() {
        // The class has two constructors; without @Autowired on the right one the service fails to start.
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(ActivityAccess.class)) {
            assertThat(ctx.getBean(ActivityAccess.class)).isNotNull();
        }
    }
}
