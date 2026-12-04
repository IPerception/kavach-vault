package com.kavach.auth;

import com.kavach.crypto.SessionKeyStore;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class JwtAuthFilterTest {

    private SecretKey signingKey;
    private JwtService jwtService;
    private SessionKeyStore sessionKeyStore;
    private JwtAuthFilter filter;

    @BeforeEach
    void setUp() {
        signingKey = Jwts.SIG.HS256.key().build();
        jwtService = new JwtService(signingKey);
        sessionKeyStore = new SessionKeyStore();
        filter = new JwtAuthFilter(jwtService, sessionKeyStore);
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void currentSession_authenticatesAndRefreshesWithSameSid() throws Exception {
        sessionKeyStore.startSession(new SecretKeySpec(new byte[32], "AES"));
        String sid = sessionKeyStore.getSessionId();
        MockHttpServletResponse response = run(jwtService.generateToken("alice", sid));

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        String setCookie = response.getHeader("Set-Cookie");
        assertThat(setCookie).startsWith(JwtService.COOKIE_NAME + "=").doesNotContain("Max-Age=0");
        String refreshed = setCookie.substring(JwtService.COOKIE_NAME.length() + 1, setCookie.indexOf(';'));
        assertThat(jwtService.extractSessionId(refreshed)).isEqualTo(sid);
    }

    @Test
    void staleSession_notAuthenticatedNotRefreshedAndCookieCleared() throws Exception {
        sessionKeyStore.startSession(new SecretKeySpec(new byte[32], "AES"));
        String oldToken = jwtService.generateToken("alice", sessionKeyStore.getSessionId());
        sessionKeyStore.clear();
        sessionKeyStore.startSession(new SecretKeySpec(new byte[32], "AES"));

        MockHttpServletResponse response = run(oldToken);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(response.getHeaders("Set-Cookie")).hasSize(1);
        assertThat(response.getHeader("Set-Cookie")).contains("Max-Age=0");
    }

    @Test
    void lockedVault_validSignatureRejected() throws Exception {
        MockHttpServletResponse response = run(jwtService.generateToken("alice", "whatever"));

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(response.getHeader("Set-Cookie")).contains("Max-Age=0");
    }

    @Test
    void tokenWithoutSid_rejected() throws Exception {
        sessionKeyStore.startSession(new SecretKeySpec(new byte[32], "AES"));
        String forged = Jwts.builder().subject("alice").signWith(signingKey, Jwts.SIG.HS256).compact();

        MockHttpServletResponse response = run(forged);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(response.getHeader("Set-Cookie")).contains("Max-Age=0");
    }

    private MockHttpServletResponse run(String token) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(JwtService.COOKIE_NAME, token));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        verify(chain).doFilter(request, response);
        return response;
    }
}
