# Tomato Live — Architecture & System Design

## 1. High-Level Architecture Diagram

![Tomato Live System Architecture](docs/architecture-diagram.png)

### Module Layout (`backend/src/main/java/com/tomato/live/`)
| Module | Responsibility |
| :--- | :--- |
| `auth/` | Stateless HS256 JWT (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), BCrypt, admin bootstrap |
| `eval/` | Flag-gated `POST /api/eval/actors` (`EVAL_ENDPOINTS_ENABLED=true`) — riders start `OFFLINE` |
| `order/` | Strict state machine, `Idempotency-Key` SHA-256 replay/422 check, transactional outbox (`dispatch_jobs`) |
| `payment/` | Raw-byte HMAC-SHA256 verification, 5-min replay window, `UNIQUE(event_id)` dedup, `BigDecimal` amount check |
| `location/` | Pipelined Redis GEO + `last_seen` ZSET + metadata hash (zero MySQL writes per 5s ping), 60s offline cutoff |
| `dispatch/` | Async `SKIP LOCKED` worker, lock-ordered atomic accept, 30s DB-clock expiry, `RouteBatcher`, `SurgeService` |
| `tracking/` | Redis Pub/Sub → SSE emitter fanout, phase-aware dynamic ETA calculator |
| `support/` | Read-only, IDOR-safe tools (`get_order_status`, `get_order_timeline`, `get_delivery_eta`, `get_rider_tracking_health`) + `DelayClassifier` |
| `ops/` | Admin overview, riders, restaurants, orders, delays, surge grid, multiplexed `/api/ops/stream` |
| `common/` | Consistent error envelope (`ApiErrorResponse`), trace IDs, atomic Redis Lua rate limiter, SPA routing |

---

## 2. Data Model (MySQL 8.0 InnoDB, UTC)

Schema managed by Flyway (`backend/src/main/resources/db/migration/V1__init.sql`).

![Tomato Live Relational Data Model](docs/er-diagram.png)

### Hard Database Safety Nets
- **One accepted rider per order:** MySQL 8 `STORED` generated column `accepted_order_key` (equals `order_id` when `status='ACCEPTED'`, else `NULL`) with `UNIQUE` index.
- **One active pending offer per order:** `STORED` generated column `pending_order_key` (equals `order_id` when `status='PENDING'`, else `NULL`) with `UNIQUE` index.
- **No over-capacity riders:** `CHECK (active_orders >= 0 AND active_orders <= max_capacity)` enforced by InnoDB.
- **No duplicate orders or webhook replays:** `UNIQUE(actor_id, idempotency_key)` and `UNIQUE(event_id)` with `utf8mb4_bin` exact collation.

---

## 3. Core Flows & Concurrency Guarantees

![Order Lifecycle, Late-Accept Expiry, and Lock Order](docs/dispatch-flow.png)

### Preventing Double Assignment (Zero-Race Guarantee)
1. **Strict Global Lock Order (DAG):** Every state mutation locks in one fixed order — **`orders → riders → dispatch_offers`** — and `DispatchService.processJob` locks at most **one** rider per transaction, eliminating deadlocks under heavy bursts.
2. **No Hibernate L1 Stale Reads:** `acceptOfferTx` and `rejectOffer` first read a scalar `OfferPreview(orderId, riderId)` projection instead of loading the entity, guaranteeing locked reads reflect fresh committed database state (verified by a 50-thread concurrent accept race test: **1 winner, 49 conflicts**).
3. **Database Constraint Backstop:** InnoDB `UNIQUE` generated-column indexes and `CHECK` constraints enforce invariants even if a bug bypassed application code.

### Handling Late Accepts (After 30-Second Timeout)
- Offer expiry is evaluated against the **authoritative MySQL clock (`CURRENT_TIMESTAMP(6)`)** inside the `orders → riders → dispatch_offers` lock — never relying on JVM timers or waiting for a background reaper.
- `acceptOffer` executes via `TransactionTemplate(PROPAGATION_REQUIRES_NEW)` and returns a sealed `AcceptOutcome.Rejected` record instead of throwing inside `@Transactional`. This **commits `status = 'EXPIRED'`**, immediately wakes the `dispatch_jobs` row to offer the next nearest rider, and returns **`409 OFFER_EXPIRED`** to the late rider.

### Scaling High-Frequency Rider Location Writes (5s Pings)
- Every `POST /api/riders/:id/location` writes strictly to **Redis 7** in one pipelined batch (`GEOADD` + `ZADD last_seen` + `HSET` metadata) — **zero MySQL writes on the ping path**.
- Nearest-rider lookup runs `GEOSEARCH` in `O(log N + M)` and filters out riders silent for `> 60s` immediately at query time, backed by a 10s sweeper and a 20s batch flush to MySQL for durability/ops recovery.

### Signed Payment Webhooks & Order Acceptance
- Controller reads exact raw HTTP `byte[]` body so whitespace/field reordering never breaks signature checks.
- Verifies `X-Signature: t=<unix>,v1=<hex HMAC-SHA256(secret, "<t>.<raw>")>` using constant-time `MessageDigest.isEqual` and a 300s replay window (`401` on forged/stale).
- Inserts `webhook_events` first (`UNIQUE(event_id)` deduplicates retries), verifies `BigDecimal.compareTo` against order total, then transitions `PLACED → ACCEPTED`.

### Grounded AI Support (M7)
- `POST /api/support/ask` exposes strictly read-only, ownership-checked tools (`get_order_status`, `get_order_timeline`, `get_delivery_eta`, `get_rider_tracking_health`).
- Calls Google Gemini (`gemini-3.5-flash-lite`) with tool declarations (or OpenAI-compatible Groq swap), and falls back cleanly to a deterministic tool-backed summary if the LLM times out or hits free-tier quota — never inventing an order status.

---

## 4. Key Trade-Offs & Future Improvements

| Decision | Trade-Off Chosen | What We'd Do Next at 10× Scale |
| :--- | :--- | :--- |
| **MySQL `FOR UPDATE SKIP LOCKED` outbox** | Zero extra infra (no Kafka/RabbitMQ to operate); transactional atomicity with order status changes | Partition outbox or move dispatch wake-ups to Kafka / Redis Streams for multi-region throughput |
| **Modular monolith (single JAR + static SPA)** | Simple single-node deploy behind Nginx on a VPS; fast local iteration | Split Location Ingestion & Realtime SSE Gateway into horizontally scaled stateless pods (Pub/Sub fanout is already multi-node ready!) |
| **Redis GEO + 60s `last_seen` ZSET** | Single-digit ms writes & radius lookups with zero DB pressure | Add Redis Sentinel/Cluster and read replicas for HA failover |
| **Haversine + phase-aware speed ETA** | Zero external Maps API cost or quota failures; deterministic & testable | Blend live road-network routing (OSRM/Mapbox) and historical restaurant prep-time quantiles |
| **Sequential single-offer dispatch** | Predictable fairness & zero thundering herd | Add adaptive parallel wave offers during extreme surge windows |
| **Single Contabo VPS deployment** | Free HTTPS, real MySQL 8 + Redis 7, zero cold starts | Containerize behind managed DB/Redis, add Prometheus + Grafana dashboards and OpenTelemetry tracing |
