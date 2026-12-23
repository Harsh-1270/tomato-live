package com.tomato.live.common.security;

import com.tomato.live.auth.Role;
import com.tomato.live.common.AppProperties;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class JwtServiceTest {

    private AppProperties props(long ttlMinutes) {
        return new AppProperties(
                new AppProperties.Jwt("01234567890123456789012345678901_extra", ttlMinutes),
                new AppProperties.Payment("whsec_test", 300),
                new AppProperties.Eval(true),
                new AppProperties.Cors(List.of("*")),
                new AppProperties.Dispatch(3.0, 20, 30, false, 500, 20, 10, 1.5, 2.0),
                new AppProperties.Location(60, 10000, 20000),
                new AppProperties.RateLimit(true, 10.0, 20, 30.0, 60, 60.0, 120),
                new AppProperties.Ai("gemini", "", "gemini-2.5-flash", "https://api.groq.com/openai/v1", "", "llama-3.3-70b-versatile", 5),
                new AppProperties.Admin("", "", "Admin")
        );
    }

    @Test
    void issuesAndParsesValidToken() {
        Instant now = Instant.parse("2026-12-21T15:00:00Z");
        JwtService svc = new JwtService(props(60), Clock.fixed(now, ZoneOffset.UTC));
        String token = svc.issueToken("rid_abc", Role.RIDER);
        Optional<JwtPrincipal> parsed = svc.parseToken(token);
        assertTrue(parsed.isPresent());
        assertEquals("rid_abc", parsed.get().actorId());
        assertEquals(Role.RIDER, parsed.get().role());
    }

    @Test
    void rejectsExpiredAndTamperedTokens() {
        Instant start = Instant.parse("2026-12-21T15:00:00Z");
        JwtService issuer = new JwtService(props(5), Clock.fixed(start, ZoneOffset.UTC));
        String token = issuer.issueToken("cus_1", Role.CUSTOMER);

        JwtService later = new JwtService(props(5), Clock.fixed(start.plus(Duration.ofMinutes(6)), ZoneOffset.UTC));
        assertTrue(later.parseToken(token).isEmpty());
        assertTrue(issuer.parseToken(token + "tamper").isEmpty());
    }
}
