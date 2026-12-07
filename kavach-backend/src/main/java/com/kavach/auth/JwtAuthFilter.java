package com.kavach.auth;

import com.kavach.crypto.SessionKeyStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtService jwtService;

    private final SessionKeyStore sessionKeyStore;

    public JwtAuthFilter(JwtService jwtService, SessionKeyStore sessionKeyStore) {
        this.jwtService = jwtService;
        this.sessionKeyStore = sessionKeyStore;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String token = extractTokenFromCookies(request);
        if (token != null && jwtService.isTokenValid(token)) {
            // The token must belong to the current unlock. Lock, logout and restart drop the
            // session id, and a new login replaces it (Kavach is single-user with one active
            // unlock, so tokens from earlier logins, e.g. another browser profile, die).
            String sid = jwtService.extractSessionId(token);
            if (!sessionKeyStore.isCurrentSession(sid)) {
                response.addHeader("Set-Cookie", jwtService.createClearCookie().toString());
                chain.doFilter(request, response);
                return;
            }
            String username = jwtService.extractUsername(token);
            var auth = new UsernamePasswordAuthenticationToken(
                    username, null, Collections.emptyList());
            auth.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(auth);
            // Sliding window: reissue cookie on every valid request so the session
            // only expires after 10 minutes of true inactivity, not 10 min from login.
            String refreshed = jwtService.generateToken(username, sid);
            response.addHeader("Set-Cookie", jwtService.createJwtCookie(refreshed).toString());
        }
        chain.doFilter(request, response);
    }

    private String extractTokenFromCookies(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        // Only this profile's own cookie is read, and only it is ever cleared above.
        return Arrays.stream(cookies)
                .filter(c -> jwtService.cookieName().equals(c.getName()))
                .map(Cookie::getValue)
                .findFirst()
                .orElse(null);
    }
}
