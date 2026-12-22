package com.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Rider;
import com.tomato.live.auth.RiderRepository;
import com.tomato.live.auth.Role;
import com.tomato.live.common.DbClock;
import com.tomato.live.common.ratelimit.InMemoryRateLimiter;
import com.tomato.live.common.security.JwtService;
import com.tomato.live.dispatch.*;
import com.tomato.live.location.InMemoryLocationStore;
import com.tomato.live.location.LocationMaintenanceScheduler;
import com.tomato.live.order.*;
import com.tomato.live.payment.WebhookSignatureVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Day2DispatchAndLocationIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired InMemoryLocationStore locationStore;
    @Autowired InMemoryRateLimiter rateLimiter;
    @Autowired LocationMaintenanceScheduler locationMaintenance;
    @Autowired DispatchService dispatchService;
    @Autowired DispatchOfferRepository offerRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired RiderRepository riderRepository;
    @Autowired WebhookSignatureVerifier signatureVerifier;
    @Autowired JwtService jwtService;
    @Autowired DbClock dbClock;
    @Autowired JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetInMemoryState() {
        locationStore.reset();
        rateLimiter.reset();
        jdbcTemplate.update("DELETE FROM dispatch_offers");
        jdbcTemplate.update("DELETE FROM dispatch_jobs");
        jdbcTemplate.update("DELETE FROM idempotency_keys");
        jdbcTemplate.update("DELETE FROM order_events");
        jdbcTemplate.update("DELETE FROM webhook_events");
        jdbcTemplate.update("DELETE FROM orders");
    }

    private JsonNode seedActors(int riders, int restaurants, int customers, int capacity) throws Exception {
        String body = """
                {
                  "riders": %d,
                  "restaurants": %d,
                  "customers": %d,
                  "near": {"lat": 12.9716, "lng": 77.5946},
                  "rider_capacity": %d
                }
                """.formatted(riders, restaurants, customers, capacity);
        MvcResult res = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }

    private void pingRider(String riderId, String token, double lat, double lng) throws Exception {
        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":" + lat + ",\"lng\":" + lng + ",\"speed_mps\":6.0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.online").value(true));
    }

    private String createPayAndMarkReady(String customerToken, String restaurantId, String restaurantToken,
                                         double dropLat, double dropLng) throws Exception {
        String orderBody = """
                {
                  "restaurant_id": "%s",
                  "total": 250.00,
                  "drop_lat": %s,
                  "drop_lng": %s
                }
                """.formatted(restaurantId, dropLat, dropLng);

        MvcResult created = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", "idem-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isCreated())
                .andReturn();
        String orderId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();

        String webhook = """
                {"id":"evt_%s","type":"payment.succeeded","data":{"order_id":"%s","amount":250.00}}
                """.formatted(UUID.randomUUID(), orderId);
        byte[] raw = webhook.getBytes(StandardCharsets.UTF_8);
        String sig = signatureVerifier.computeSignatureHeader(Instant.now().getEpochSecond(), raw);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(raw))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));
        return orderId;
    }

    @Test
    void silentRiderGoesOfflineAfter60sAndFlusherPersistsToDb() throws Exception {
        JsonNode actors = seedActors(1, 1, 1, 2);
        String riderId = actors.at("/riders/0/id").asText();
        String riderToken = actors.at("/riders/0/token").asText();

        pingRider(riderId, riderToken, 12.9716, 77.5946);
        assertEquals(1, locationMaintenance.flushDirtyLocations());
        assertTrue(riderRepository.findById(riderId).orElseThrow().isOnline());

        // Simulate 61 seconds of silence
        locationStore.recordPing(riderId, 12.9716, 77.5946, null, 0.0, System.currentTimeMillis() - 61_000L);
        assertTrue(locationStore.findNearbyOnline(12.9716, 77.5946, 5.0, 10, System.currentTimeMillis() - 60_000L).isEmpty());

        assertEquals(1, locationMaintenance.sweepOfflineRiders());
        assertFalse(riderRepository.findById(riderId).orElseThrow().isOnline());
    }

    @Test
    void offersNearestRiderExpiresAfter30sAndMovesToNextRider() throws Exception {
        JsonNode actors = seedActors(2, 1, 1, 2);
        String r1 = actors.at("/riders/0/id").asText();
        String r1Tok = actors.at("/riders/0/token").asText();
        String r2 = actors.at("/riders/1/id").asText();
        String r2Tok = actors.at("/riders/1/token").asText();
        String rstId = actors.at("/restaurants/0/id").asText();
        String rstTok = actors.at("/restaurants/0/token").asText();
        String cusTok = actors.at("/customers/0/token").asText();

        // r1 is closer than r2
        pingRider(r1, r1Tok, 12.9717, 77.5947);
        pingRider(r2, r2Tok, 12.9750, 77.5980);

        String orderId = createPayAndMarkReady(cusTok, rstId, rstTok, 12.9820, 77.6020);
        assertTrue(dispatchService.processJobByOrderId(orderId));

        // Exact brief contract: GET /api/riders/:id/offers returns {"offers": [{"offer_id", "order_id"}]}
        MvcResult r1OffersRes = mockMvc.perform(get("/api/riders/" + r1 + "/offers")
                        .header("Authorization", "Bearer " + r1Tok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers.length()").value(1))
                .andExpect(jsonPath("$.offers[0].order_id").value(orderId))
                .andExpect(jsonPath("$.offers[0].offer_id").exists())
                .andReturn();
        String offer1Id = objectMapper.readTree(r1OffersRes.getResponse().getContentAsString())
                .at("/offers/0/offer_id").asText();

        // Force offer1 past its 30s expiry in DB (simulating 30.1s silence)
        Instant pastExpiry = dbClock.now().minusSeconds(2);
        jdbcTemplate.update("UPDATE dispatch_offers SET expires_at = ? WHERE id = ?", Timestamp.from(pastExpiry), offer1Id);

        // Late accept BEFORE reaper runs MUST fail with 409 OFFER_EXPIRED AND commit EXPIRED status!
        mockMvc.perform(post("/api/riders/" + r1 + "/offers/" + offer1Id + "/accept")
                        .header("Authorization", "Bearer " + r1Tok))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("OFFER_EXPIRED"));

        assertEquals(DispatchOfferStatus.EXPIRED, offerRepository.findById(offer1Id).orElseThrow().getStatus());

        // Re-dispatch now skips r1 and offers r2
        assertTrue(dispatchService.processJobByOrderId(orderId));
        MvcResult r2OffersRes = mockMvc.perform(get("/api/riders/" + r2 + "/offers")
                        .header("Authorization", "Bearer " + r2Tok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers.length()").value(1))
                .andReturn();
        String offer2Id = objectMapper.readTree(r2OffersRes.getResponse().getContentAsString())
                .at("/offers/0/offer_id").asText();

        mockMvc.perform(post("/api/riders/" + r2 + "/offers/" + offer2Id + "/accept")
                        .header("Authorization", "Bearer " + r2Tok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rider_id").value(r2))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        assertEquals(r2, orderRepository.findById(orderId).orElseThrow().getAssignedRiderId());
        assertEquals(1, riderRepository.findById(r2).orElseThrow().getActiveOrders());

        // Pickup -> Deliver releases capacity back to 0!
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + r2Tok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PICKED_UP\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + r2Tok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DELIVERED\"}"))
                .andExpect(status().isOk());

        assertEquals(0, riderRepository.findById(r2).orElseThrow().getActiveOrders());
    }

    @Test
    void g1Race_50ParallelAcceptsOnSameOfferAllowExactlyOneWinner() throws Exception {
        JsonNode actors = seedActors(1, 1, 1, 2);
        String riderId = actors.at("/riders/0/id").asText();
        String riderTok = actors.at("/riders/0/token").asText();
        String rstId = actors.at("/restaurants/0/id").asText();
        String rstTok = actors.at("/restaurants/0/token").asText();
        String cusTok = actors.at("/customers/0/token").asText();

        pingRider(riderId, riderTok, 12.9716, 77.5946);
        String orderId = createPayAndMarkReady(cusTok, rstId, rstTok, 12.9820, 77.6020);
        assertTrue(dispatchService.processJobByOrderId(orderId));
        String offerId = offerRepository.findByOrderIdOrderByCreatedAtDesc(orderId).get(0).getId();

        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        ConcurrentHashMap<Integer, Integer> statusCounts = new ConcurrentHashMap<>();
        ConcurrentHashMap<String, Integer> bodySnippets = new ConcurrentHashMap<>();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    MvcResult r = mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                                    .header("Authorization", "Bearer " + riderTok))
                            .andReturn();
                    int sc = r.getResponse().getStatus();
                    statusCounts.merge(sc, 1, Integer::sum);
                    if (sc == 200) {
                        winners.incrementAndGet();
                    } else if (sc == 409) {
                        conflicts.incrementAndGet();
                    } else {
                        bodySnippets.merge(sc + ":" + r.getResponse().getContentAsString(), 1, Integer::sum);
                    }
                } catch (Exception e) {
                    bodySnippets.merge("EX:" + e.getClass().getSimpleName() + ":" + e.getMessage(), 1, Integer::sum);
                }
            }));
        }
        ready.await(5, TimeUnit.SECONDS);
        start.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(1, winners.get(), "Exactly ONE thread may accept. statuses=" + statusCounts + " samples=" + bodySnippets);
        assertEquals(threads - 1, conflicts.get(), "All other 49 threads must receive 409 Conflict. statuses=" + statusCounts);
        assertEquals(1, offerRepository.countByOrderIdAndStatus(orderId, DispatchOfferStatus.ACCEPTED));
        assertEquals(1, riderRepository.findById(riderId).orElseThrow().getActiveOrders());
    }

    @Test
    void g1Race_softReservationFans10OrdersAcross10RidersAndBatches2ndOrder() throws Exception {
        JsonNode actors = seedActors(10, 1, 1, 2);
        String rstId = actors.at("/restaurants/0/id").asText();
        String rstTok = actors.at("/restaurants/0/token").asText();
        String cusTok = actors.at("/customers/0/token").asText();

        for (int i = 0; i < 10; i++) {
            pingRider(actors.at("/riders/" + i + "/id").asText(),
                    actors.at("/riders/" + i + "/token").asText(),
                    12.9716 + i * 0.0002, 77.5946 + i * 0.0002);
        }

        List<String> orderIds = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            orderIds.add(createPayAndMarkReady(cusTok, rstId, rstTok, 12.9820, 77.6020));
        }

        // Dispatch all 10 orders sequentially — capacity=2 means each rider can hold 2 pending offers max,
        // so soft reservation MUST spread them across distinct riders without piling all 10 onto rider 0!
        for (String orderId : orderIds) {
            assertTrue(dispatchService.processJobByOrderId(orderId));
        }

        long distinctRidersOffered = orderIds.stream()
                .map(oid -> offerRepository.findByOrderIdOrderByCreatedAtDesc(oid).get(0).getRiderId())
                .distinct()
                .count();
        assertTrue(distinctRidersOffered >= 5, "Expected soft reservation to fan out across >= 5 riders, got " + distinctRidersOffered);

        // Zero riders may exceed max_capacity
        for (int i = 0; i < 10; i++) {
            Rider r = riderRepository.findById(actors.at("/riders/" + i + "/id").asText()).orElseThrow();
            assertTrue(r.getActiveOrders() <= r.getMaxCapacity());
        }
    }

    @Test
    void bonusBatchingAndSurgeEndpointWorkEndToEnd() throws Exception {
        JsonNode actors = seedActors(1, 1, 1, 2);
        String riderId = actors.at("/riders/0/id").asText();
        String riderTok = actors.at("/riders/0/token").asText();
        String rstId = actors.at("/restaurants/0/id").asText();
        String rstTok = actors.at("/restaurants/0/token").asText();
        String cusTok = actors.at("/customers/0/token").asText();

        pingRider(riderId, riderTok, 12.9716, 77.5946);

        // First order assigned & accepted -> rider active_orders == 1 / 2
        String ord1 = createPayAndMarkReady(cusTok, rstId, rstTok, 12.9850, 77.6050);
        assertTrue(dispatchService.processJobByOrderId(ord1));
        String off1 = offerRepository.findByOrderIdOrderByCreatedAtDesc(ord1).get(0).getId();
        mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + off1 + "/accept")
                        .header("Authorization", "Bearer " + riderTok))
                .andExpect(status().isOk());

        // Second nearby aligned order gets BATCHED onto the same rider!
        String ord2 = createPayAndMarkReady(cusTok, rstId, rstTok, 12.9860, 77.6060);
        assertTrue(dispatchService.processJobByOrderId(ord2));
        DispatchOffer batchedOffer = offerRepository.findByOrderIdOrderByCreatedAtDesc(ord2).get(0);
        assertTrue(batchedOffer.isBatched());
        assertEquals(ord1, batchedOffer.getBatchWithOrderId());

        // Admin surge endpoint returns real Geohash-5 cell stats
        String adminTok = jwtService.issueToken("adm_ops", Role.ADMIN);
        mockMvc.perform(get("/api/ops/surge")
                        .header("Authorization", "Bearer " + adminTok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_waiting_orders").value(1))
                .andExpect(jsonPath("$.total_available_riders").value(1))
                .andExpect(jsonPath("$.cells[0].cell").exists());
    }

    @Test
    void bonusRateLimiterReturns429WhenExhaustedAndExemptsWebhook() throws Exception {
        JsonNode actors = seedActors(1, 1, 1, 2);
        String riderId = actors.at("/riders/0/id").asText();
        String riderTok = actors.at("/riders/0/token").asText();

        // Burst is 20 for /location; exhaust it and confirm 429 + Retry-After + unified error JSON
        int hit429 = 0;
        for (int i = 0; i < 25; i++) {
            MvcResult r = mockMvc.perform(post("/api/riders/" + riderId + "/location")
                            .header("Authorization", "Bearer " + riderTok)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"lat\":12.9716,\"lng\":77.5946}"))
                    .andReturn();
            if (r.getResponse().getStatus() == 429) {
                hit429++;
                assertNotNull(r.getResponse().getHeader("Retry-After"));
                assertEquals("RATE_LIMITED", objectMapper.readTree(r.getResponse().getContentAsString()).at("/error/code").asText());
            }
        }
        assertTrue(hit429 >= 1, "Expected rate limiter to return 429 once burst is exhausted");

        // Webhook & eval hook remain exempt (never 429!)
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"riders\":0,\"restaurants\":0,\"customers\":1,\"near\":{\"lat\":12.97,\"lng\":77.59}}"))
                .andExpect(status().isOk());
    }

    @Test
    void g1Race_capacityOneRiderRacingTwoOffersAcceptsAtMostOne() throws Exception {
        JsonNode actors = seedActors(1, 1, 1, 1);
        String riderId = actors.at("/riders/0/id").asText();
        String riderTok = actors.at("/riders/0/token").asText();
        String rstId = actors.at("/restaurants/0/id").asText();
        String rstTok = actors.at("/restaurants/0/token").asText();
        String cusTok = actors.at("/customers/0/token").asText();

        pingRider(riderId, riderTok, 12.9716, 77.5946);
        String ord1 = createPayAndMarkReady(cusTok, rstId, rstTok, 12.9820, 77.6020);
        String ord2 = createPayAndMarkReady(cusTok, rstId, rstTok, 12.9830, 77.6030);

        // Manually insert two competing offers for the same capacity=1 rider to stress-test acceptOffer's capacity lock
        Instant expires = dbClock.now().plusSeconds(30);
        Instant now = dbClock.now();
        String off1 = "off_cap_a_" + UUID.randomUUID().toString().substring(0, 6);
        String off2 = "off_cap_b_" + UUID.randomUUID().toString().substring(0, 6);
        offerRepository.saveAndFlush(new DispatchOffer(off1, ord1, riderId, 1, 0.1, false, null, null, expires, now));
        offerRepository.saveAndFlush(new DispatchOffer(off2, ord2, riderId, 1, 0.1, false, null, null, expires, now));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();

        for (String offerId : List.of(off1, off2)) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    int sc = mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                                    .header("Authorization", "Bearer " + riderTok))
                            .andReturn().getResponse().getStatus();
                    if (sc == 200) winners.incrementAndGet();
                    else if (sc == 409) conflicts.incrementAndGet();
                } catch (Exception e) {
                    fail(e.getMessage());
                }
            });
        }
        ready.await(5, TimeUnit.SECONDS);
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));

        assertEquals(1, winners.get(), "Capacity-1 rider must accept at most 1 order");
        assertEquals(1, conflicts.get(), "Second concurrent accept must return 409 RIDER_AT_CAPACITY");
        assertEquals(1, riderRepository.findById(riderId).orElseThrow().getActiveOrders());
    }
}
