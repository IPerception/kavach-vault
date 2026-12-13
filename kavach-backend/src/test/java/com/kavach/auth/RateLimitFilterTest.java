package com.kavach.auth;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitFilterTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private int post(RateLimitFilter filter, String uri, String remoteAddr) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        request.setRequestURI(uri);
        request.setRemoteAddr(remoteAddr);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    @Test
    void loginIsLimitedPerAddress() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(objectMapper, 2, 10);

        assertThat(post(filter, "/api/auth/login", "1.1.1.1")).isEqualTo(200);
        assertThat(post(filter, "/api/auth/login", "1.1.1.1")).isEqualTo(200);
        assertThat(post(filter, "/api/auth/login", "1.1.1.1")).isEqualTo(429);
        assertThat(post(filter, "/api/auth/login", "2.2.2.2")).isEqualTo(200);
    }

    @Test
    void tooManyLoginsReturnAProblemDetail() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(objectMapper, 1, 10);
        post(filter, "/api/auth/login", "1.1.1.1");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRequestURI("/api/auth/login");
        request.setRemoteAddr("1.1.1.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString()).contains("\"status\":429").contains("login");
    }

    @Test
    void codeGatedEndpointsShareOneBucketOfTenPerMinute() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(objectMapper, 1000);

        for (int i = 0; i < 4; i++) {
            assertThat(post(filter, "/api/credentials/1/reveal", "1.1.1.1")).isEqualTo(200);
        }
        for (int i = 0; i < 3; i++) {
            assertThat(post(filter, "/api/documents/9/content", "1.1.1.1")).isEqualTo(200);
        }
        for (int i = 0; i < 3; i++) {
            assertThat(post(filter, "/api/documents/9/download", "1.1.1.1")).isEqualTo(200);
        }
        // Eleventh code attempt within the minute, on any of the three endpoints.
        assertThat(post(filter, "/api/documents/9/content", "1.1.1.1")).isEqualTo(429);
        assertThat(post(filter, "/api/credentials/1/reveal", "1.1.1.1")).isEqualTo(429);
        assertThat(post(filter, "/api/documents/9/download", "1.1.1.1")).isEqualTo(429);
        // Another client is unaffected.
        assertThat(post(filter, "/api/documents/9/content", "2.2.2.2")).isEqualTo(200);
    }

    @Test
    void vaultExportSharesTheCodeBucket() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(objectMapper, 1000);

        for (int i = 0; i < 5; i++) {
            assertThat(post(filter, "/api/credentials/export", "1.1.1.1")).isEqualTo(200);
        }
        for (int i = 0; i < 5; i++) {
            assertThat(post(filter, "/api/credentials/1/reveal", "1.1.1.1")).isEqualTo(200);
        }
        assertThat(post(filter, "/api/credentials/export", "1.1.1.1")).isEqualTo(429);
        assertThat(post(filter, "/api/credentials/export", "2.2.2.2")).isEqualTo(200);
    }

    @Test
    void codeBucketMessageNamesTheCodeNotTheLogin() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(objectMapper, 1000, 1);
        post(filter, "/api/documents/9/content", "1.1.1.1");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/documents/9/content");
        request.setRequestURI("/api/documents/9/content");
        request.setRemoteAddr("1.1.1.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getContentAsString()).contains("code attempts").doesNotContain("login");
    }

    @Test
    void restoreAndOtherDocumentRoutesAreNotLimited() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(objectMapper, 1000, 1);

        for (int i = 0; i < 5; i++) {
            assertThat(post(filter, "/api/documents/9/restore", "1.1.1.1")).isEqualTo(200);
            assertThat(post(filter, "/api/documents", "1.1.1.1")).isEqualTo(200);
            assertThat(post(filter, "/api/credentials/1/favourite", "1.1.1.1")).isEqualTo(200);
        }
    }

    @Test
    void getRequestsAndLookalikePathsAreNotLimited() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(objectMapper, 1000, 1);
        MockHttpServletRequest get = new MockHttpServletRequest("GET", "/api/documents/9/content");
        get.setRequestURI("/api/documents/9/content");

        for (int i = 0; i < 5; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(get, response, new MockFilterChain());
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(post(filter, "/api/documents/9/content/extra", "1.1.1.1")).isEqualTo(200);
        }
    }

    @Test
    void idSpellingsThatSpringStillBindsShareTheCodeBucket() throws Exception {
        // "+1" (Long.valueOf), "0x1" (Long.decode) and "%31" all reach the same handler as "1".
        String[] reveals = {"/api/credentials/+1/reveal", "/api/credentials/0x1/reveal",
                "/api/credentials/%31/reveal"};
        for (String uri : reveals) {
            RateLimitFilter filter = new RateLimitFilter(objectMapper, 1000, 2);
            assertThat(post(filter, uri, "1.1.1.1")).isEqualTo(200);
            assertThat(post(filter, uri, "1.1.1.1")).isEqualTo(200);
            assertThat(post(filter, uri, "1.1.1.1")).as(uri).isEqualTo(429);
            assertThat(post(filter, "/api/credentials/1/reveal", "1.1.1.1")).as(uri).isEqualTo(429);
        }
        RateLimitFilter filter = new RateLimitFilter(objectMapper, 1000, 1);
        assertThat(post(filter, "/api/documents/%31/content", "1.1.1.1")).isEqualTo(200);
        assertThat(post(filter, "/api/documents/0x1/download", "1.1.1.1")).isEqualTo(429);
    }
}
