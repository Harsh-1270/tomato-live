-- Tomato Live MySQL 8.0+ (InnoDB, UTC) schema
-- Partial unique index equivalents use STORED generated columns + UNIQUE constraints
-- (MySQL allows multiple NULLs in a UNIQUE index).

CREATE TABLE actors (
    id              VARCHAR(64) PRIMARY KEY,
    role            VARCHAR(20) NOT NULL,
    email           VARCHAR(255) NOT NULL UNIQUE,
    password_hash   VARCHAR(255) NOT NULL,
    name            VARCHAR(160) NOT NULL,
    lat             DOUBLE NULL,
    lng             DOUBLE NULL,
    created_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT chk_actors_role CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_actors_role ON actors (role);

CREATE TABLE riders (
    id              VARCHAR(64) PRIMARY KEY,
    max_capacity    INT NOT NULL DEFAULT 2,
    active_orders   INT NOT NULL DEFAULT 0,
    last_lat        DOUBLE NULL,
    last_lng        DOUBLE NULL,
    last_seen_at    DATETIME(6) NULL,
    is_online       BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_riders_actor FOREIGN KEY (id) REFERENCES actors (id) ON DELETE CASCADE,
    CONSTRAINT chk_rider_max_capacity CHECK (max_capacity >= 1 AND max_capacity <= 10),
    CONSTRAINT chk_rider_capacity CHECK (active_orders >= 0 AND active_orders <= max_capacity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_riders_online ON riders (is_online, active_orders);

CREATE TABLE orders (
    id                  VARCHAR(64) PRIMARY KEY,
    customer_id         VARCHAR(64) NOT NULL,
    restaurant_id       VARCHAR(64) NOT NULL,
    assigned_rider_id   VARCHAR(64) NULL,
    status              VARCHAR(24) NOT NULL,
    payment_status      VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    total               DECIMAL(12, 2) NOT NULL,
    items_json          JSON NOT NULL,
    pickup_lat          DOUBLE NOT NULL,
    pickup_lng          DOUBLE NOT NULL,
    drop_lat            DOUBLE NOT NULL,
    drop_lng            DOUBLE NOT NULL,
    prep_time_minutes   INT NOT NULL DEFAULT 10,
    notes               VARCHAR(500) NULL,
    version             BIGINT NOT NULL DEFAULT 0,
    placed_at           DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    accepted_at         DATETIME(6) NULL,
    ready_at            DATETIME(6) NULL,
    assigned_at         DATETIME(6) NULL,
    picked_up_at        DATETIME(6) NULL,
    delivered_at        DATETIME(6) NULL,
    cancelled_at        DATETIME(6) NULL,
    created_at          DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at          DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES actors (id),
    CONSTRAINT fk_orders_restaurant FOREIGN KEY (restaurant_id) REFERENCES actors (id),
    CONSTRAINT fk_orders_rider FOREIGN KEY (assigned_rider_id) REFERENCES riders (id),
    CONSTRAINT chk_orders_status CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    CONSTRAINT chk_orders_payment_status CHECK (payment_status IN ('PENDING', 'PAID', 'REFUND_PENDING', 'REFUNDED')),
    CONSTRAINT chk_orders_total CHECK (total > 0),
    CONSTRAINT chk_orders_prep_time CHECK (prep_time_minutes >= 1 AND prep_time_minutes <= 180)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_orders_status ON orders (status, updated_at);
CREATE INDEX idx_orders_customer ON orders (customer_id, created_at);
CREATE INDEX idx_orders_restaurant ON orders (restaurant_id, status);
CREATE INDEX idx_orders_rider_active ON orders (assigned_rider_id, status);

CREATE TABLE idempotency_keys (
    id                  VARCHAR(64) PRIMARY KEY,
    actor_id            VARCHAR(64) NOT NULL,
    idempotency_key     VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    request_hash        VARCHAR(64) NOT NULL,
    order_id            VARCHAR(64) NOT NULL,
    response_status     INT NOT NULL,
    response_body       JSON NOT NULL,
    created_at          DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_idm_actor FOREIGN KEY (actor_id) REFERENCES actors (id),
    CONSTRAINT fk_idm_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT uq_actor_idempotency_key UNIQUE (actor_id, idempotency_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Transactional outbox for asynchronous dispatch (zero dual-write bugs)
CREATE TABLE dispatch_jobs (
    id                  VARCHAR(64) PRIMARY KEY,
    order_id            VARCHAR(64) NOT NULL UNIQUE,
    status              VARCHAR(24) NOT NULL,
    attempt             INT NOT NULL DEFAULT 0,
    max_attempts        INT NOT NULL DEFAULT 8,
    radius_km           DOUBLE NOT NULL DEFAULT 3.0,
    priority            INT NOT NULL DEFAULT 0,
    next_attempt_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    locked_until        DATETIME(6) NULL,
    locked_by           VARCHAR(80) NULL,
    last_error          VARCHAR(500) NULL,
    created_at          DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at          DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_dispatch_job_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    CONSTRAINT chk_dispatch_job_status CHECK (status IN ('PENDING', 'WAITING_OFFER', 'DONE', 'EXHAUSTED', 'CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_dispatch_jobs_due ON dispatch_jobs (status, priority, next_attempt_at);

CREATE TABLE dispatch_offers (
    id                  VARCHAR(64) PRIMARY KEY,
    order_id            VARCHAR(64) NOT NULL,
    rider_id            VARCHAR(64) NOT NULL,
    status              VARCHAR(24) NOT NULL,
    round_number        INT NOT NULL DEFAULT 1,
    distance_km         DOUBLE NULL,
    batched             BOOLEAN NOT NULL DEFAULT FALSE,
    batch_with_order_id VARCHAR(64) NULL,
    detour_km           DOUBLE NULL,
    expires_at          DATETIME(6) NOT NULL,
    responded_at        DATETIME(6) NULL,
    created_at          DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    -- Storage-level guarantees equivalent to PostgreSQL partial unique indexes.
    -- FK uses RESTRICT (no ON DELETE CASCADE) so MySQL 8 permits STORED generated columns on order_id.
    accepted_order_key  VARCHAR(64) GENERATED ALWAYS AS (CASE WHEN status = 'ACCEPTED' THEN order_id ELSE NULL END) STORED,
    pending_order_key   VARCHAR(64) GENERATED ALWAYS AS (CASE WHEN status = 'PENDING' THEN order_id ELSE NULL END) STORED,
    CONSTRAINT fk_offer_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT fk_offer_rider FOREIGN KEY (rider_id) REFERENCES riders (id),
    CONSTRAINT fk_offer_batch_order FOREIGN KEY (batch_with_order_id) REFERENCES orders (id),
    CONSTRAINT chk_offer_status CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'REJECTED', 'SUPERSEDED', 'CANCELLED')),
    CONSTRAINT uq_one_accepted_offer_per_order UNIQUE (accepted_order_key),
    CONSTRAINT uq_one_pending_offer_per_order UNIQUE (pending_order_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_pending_offers_by_rider ON dispatch_offers (rider_id, status, expires_at);
CREATE INDEX idx_offers_by_order ON dispatch_offers (order_id, created_at);

CREATE TABLE webhook_events (
    id              VARCHAR(64) PRIMARY KEY,
    event_id        VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL UNIQUE,
    event_type      VARCHAR(64) NOT NULL,
    order_id        VARCHAR(64) NULL,
    payload_hash    VARCHAR(64) NOT NULL,
    amount          DECIMAL(12, 2) NULL,
    outcome         VARCHAR(40) NOT NULL,
    processed_at    DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_webhook_events_order ON webhook_events (order_id);

CREATE TABLE order_events (
    id              VARCHAR(64) PRIMARY KEY,
    order_id        VARCHAR(64) NOT NULL,
    from_status     VARCHAR(24) NULL,
    to_status       VARCHAR(24) NOT NULL,
    actor_id        VARCHAR(64) NULL,
    actor_role      VARCHAR(24) NULL,
    event_type      VARCHAR(64) NOT NULL,
    metadata_json   JSON NOT NULL,
    created_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_order_event_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_order_events_timeline ON order_events (order_id, created_at);
