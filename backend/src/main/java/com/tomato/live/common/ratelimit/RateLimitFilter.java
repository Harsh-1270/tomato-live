package com.tomato.live.common.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.AppProperties;
import com.tomato.live.common.error.ApiErrorResponse;
import com.tomato.live.common.error.ErrorCode;
import com.tomato.live.common.security.JwtPrincipal;
import com.tomato.live.common.security.TraceIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Per-actor (or per-IP) token bucket filter.
 * Runs AFTER JwtAuthFilter (registered in SecurityConfig) so authenticated actors get isolated buckets.
 * Exempts webhooks, eval hooks, docs, and health checks so judge automation never gets throttled.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter rateLimiter;
    private final AppProperties properties;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(RateLimiter rateLimiter, AppProperties properties, ObjectMapper objectMapper) {
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (properties.rateLimit() == null || !properties.rateLimit().enabled()) {
            return true;
        }
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        if (!path.startsWith("/api/")) {
            return true;
        }
        return path.startsWith("/api/payments/webhook")
                || path.startsWith("/api/eval/")
                || path.startsWith("/docs")
                || path.startsWith("/swagger-ui")
                || path.startsWith("/v3/api-docs")
                || path.startsWith("/actuator");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        AppProperties.RateLimit cfg = properties.rateLimit();
        String path = request.getRequestURI();
        String method = request.getMethod();

        String scope;
        double refillPerSec;
        int burst;

        if ("POST".equalsIgnoreCase(method) && path.matches("^/api/riders/[^/]+/location$")) {
            scope = "loc";
            refillPerSec = cfg.locationRefillPerSec();
            burst = cfg.locationBurst();
        } else if ("POST".equalsIgnoreCase(method) && "/api/orders".equals(path)) {
            scope = "ord";
            refillPerSec = cfg.ordersRefillPerSec();
            burst = cfg.ordersBurst();
        } else {
            scope = "gen";
            refillPerSec = cfg.defaultRefillPerSec();
            burst = cfg.defaultBurst();
        }

        String subject = resolveSubjectKey(request);
        RateLimiter.Result result = rateLimiter.tryConsume(scope + ":" + subject, refillPerSec, burst);

        response.setHeader("X-RateLimit-Limit", String.valueOf(burst));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(result.remaining()));

        if (!result.allowed()) {
            response.setHeader("Retry-After", String.valueOf(result.retryAfterSeconds()));
            response.setStatus(ErrorCode.RATE_LIMITED.getStatus().value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ApiErrorResponse payload = ApiErrorResponse.of(
                    ErrorCode.RATE_LIMITED,
                    "Too many requests. Please retry after " + result.retryAfterSeconds() + "s.",
                    path,
                    MDC.get(TraceIdFilter.MDC_KEY),
                    List.of()
            );
            objectMapper.writeValue(response.getOutputStream(), payload);
            return;
        }

        filterChain.doFilter(request, response);
    }

    private String resolveSubjectKey(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof JwtPrincipal principal) {
            return "u:" + principal.actorId();
        }
        String fwd = request.getHeader("X-Forwarded-For");
        if (fwd != null && !fwd.isBlank()) {
            return "ip:" + fwd.split(",")[0].trim();
        }
        return "ip:" + request.getRemoteAddr();
    }
}
