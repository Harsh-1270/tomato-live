package com.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Role;
import com.tomato.live.common.security.JwtService;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.location.InMemoryLocationStore;
import com.tomato.live.payment.WebhookSignatureVerifier;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Day3TrackingSupportOpsIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired InMemoryLocationStore locationStore;
    @Autowired DispatchService dispatchService;
    @Autowired DispatchOfferRepository offerRepository;
    @Autowired WebhookSignatureVerifier signatureVerifier;
    @Autowired JwtService jwtService;

    @BeforeEach
    void resetState() {
        locationStore.reset();
    }

    private JsonNode seedActors(int riders, int restaurants, int customers) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"riders":%d,"restaurants":%d,"customers":%d,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}
                                """.formatted(riders, restaurants, customers)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }

    private String placePayReady(String cusTok, String rstId, String rstTok) throws Exception {
        MvcResult c = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + cusTok)
                        .header("Idempotency-Key", "d3-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"restaurant_id":"%s","total":280.00,"drop_lat":12.9900,"drop_lng":77.6100}
                                """.formatted(rstId)))
                .andExpect(status().isCreated())
                .andReturn();
        String orderId = objectMapper.readTree(c.getResponse().getContentAsString()).get("id").asText();

        String wh = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":280.00}}";
        byte[] raw = wh.getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", signatureVerifier.computeSignatureHeader(Instant.now().getEpochSecond(), raw))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(raw))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + rstTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isOk());
        return orderId;
    }

    @Test
    void sseTrackingReturnsImmediateSnapshotAndLiveEtaOnOrderGet() throws Exception {
        JsonNode actors = seedActors(1, 1, 1);
        String rid = actors.at("/riders/0/id").asText();
        String ridTok = actors.at("/riders/0/token").asText();
        String rstId = actors.at("/restaurants/0/id").asText();
        String rstTok = actors.at("/restaurants/0/token").asText();
        String cusTok = actors.at("/customers/0/token").asText();

        mockMvc.perform(post("/api/riders/" + rid + "/location")
                        .header("Authorization", "Bearer " + ridTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.9718,\"lng\":77.5948,\"speed_mps\":6.0}"))
                .andExpect(status().isOk());

        String orderId = placePayReady(cusTok, rstId, rstTok);
        assertTrue(dispatchService.processJobByOrderId(orderId));
        String offerId = offerRepository.findByOrderIdOrderByCreatedAtDesc(orderId).get(0).getId();

        mockMvc.perform(post("/api/riders/" + rid + "/offers/" + offerId + "/accept")
                        .header("Authorization", "Bearer " + ridTok))
                .andExpect(status().isOk());

        // GET /api/orders/:id now carries live dynamic eta_seconds > 0
        MvcResult getRes = mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", "Bearer " + cusTok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eta_seconds").isNumber())
                .andReturn();
        assertTrue(objectMapper.readTree(getRes.getResponse().getContentAsString()).get("eta_seconds").asInt() > 0);

        // SSE /track starts async stream with X-Accel-Buffering: no and sends immediate snapshot
        MvcResult sseRes = mockMvc.perform(get("/api/orders/" + orderId + "/track")
                        .header("Authorization", "Bearer " + cusTok))
                .andExpect(request().asyncStarted())
                .andExpect(header().string("X-Accel-Buffering", "no"))
                .andReturn();
        String sseText = sseRes.getResponse().getContentAsString();
        assertTrue(sseText.contains("event:snapshot"), "Expected immediate snapshot event, got: " + sseText);
        assertTrue(sseText.contains(orderId));
    }

    @Test
    void aiSupportIsGroundedBlocksIdorAndHandlesMissingOrders() throws Exception {
        JsonNode actors = seedActors(1, 1, 2);
        String rstId = actors.at("/restaurants/0/id").asText();
        String rstTok = actors.at("/restaurants/0/token").asText();
        String cus1Tok = actors.at("/customers/0/token").asText();
        String cus2Tok = actors.at("/customers/1/token").asText();

        String orderId = placePayReady(cus1Tok, rstId, rstTok);

        // Owner gets grounded answer with real tool calls & delay reason (never invents status)
        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + cus1Tok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"" + orderId + "\",\"question\":\"Where is my order?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order_id").value(orderId))
                .andExpect(jsonPath("$.delay_reason").value("ON_TIME"))
                .andExpect(jsonPath("$.mode").value("deterministic_fallback"))
                .andExpect(jsonPath("$.tool_calls_used[0]").value("get_order_status"))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("READY")));

        // Another customer CANNOT query someone else's order (IDOR blocked!)
        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + cus2Tok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"" + orderId + "\",\"question\":\"Where is it?\"}"))
                .andExpect(status().isForbidden());

        // Nonexistent order returns grounded_not_found — never invents a status!
        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + cus1Tok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"ord_does_not_exist\",\"question\":\"Where is it?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("grounded_not_found"));
    }

    @Test
    void opsEndpointsRequireAdminAndReturnRealDataAndStream() throws Exception {
        JsonNode actors = seedActors(1, 1, 1);
        String rstId = actors.at("/restaurants/0/id").asText();
        String rstTok = actors.at("/restaurants/0/token").asText();
        String cusTok = actors.at("/customers/0/token").asText();
        String orderId = placePayReady(cusTok, rstId, rstTok);

        // Non-admin blocked from /api/ops/*
        mockMvc.perform(get("/api/ops/overview").header("Authorization", "Bearer " + cusTok))
                .andExpect(status().isForbidden());

        String adminTok = jwtService.issueToken("adm_test", Role.ADMIN);
        mockMvc.perform(get("/api/ops/overview").header("Authorization", "Bearer " + adminTok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_active_orders").isNumber());

        mockMvc.perform(get("/api/ops/riders").header("Authorization", "Bearer " + adminTok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());

        mockMvc.perform(get("/api/ops/restaurants").header("Authorization", "Bearer " + adminTok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());

        mockMvc.perform(get("/api/ops/orders").header("Authorization", "Bearer " + adminTok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").exists());

        mockMvc.perform(get("/api/ops/delays").header("Authorization", "Bearer " + adminTok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());

        // Role-scoped GET /api/orders works for customer & restaurant
        mockMvc.perform(get("/api/orders").header("Authorization", "Bearer " + cusTok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(orderId));

        // Multiplexed Ops SSE stream
        mockMvc.perform(get("/api/ops/stream").header("Authorization", "Bearer " + adminTok))
                .andExpect(request().asyncStarted())
                .andExpect(header().string("X-Accel-Buffering", "no"));
    }
}
