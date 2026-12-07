package com.kavach.auth;

import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseCookie;

import javax.crypto.SecretKey;

import static org.assertj.core.api.Assertions.assertThat;

class JwtServiceTest {

    private JwtService jwtService;
    private SecretKey testKey;

    @BeforeEach
    void setUp() {
        testKey = Jwts.SIG.HS256.key().build();
        jwtService = new JwtService(testKey);
    }

    @Test
    void generateToken_containsSubjectUsername() {
        String token = jwtService.generateToken("alice", "sid-1");
        assertThat(jwtService.extractUsername(token)).isEqualTo("alice");
    }

    @Test
    void generateToken_containsSessionId() {
        String token = jwtService.generateToken("alice", "sid-1");
        assertThat(jwtService.extractSessionId(token)).isEqualTo("sid-1");
    }

    @Test
    void extractSessionId_tokenWithoutSid_returnsNull() {
        SecretKey key = Jwts.SIG.HS256.key().build();
        JwtService service = new JwtService(key);
        String token = Jwts.builder().subject("alice").signWith(key, Jwts.SIG.HS256).compact();
        assertThat(service.extractSessionId(token)).isNull();
    }

    @Test
    void isTokenValid_withFreshToken_returnsTrue() {
        String token = jwtService.generateToken("alice", "sid-1");
        assertThat(jwtService.isTokenValid(token)).isTrue();
    }

    @Test
    void isTokenValid_withTamperedSignature_returnsFalse() {
        String token = jwtService.generateToken("alice", "sid-1");
        String tampered = token.substring(0, token.length() - 4) + "XXXX";
        assertThat(jwtService.isTokenValid(tampered)).isFalse();
    }

    @Test
    void isTokenValid_withGarbage_returnsFalse() {
        assertThat(jwtService.isTokenValid("not.a.jwt")).isFalse();
    }

    @Test
    void createJwtCookie_isHttpOnly() {
        ResponseCookie cookie = jwtService.createJwtCookie(jwtService.generateToken("alice", "sid-1"));
        assertThat(cookie.isHttpOnly()).isTrue();
    }

    @Test
    void createJwtCookie_hasSameSiteStrict() {
        ResponseCookie cookie = jwtService.createJwtCookie(jwtService.generateToken("alice", "sid-1"));
        assertThat(cookie.getSameSite()).isEqualTo("Strict");
    }

    @Test
    void createJwtCookie_hasCorrectName() {
        ResponseCookie cookie = jwtService.createJwtCookie(jwtService.generateToken("alice", "sid-1"));
        assertThat(cookie.getName()).isEqualTo(JwtService.COOKIE_NAME);
    }

    @Test
    void createClearCookie_hasMaxAgeZeroAndEmptyValue() {
        ResponseCookie cookie = jwtService.createClearCookie();
        assertThat(cookie.getMaxAge().isZero()).isTrue();
        assertThat(cookie.getValue()).isEmpty();
        assertThat(cookie.getName()).isEqualTo(JwtService.COOKIE_NAME);
    }

    @Test
    void cookieName_blankProfileKeepsTheDefault() {
        assertThat(jwtService.cookieName()).isEqualTo("kavach-token");
        assertThat(new JwtService(testKey, "").cookieName()).isEqualTo("kavach-token");
        assertThat(new JwtService(testKey, "  ").cookieName()).isEqualTo("kavach-token");
        assertThat(new JwtService(testKey, null).cookieName()).isEqualTo("kavach-token");
    }

    @Test
    void cookieName_profileIsLowerCasedAndAppended() {
        JwtService anita = new JwtService(testKey, "Anita");

        assertThat(anita.cookieName()).isEqualTo("kavach-token-anita");
        assertThat(anita.createJwtCookie(anita.generateToken("alice", "sid-1")).getName())
                .isEqualTo("kavach-token-anita");
        assertThat(anita.createClearCookie().getName()).isEqualTo("kavach-token-anita");
    }
}
