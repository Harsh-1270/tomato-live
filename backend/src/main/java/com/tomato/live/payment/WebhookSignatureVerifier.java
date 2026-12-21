package com.tomato.live.payment;

import com.tomato.live.common.AppProperties;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Verifies X-Signature header in format:
 *   t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>
 * Uses raw bytes, a replay tolerance window, and constant-time comparison.
 */
@Component
public class WebhookSignatureVerifier {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final HexFormat HEX = HexFormat.of();

    private final byte[] secretBytes;
    private final long toleranceSeconds;
    private final Clock clock;

    public WebhookSignatureVerifier(AppProperties properties, Clock clock) {
        String secret = properties.payment().webhookSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("app.payment.webhook-secret must be configured");
        }
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        this.toleranceSeconds = properties.payment().replayToleranceSeconds();
        this.clock = clock;
    }

    public void verify(String signatureHeader, byte[] rawBody) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new ApiException(ErrorCode.INVALID_SIGNATURE, "Missing X-Signature header");
        }
        if (rawBody == null) {
            throw new ApiException(ErrorCode.INVALID_SIGNATURE, "Missing webhook payload body");
        }

        Long timestamp = null;
        String receivedSig = null;

        for (String part : signatureHeader.split(",")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = trimmed.substring(0, eq).trim();
            String v = trimmed.substring(eq + 1).trim();
            if ("t".equals(k)) {
                try {
                    timestamp = Long.parseLong(v);
                } catch (NumberFormatException ex) {
                    throw new ApiException(ErrorCode.INVALID_SIGNATURE, "Invalid timestamp in X-Signature header");
                }
            } else if ("v1".equals(k)) {
                receivedSig = v.toLowerCase(Locale.ROOT);
            }
        }

        if (timestamp == null || receivedSig == null || receivedSig.length() != 64) {
            throw new ApiException(ErrorCode.INVALID_SIGNATURE, "Malformed X-Signature header");
        }

        long nowUnix = Instant.now(clock).getEpochSecond();
        if (Math.abs(nowUnix - timestamp) > toleranceSeconds) {
            throw new ApiException(ErrorCode.WEBHOOK_REPLAY_EXPIRED, "Webhook timestamp is outside the replay tolerance window");
        }

        byte[] expectedBytes = computeHmac(timestamp, rawBody);
        byte[] receivedBytes;
        try {
            receivedBytes = HEX.parseHex(receivedSig);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(ErrorCode.INVALID_SIGNATURE, "Signature hex is invalid");
        }

        // Constant-time comparison blocks timing attacks
        if (!MessageDigest.isEqual(expectedBytes, receivedBytes)) {
            throw new ApiException(ErrorCode.INVALID_SIGNATURE, "Webhook signature verification failed");
        }
    }

    public String computeSignatureHeader(long timestampUnix, byte[] rawBody) {
        return "t=" + timestampUnix + ",v1=" + HEX.formatHex(computeHmac(timestampUnix, rawBody));
    }

    private byte[] computeHmac(long timestampUnix, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secretBytes, HMAC_SHA256));
            mac.update((timestampUnix + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(rawBody);
            return mac.doFinal();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 calculation failed", ex);
        }
    }
}
