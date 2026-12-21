package com.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.RiderRepository;
import com.tomato.live.order.DispatchJobRepository;
import com.tomato.live.order.DispatchJobStatus;
import com.tomato.live.order.OrderEventRepository;
import com.tomato.live.payment.WebhookEventRepository;
import com.tomato.live.payment.WebhookSignatureVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Day1ApiIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired WebhookSignatureVerifier signatureVerifier;
    @Autowired DispatchJobRepository dispatchJobRepository;
    @Autowired WebhookEventRepository webhookEventRepository;
    @Autowired OrderEventRepository orderEventRepository;
    @Autowired RiderRepository riderRepository;

    @Test
    void docsAndApiDocsAreAccessibleWithoutAuth() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Tomato Live API"));

        mockMvc.perform(get("/docs"))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    void unauthenticatedCallReturnsUnifiedErrorJson() throws Exception {
        mockMvc.perform(get("/api/orders/ord_missing"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error.status").value(401))
                .andExpect(jsonPath("$.error.path").value("/api/orders/ord_missing"));
    }

    @Test
    void fullDay1HappyAndAdversarialFlow() throws Exception {
        // 1. Provision actors via eval hook
        MvcResult evalRes = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "riders": 2,
                                  "restaurants": 1,
                                  "customers": 1,
                                  "near": {"lat": 12.9716, "lng": 77.5946},
                                  "rider_capacity": 2
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders.length()").value(2))
                .andExpect(jsonPath("$.riders[0].capacity").value(2))
                .andExpect(jsonPath("$.restaurants.length()").value(1))
                .andExpect(jsonPath("$.customers.length()").value(1))
                .andReturn();

        JsonNode actors = objectMapper.readTree(evalRes.getResponse().getContentAsString());
        String riderId = actors.at("/riders/0/id").asText();
        String restaurantId = actors.at("/restaurants/0/id").asText();
        String restaurantToken = actors.at("/restaurants/0/token").asText();
        String customerToken = actors.at("/customers/0/token").asText();

        // Confirm eval riders start OFFLINE until first GPS ping
        assertFalse(riderRepository.findById(riderId).orElseThrow().isOnline());

        // 2. Missing Idempotency-Key -> 400
        String orderBody = """
                {
                  "restaurant_id": "%s",
                  "items": [{"name": "Paneer Tikka", "quantity": 2, "price": 150.00}],
                  "total": 300.00
                }
                """.formatted(restaurantId);

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MISSING_HEADER"));

        // 3. Create order with Idempotency-Key -> 201
        MvcResult createdRes = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", "idem-day1-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(300.00))
                .andReturn();

        String orderId = objectMapper.readTree(createdRes.getResponse().getContentAsString()).get("id").asText();

        // 4. Replay exact same key & payload -> same order ID, replayed header, zero duplicates
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", "idem-day1-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(orderId));

        // 5. Reuse same key with DIFFERENT payload -> 422
        String differentBody = """
                {
                  "restaurant_id": "%s",
                  "total": 450.00
                }
                """.formatted(restaurantId);
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", "idem-day1-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(differentBody))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSED"));

        // 6. Reject manual PLACED -> ACCEPTED before payment (M6) and PLACED -> READY (M2)
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REQUIRED"));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVALID_STATE_TRANSITION"));

        // 7. Forged & stale webhooks rejected -> 401
        String webhookJson = """
                { "id": "evt_pay_001", "type": "payment.succeeded", "data": { "order_id": "%s", "amount": 300.0 } }
                """.formatted(orderId);
        byte[] webhookRaw = webhookJson.getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", "t=" + Instant.now().getEpochSecond() + ",v1=" + "a".repeat(64))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookRaw))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_SIGNATURE"));

        String staleSig = signatureVerifier.computeSignatureHeader(Instant.now().getEpochSecond() - 600, webhookRaw);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", staleSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookRaw))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("WEBHOOK_REPLAY_EXPIRED"));

        // 8. Valid signed webhook -> PLACED -> ACCEPTED
        String validSig = signatureVerifier.computeSignatureHeader(Instant.now().getEpochSecond(), webhookRaw);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookRaw))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("processed"))
                .andExpect(jsonPath("$.order_status").value("ACCEPTED"));

        // 9. Duplicate webhook event_id -> idempotent 200 already_processed
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookRaw))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("already_processed"));

        assertTrue(webhookEventRepository.existsByEventId("evt_pay_001"));

        // 10. Restaurant marks ACCEPTED -> READY; transactional outbox job created!
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));

        var job = dispatchJobRepository.findByOrderId(orderId).orElseThrow();
        assertEquals(DispatchJobStatus.PENDING, job.getStatus());

        // 11. GET /api/orders/:id returns id, status, total
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId))
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.total").value(300.00));

        // Audit timeline recorded PLACED -> ACCEPTED -> READY
        assertEquals(3, orderEventRepository.findByOrderIdOrderByCreatedAtAsc(orderId).size());
    }
}
