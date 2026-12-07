package com.kavach.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Locale;

@Service
public class JwtService {

    /** Cookie name when no profile is set; with a profile it is "kavach-token-" + the lower-cased name. */
    public static final String COOKIE_NAME = "kavach-token";
    private static final Duration TOKEN_EXPIRY = Duration.ofMinutes(10);

    static final String SESSION_CLAIM = "sid";

    private final SecretKey signingKey;
    private final String cookieName;

    public JwtService(SecretKey jwtSigningKey) {
        this(jwtSigningKey, "");
    }

    /**
     * Profiles run as separate servers on localhost ports, but cookies ignore ports: a shared
     * cookie name would let one profile overwrite or clear another profile's token. Each
     * profile therefore gets its own name.
     */
    @Autowired
    public JwtService(SecretKey jwtSigningKey, @Value("${kavach.profile:}") String profile) {
        this.signingKey = jwtSigningKey;
        this.cookieName = profile == null || profile.isBlank()
                ? COOKIE_NAME
                : COOKIE_NAME + "-" + profile.strip().toLowerCase(Locale.ROOT);
    }

    public String cookieName() {
        return cookieName;
    }

    public String generateToken(String username, String sessionId) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(username)
                .claim(SESSION_CLAIM, sessionId)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(TOKEN_EXPIRY)))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }

    public String extractUsername(String token) {
        return parseClaims(token).getSubject();
    }

    /** Returns the per-unlock session id, or null if the token has none. */
    public String extractSessionId(String token) {
        return parseClaims(token).get(SESSION_CLAIM, String.class);
    }

    public boolean isTokenValid(String token) {
        try {
            parseClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }

    public ResponseCookie createJwtCookie(String token) {
        return ResponseCookie.from(cookieName, token)
                .httpOnly(true)
                .sameSite("Strict")
                .secure(true)
                .path("/")
                .maxAge(TOKEN_EXPIRY)
                .build();
    }

    public ResponseCookie createClearCookie() {
        return ResponseCookie.from(cookieName, "")
                .httpOnly(true)
                .sameSite("Strict")
                .secure(true)
                .path("/")
                .maxAge(Duration.ZERO)
                .build();
    }

    private Claims parseClaims(String token) {
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
