package com.tomato.live.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.IdGenerator;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;

@Service
public class PaymentWebhookService {

    public record WebhookPayload(String id, String type, WebhookData data) {}
    public record WebhookData(String orderId, BigDecimal amount) {}
    public record WebhookResult(String status, String eventId, String orderId, String orderStatus) {}

    private final WebhookSignatureVerifier signatureVerifier;
    private final WebhookEventRepository webhookEventRepository;
    private final OrderService orderService;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TransactionTemplate requiresNewTx;

    public PaymentWebhookService(
            WebhookSignatureVerifier signatureVerifier,
            WebhookEventRepository webhookEventRepository,
            OrderService orderService,
            ObjectMapper objectMapper,
            Clock clock,
            PlatformTransactionManager txManager
    ) {
        this.signatureVerifier = signatureVerifier;
        this.webhookEventRepository = webhookEventRepository;
        this.orderService = orderService;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.requiresNewTx = new TransactionTemplate(txManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public WebhookResult handleWebhook(String signatureHeader, byte[] rawBody) {
        // 1. Verify HMAC-SHA256 + replay window against exact raw HTTP bytes
        signatureVerifier.verify(signatureHeader, rawBody);

        // 2. Parse verified payload
        WebhookPayload payload = parsePayload(rawBody);
        validatePayload(payload);

        // 3. Fast idempotency check
        if (webhookEventRepository.existsByEventId(payload.id())) {
            return new WebhookResult("already_processed", payload.id(), payload.data().orderId(), null);
        }

        String payloadHash = OrderService.sha256Hex(new String(rawBody, StandardCharsets.UTF_8));
        Instant now = Instant.now(clock);

        try {
            return requiresNewTx.execute(tx -> processVerifiedEvent(payload, payloadHash, now));
        } catch (DataIntegrityViolationException ex) {
            // Concurrent delivery of the exact same webhook event ID
            return new WebhookResult("already_processed", payload.id(), payload.data().orderId(), null);
        }
    }

    private WebhookResult processVerifiedEvent(WebhookPayload payload, String payloadHash, Instant now) {
        String eventType = payload.type();
        String orderId = payload.data().orderId();
        BigDecimal amount = payload.data().amount();

        if ("payment.succeeded".equals(eventType)) {
            if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "payment.succeeded requires a positive data.amount");
            }
            // Record event FIRST so UNIQUE(event_id) guards concurrent duplicates before mutating order
            webhookEventRepository.saveAndFlush(new WebhookEvent(
                    IdGenerator.next("whe"),
                    payload.id(),
                    eventType,
                    orderId,
                    payloadHash,
                    amount,
                    "PROCESSED",
                    now
            ));
            Order accepted = orderService.acceptPaidOrder(orderId, payload.id(), amount, now);
            return new WebhookResult("processed", payload.id(), accepted.getId(), accepted.getStatus().name());
        }

        // Record unsupported/informational event types idempotently without mutating order
        webhookEventRepository.saveAndFlush(new WebhookEvent(
                IdGenerator.next("whe"),
                payload.id(),
                eventType,
                orderId,
                payloadHash,
                amount,
                "IGNORED",
                now
        ));
        return new WebhookResult("ignored", payload.id(), orderId, null);
    }

    private WebhookPayload parsePayload(byte[] rawBody) {
        try {
            return objectMapper.readValue(rawBody, WebhookPayload.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.MALFORMED_JSON, "Invalid payment webhook JSON payload");
        }
    }

    private void validatePayload(WebhookPayload payload) {
        if (payload == null || payload.id() == null || payload.id().isBlank() || payload.id().length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Webhook id is required (1-128 chars)");
        }
        if (payload.type() == null || payload.type().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Webhook type is required");
        }
        if (payload.data() == null || payload.data().orderId() == null || payload.data().orderId().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Webhook data.order_id is required");
        }
    }
}
