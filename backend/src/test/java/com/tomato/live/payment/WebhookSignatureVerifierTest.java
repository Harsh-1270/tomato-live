package com.tomato.live.payment;

import com.tomato.live.common.AppProperties;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WebhookSignatureVerifierTest {

    private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000L);
    private static final String SECRET = "whsec_aiopen_r2_test";

    private WebhookSignatureVerifier verifier() {
        AppProperties props = new AppProperties(
                new AppProperties.Jwt("01234567890123456789012345678901", 60),
                new AppProperties.Payment(SECRET, 300),
                new AppProperties.Eval(true),
                new AppProperties.Cors(List.of("*")),
                new AppProperties.Dispatch(3.0, 20, 30, false, 500, 20, 10, 1.5, 2.0),
                new AppProperties.Location(60, 10000, 20000),
                new AppProperties.RateLimit(true, 10.0, 20, 30.0, 60, 60.0, 120),
                new AppProperties.Ai("gemini", "", "gemini-2.5-flash", "https://api.groq.com/openai/v1", "", "llama-3.3-70b-versatile", 5),
                new AppProperties.Admin("", "", "Admin")
        );
        return new WebhookSignatureVerifier(props, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void acceptsValidSignatureOverRawBytes() {
        WebhookSignatureVerifier v = verifier();
        // Deliberate whitespace proves raw bytes are signed verbatim
        byte[] raw = "{ \"id\" : \"evt_1\", \"type\": \"payment.succeeded\" }".getBytes(StandardCharsets.UTF_8);
        String header = v.computeSignatureHeader(NOW.getEpochSecond(), raw);
        assertDoesNotThrow(() -> v.verify(header, raw));
    }

    @Test
    void rejectsTamperedBody() {
        WebhookSignatureVerifier v = verifier();
        byte[] original = "{\"id\":\"evt_1\",\"data\":{\"amount\":100}}".getBytes(StandardCharsets.UTF_8);
        byte[] tampered = "{\"id\":\"evt_1\",\"data\":{\"amount\":1}}".getBytes(StandardCharsets.UTF_8);
        String header = v.computeSignatureHeader(NOW.getEpochSecond(), original);

        ApiException ex = assertThrows(ApiException.class, () -> v.verify(header, tampered));
        assertEquals(ErrorCode.INVALID_SIGNATURE, ex.getCode());
    }

    @Test
    void rejectsWrongSecretAndMissingHeader() {
        WebhookSignatureVerifier v = verifier();
        byte[] raw = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);

        ApiException missing = assertThrows(ApiException.class, () -> v.verify(null, raw));
        assertEquals(ErrorCode.INVALID_SIGNATURE, missing.getCode());

        AppProperties wrongProps = new AppProperties(
                new AppProperties.Jwt("01234567890123456789012345678901", 60),
                new AppProperties.Payment("whsec_wrong", 300),
                new AppProperties.Eval(true),
                new AppProperties.Cors(List.of("*")),
                new AppProperties.Dispatch(3.0, 20, 30, false, 500, 20, 10, 1.5, 2.0),
                new AppProperties.Location(60, 10000, 20000),
                new AppProperties.RateLimit(true, 10.0, 20, 30.0, 60, 60.0, 120),
                new AppProperties.Ai("gemini", "", "gemini-2.5-flash", "https://api.groq.com/openai/v1", "", "llama-3.3-70b-versatile", 5),
                new AppProperties.Admin("", "", "Admin")
        );
        String forged = new WebhookSignatureVerifier(wrongProps, Clock.fixed(NOW, ZoneOffset.UTC))
                .computeSignatureHeader(NOW.getEpochSecond(), raw);

        ApiException ex = assertThrows(ApiException.class, () -> v.verify(forged, raw));
        assertEquals(ErrorCode.INVALID_SIGNATURE, ex.getCode());
    }

    @Test
    void rejectsReplayedStaleAndFarFutureTimestamps() {
        WebhookSignatureVerifier v = verifier();
        byte[] raw = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);

        String stale = v.computeSignatureHeader(NOW.getEpochSecond() - 301, raw);
        ApiException staleEx = assertThrows(ApiException.class, () -> v.verify(stale, raw));
        assertEquals(ErrorCode.WEBHOOK_REPLAY_EXPIRED, staleEx.getCode());

        String future = v.computeSignatureHeader(NOW.getEpochSecond() + 301, raw);
        ApiException futureEx = assertThrows(ApiException.class, () -> v.verify(future, raw));
        assertEquals(ErrorCode.WEBHOOK_REPLAY_EXPIRED, futureEx.getCode());
    }
}
