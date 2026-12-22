package com.tomato.live.common;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;

/**
 * Authoritative database clock (MySQL CURRENT_TIMESTAMP(6)) used for offer
 * creation and expiry checks so multi-instance app clock skew can never
 * allow an expired offer to be accepted.
 */
@Component
public class DbClock {

    private final JdbcTemplate jdbcTemplate;

    public DbClock(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Instant now() {
        Timestamp ts = jdbcTemplate.queryForObject("SELECT CURRENT_TIMESTAMP(6)", Timestamp.class);
        return ts != null ? ts.toInstant() : Instant.now();
    }
}
