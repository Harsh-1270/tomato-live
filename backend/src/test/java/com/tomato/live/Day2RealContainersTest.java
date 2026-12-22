package com.tomato.live;

import com.tomato.live.common.ratelimit.RedisRateLimiter;
import com.tomato.live.location.LocationStore;
import com.tomato.live.location.RedisLocationStore;
import com.tomato.live.order.DispatchJobRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Full real-infrastructure verification against MySQL 8.0 + Redis 7 containers
 * (runs automatically on Contabo / CI with Docker; skipped locally when Docker is absent).
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"app.dispatch.worker-enabled=false"})
class Day2RealContainersTest {

    @Container
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("tomato_live")
            .withUsername("tomato")
            .withPassword("tomato_test");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerContainers(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> mysql.getJdbcUrl() + "?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true");
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired RedisLocationStore locationStore;
    @Autowired RedisRateLimiter rateLimiter;
    @Autowired DispatchJobRepository dispatchJobRepository;

    @Test
    void realRedisGeoAndLuaRateLimiterAndMySqlSkipLockedWork() {
        long nowMs = System.currentTimeMillis();
        locationStore.recordPing("rid_near", 12.9717, 77.5947, 90.0, 6.0, nowMs);
        locationStore.recordPing("rid_stale", 12.9716, 77.5946, 90.0, 0.0, nowMs - 65_000L);

        List<LocationStore.NearbyRider> found = locationStore.findNearbyOnline(12.9716, 77.5946, 3.0, 10, nowMs - 60_000L);
        assertEquals(1, found.size());
        assertEquals("rid_near", found.get(0).riderId());

        assertTrue(locationStore.evictOfflineRiders(nowMs - 60_000L).contains("rid_stale"));

        // Lua token bucket allows burst=2, blocks 3rd
        assertTrue(rateLimiter.tryConsume("tc:test", 0.1, 2).allowed());
        assertTrue(rateLimiter.tryConsume("tc:test", 0.1, 2).allowed());
        assertFalse(rateLimiter.tryConsume("tc:test", 0.1, 2).allowed());

        // Native MySQL 8 FOR UPDATE SKIP LOCKED query executes cleanly
        assertTrue(dispatchJobRepository.claimDueJobIds(5).isEmpty());
    }
}
