package com.tomato.live;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies Flyway V1__init.sql and MySQL 8 generated-column unique indexes
 * against a real MySQL 8.0 container (skipped automatically if Docker is unavailable).
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration",
        "management.health.redis.enabled=false"
})
class Day1MySqlContainerTest {

    @Container
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("tomato_live")
            .withUsername("tomato")
            .withPassword("tomato_test");

    @DynamicPropertySource
    static void registerMySql(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> mysql.getJdbcUrl() + "?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true");
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void flywayCreatesGeneratedColumnUniqueIndexesAndCheckConstraints() {
        Integer uniqueIndexes = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(DISTINCT INDEX_NAME)
                FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'dispatch_offers'
                  AND NON_UNIQUE = 0
                  AND INDEX_NAME IN ('uq_one_accepted_offer_per_order', 'uq_one_pending_offer_per_order')
                """,
                Integer.class
        );
        assertEquals(2, uniqueIndexes);

        Integer capacityCheck = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.TABLE_CONSTRAINTS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'riders'
                  AND CONSTRAINT_TYPE = 'CHECK'
                  AND CONSTRAINT_NAME = 'chk_rider_capacity'
                """,
                Integer.class
        );
        assertEquals(1, capacityCheck);
    }
}
