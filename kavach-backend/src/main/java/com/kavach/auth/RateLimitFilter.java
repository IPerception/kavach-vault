package com.kavach.auth;

import tools.jackson.databind.ObjectMapper;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public class RateLimitFilter extends OncePerRequestFilter {

    private static final String LOGIN_PATH = "/api/auth/login";
    // Endpoints gated by a TOTP code: credential reveal, vault export and document open / download.
    // Restore is not here: it takes no code. The id segment is deliberately permissive: Spring
    // binds {id} from "+1", "0x1" and percent-encoded digits as well as plain digits, and a
    // stricter pattern here would let those requests skip the bucket.
    private static final Pattern OTP_PATH = Pattern.compile(
            "^/api/(credentials/([^/]+/reveal|export)|documents/[^/]+/(content|download))$");
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final Duration OTP_WINDOW = Duration.ofMinutes(1);
    static final int DEFAULT_OTP_ATTEMPTS = 10;

    private final int maxAttempts;
    private final int otpAttempts;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final Map<String, Bucket> otpBuckets = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;

    public RateLimitFilter(ObjectMapper objectMapper, int maxAttempts) {
        this(objectMapper, maxAttempts, DEFAULT_OTP_ATTEMPTS);
    }

    public RateLimitFilter(ObjectMapper objectMapper, int maxAttempts, int otpAttempts) {
        this.objectMapper = objectMapper;
        this.maxAttempts = maxAttempts;
        this.otpAttempts = otpAttempts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if ("POST".equalsIgnoreCase(request.getMethod())) {
            String path = decodedPath(request);
            if (LOGIN_PATH.equals(path)) {
                Bucket bucket = buckets.computeIfAbsent(request.getRemoteAddr(),
                        ip -> newBucket(maxAttempts, WINDOW));
                if (!bucket.tryConsume(1)) {
                    writeTooManyRequests(response, "Too many login attempts. Try again in 15 minutes.");
                    return;
                }
            } else if (OTP_PATH.matcher(path).matches()) {
                Bucket bucket = otpBuckets.computeIfAbsent(request.getRemoteAddr(),
                        ip -> newBucket(otpAttempts, OTP_WINDOW));
                if (!bucket.tryConsume(1)) {
                    writeTooManyRequests(response, "Too many code attempts. Try again in a minute.");
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }

    /** The request path as the handler mapping sees it: percent-escapes decoded. */
    private static String decodedPath(HttpServletRequest request) {
        String raw = request.getRequestURI();
        try {
            return UriUtils.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return raw;
        }
    }

    private static Bucket newBucket(int capacity, Duration window) {
        // Refill all tokens at once after the window expires (hard lockout behaviour).
        Bandwidth limit = Bandwidth.builder().capacity(capacity).refillIntervally(capacity, window).build();
        return Bucket.builder().addLimit(limit).build();
    }

    private void writeTooManyRequests(HttpServletResponse response, String detail) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, detail);
        problem.setTitle("Too Many Requests");
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}
