package com.finmates.social.userdata;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/** Service-to-service (finmates-main only), with the shared internal secret. Canonical copy: finmates-main docs/user-data. */
@RestController
public class UserDataController {

    private final UserDataTables data;
    private final byte[] secret;

    public UserDataController(UserDataTables data, @Value("${finmates.internal.shared-secret:}") String secret) {
        this.data = data;
        this.secret = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping(value = "/api/internal/user-data/export", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> export(@RequestHeader(value = "X-Internal-Secret", required = false) String given,
                                         @RequestBody UserDataStore.Person p) {
        if (!allowed(given)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (p.userId() == null) return ResponseEntity.badRequest().build();
        return ResponseEntity.ok(data.export(p));
    }

    /** Can't be undone. Asking again is harmless. */
    @PostMapping("/api/internal/user-data/erase")
    public ResponseEntity<Map<String, Integer>> erase(@RequestHeader(value = "X-Internal-Secret", required = false) String given,
                                                      @RequestBody UserDataStore.Person p) {
        if (!allowed(given)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (p.userId() == null) return ResponseEntity.badRequest().build();
        return ResponseEntity.ok(data.erase(p));
    }

    /** The account's time zone or email changed, or it was closed or reopened. */
    @PostMapping("/api/internal/user-data/account")
    public ResponseEntity<Void> account(@RequestHeader(value = "X-Internal-Secret", required = false) String given,
                                        @RequestBody UserDataStore.AccountChange c) {
        if (!allowed(given)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (c.userId() == null) return ResponseEntity.badRequest().build();
        data.follow(c);
        return ResponseEntity.noContent().build();
    }

    private boolean allowed(String given) {
        return secret.length > 0 && given != null && MessageDigest.isEqual(secret, given.getBytes(StandardCharsets.UTF_8));
    }
}
