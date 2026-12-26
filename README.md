# Tomato Live — Order Dispatch & Live Tracking Platform

A real-time order dispatch and live tracking system built with **Java Spring Boot 3 (Maven)**, **MySQL 8 (InnoDB)**, **Redis 7**, **Server-Sent Events (SSE)**, **grounded AI tool-calling support**, and a **React + TypeScript + Tailwind + Leaflet** SaaS operations console.

> **Live Deployment:** [https://tomato.brightwavesol.com](https://tomato.brightwavesol.com) · **OpenAPI Docs:** [https://tomato.brightwavesol.com/docs](https://tomato.brightwavesol.com/docs) · **Health:** [https://tomato.brightwavesol.com/actuator/health](https://tomato.brightwavesol.com/actuator/health)

---

## Architecture

![Tomato Live System Architecture](docs/architecture-diagram.png)

*Full data model, lifecycle flow, concurrency guarantees, and trade-offs: [`ARCHITECTURE.md`](ARCHITECTURE.md).*

---

## Key Safety Guarantees
- **Zero Double Assignment:** Global DAG lock order (`orders → riders → dispatch_offers`) + scalar `OfferPreview` lookup (prevents Hibernate L1 stale-cache overwrite) + MySQL 8 `STORED` generated columns (`accepted_order_key`, `pending_order_key`) with `UNIQUE` constraints.
- **Zero Over-Capacity Riders:** Enforced in Java under `SELECT ... FOR UPDATE` **and** by InnoDB `CHECK (active_orders >= 0 AND active_orders <= max_capacity)`.
- **Strict 30s Offer Expiry:** Compared against authoritative MySQL `CURRENT_TIMESTAMP(6)` inside the accept lock; late accepts commit `EXPIRED` cleanly and return `409 OFFER_EXPIRED`.
- **Replay & Forgery-Safe Payments:** Raw HTTP `byte[]` HMAC-SHA256 verification, 5-minute replay tolerance (`401`), constant-time `MessageDigest.isEqual`, `BigDecimal.compareTo` amount check, and `UNIQUE(event_id)` idempotency.
- **High-Frequency Location Scaling:** Every 5s ping writes to Redis only via a single pipelined call (zero MySQL writes per ping); silent >60s riders are filtered immediately at query time and swept every 10s.
- **Bonus Features:** 2-order route batching (pickup ≤ 1.5 km, detour ≤ 2.0 km), Geohash-5 surge-aware priority & drain penalty, and atomic Redis Lua rate limiting (exempting webhooks, eval hooks, docs, and health).

---

## API Contract Quick Reference
OpenAPI / Swagger UI: **`/docs`**

| Method | Endpoint | Purpose |
| :--- | :--- | :--- |
| `POST` | `/api/eval/actors` | Provision evaluation actors + JWTs (`EVAL_ENDPOINTS_ENABLED=true`) |
| `POST` | `/api/orders` | Create order (requires `Idempotency-Key` header) |
| `GET` | `/api/orders` / `/api/orders/:id` | List scoped orders / get order (`id`, `status`, `total`, `eta_seconds`) |
| `POST` | `/api/orders/:id/status` | State-machine transition (`READY` enqueues async dispatch job) |
| `POST` | `/api/payments/webhook` | Signed webhook (`X-Signature: t=<unix>,v1=<hex>`) |
| `POST` | `/api/riders/:id/location` | 5s rider GPS ping (Redis GEO only) |
| `GET` | `/api/riders/:id/offers` | Active unexpired offers (`{"offers": [{"offer_id", "order_id", ...}]}`) |
| `POST` | `/api/riders/:id/offers/:offerId/accept` | Atomic lock-ordered accept (rejects late accepts with `409 OFFER_EXPIRED`) |
| `GET` | `/api/orders/:id/track` | Per-order live SSE tracking & ETA (`X-Accel-Buffering: no`) |
| `POST` | `/api/support/ask` | Grounded AI support with read-only tools + delay classification |
| `GET` | `/api/ops/*` & `/api/ops/stream` | Admin overview, riders, restaurants, orders, delays, surge, multiplexed SSE |

---

## Local Development

### 1. Backend
Create gitignored `backend/src/main/resources/application-local.yml` with your local MySQL password, JWT secret, optional free Gemini key, and local admin password, then:
```powershell
cd backend
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```
Run tests:
```powershell
cd backend
.\mvnw.cmd test
```

### 2. Frontend (React SaaS Console)
```powershell
cd frontend
npm install
npm run dev
```
Open **`http://localhost:5173`** (`VITE_API_BASE_URL` defaults to the Vite `/api` proxy → `http://localhost:8080`).

### 3. G2 Load & Concurrency Simulator (Node 20+, zero deps)
```powershell
node simulator/simulate.mjs --url http://localhost:8080 --riders 100 --orders 300 --duration 120
```

#### Live Contabo VPS Benchmark (MySQL 8.0 + Redis 7, 100 riders, 300 orders / 120s)
| Metric | Result |
| :--- | :--- |
| Orders created / READY / ACCEPTED | **300 / 300 / 300** (100%) |
| Orders DELIVERED | **299 / 300** (99.7% within 25s drain) |
| Batched offers accepted (Bonus #1) | **9** |
| SSE snapshot verified | **YES** |
| Dispatch latency (`p50` / `p95` / `p99`) | **5105 ms / 7893 ms / 23311 ms** *(includes network RTT & poll interval)* |
| **Double assignments** | **0** |
| **Capacity violations** | **0** |
| **HTTP errors** | **0** |

---

## Required Environment Variables (Deployment)
Templates provided at [`deploy/.env.example`](deploy/.env.example) and [`Deployment/application.properties.example`](Deployment/application.properties.example) (no secrets committed).

- `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD` (MySQL 8 with `createDatabaseIfNotExist=true`)
- `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` (`app.redis.enabled=true` in production; `false` optional only for local dev without Redis)
- `JWT_SECRET` (≥ 32 random chars)
- `PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test`
- `EVAL_ENDPOINTS_ENABLED=true`
- `AI_PROVIDER=gemini`, `GEMINI_API_KEY=<free key>`, `GEMINI_MODEL=gemini-3.5-flash-lite` *(or `AI_PROVIDER=openai_compat` with Groq `AI_BASE_URL`/`AI_API_KEY`)*
- `APP_ADMIN_EMAIL`, `APP_ADMIN_PASSWORD` *(bootstraps Ops Command Center admin login)*

---

## Test Logins & Trying It Live
To test every role cleanly on **`https://tomato.brightwavesol.com`**:
- **Admin (`/ops` Command Center — demo sandbox only):**
  - Email: `admin@tomato.local`
  - Password: `1234`
  - *(Open `/ops` → **Sign in as Admin**. Demo-only account isolated to this app's sandbox DB; rotate/disable after evaluation.)*
- **Instant multi-role sandbox (recommended):** Open the web console and click **Quick Sandbox** in the bottom-left sidebar — calls `POST /api/eval/actors` to create live `CUSTOMER`, `RESTAURANT`, and `RIDER` sessions with JWTs near Bengaluru (`12.9716, 77.5946`).
- **Self-register any user role:** Open **Sign In / Manage Roles → Register**, or call `POST /api/auth/register` with `{ "email", "password", "name", "role": "CUSTOMER" | "RESTAURANT" | "RIDER" }`.
- **Automated eval contract:** `POST /api/eval/actors` is enabled (`EVAL_ENDPOINTS_ENABLED=true`) and `PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test`.

---

## Feature Status

| Requirement | Status | Implementation |
| :--- | :--- | :--- |
| **M1** Auth, roles, validation, consistent errors | Done | Stateless HS256 JWT (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), `GlobalExceptionHandler`, `/docs` |
| **M2** Order state machine & idempotency | Done | `OrderStateMachine`, SHA-256 `Idempotency-Key` store (`422` on payload mismatch), replay header |
| **M3** Rider locations & 60s offline detection | Done | Pipelined Redis 7 `GEO` + `last_seen` ZSET, query-time cutoff + 10s sweeper + 20s DB flush |
| **M4** Safe async dispatch & 30s offer timeout | Done | `FOR UPDATE SKIP LOCKED` outbox worker, DAG lock order, generated-column `UNIQUE`, DB-clock `409 OFFER_EXPIRED` |
| **M5** Live SSE tracking & dynamic ETA | Done | Redis Pub/Sub → unbuffered SSE (`/api/orders/:id/track`), phase-aware Haversine ETA |
| **M6** Signed idempotent payment webhook | Done | Raw-byte HMAC-SHA256, 5-min replay check (`401`), `UNIQUE(event_id)`, `BigDecimal` total check |
| **M7** Grounded AI support & ops delay reasons | Done | `POST /api/support/ask` with 4 read-only IDOR-safe tools, Gemini `3.5-flash-lite` + deterministic fallback, `DelayClassifier` |
| **G1** Dispatch race integration tests | Done | 50-thread accept race, late-accept expiry, idempotency, webhook forgery/replay (`37/37` local runnable + 2 Testcontainers tests) |
| **G2** Load simulator (100 riders, 300 orders) | Done | `simulator/simulate.mjs` — live Contabo run: **300/300 accepted, 0 double assignments, 0 HTTP errors** |
| **Bonus 1** 2-order route batching | Done | `RouteBatcher` (pickup ≤ 1.5 km, detour ≤ 2.0 km) — **9 batched offers accepted live** |
| **Bonus 2** Surge-aware assignment | Done | `SurgeService` (Geohash-5 demand/supply ratio boosts priority & zone drain penalty) |
| **Bonus 3** Rate limiting | Done | Atomic Redis Lua token bucket per actor/IP (exempts webhooks, eval hooks, docs, health) |

---

## AI Usage Log
- **Runtime AI inside the app (`M7`):** Uses **Google Gemini (`gemini-3.5-flash-lite`)** via REST function calling against 4 strictly read-only, ownership-checked tools (`get_order_status`, `get_order_timeline`, `get_delivery_eta`, `get_rider_tracking_health`). If the LLM API is unavailable or rate-limited, a deterministic tool-backed formatter answers strictly from real database/Redis facts without inventing statuses.
- **Development assistance:** Built iteratively with AI coding assistance for scaffolding boilerplate, React UI polish, Flyway/MySQL 8 syntax checks, and test/deployment scripts. All architectural choices (MySQL 8 generated-column uniqueness, DAG lock ordering, scalar `OfferPreview` fix for Hibernate L1 cache races, Redis pipelined location store, Contabo Nginx unbuffered SSE setup) were reviewed, debugged against live runs, and verified via automated tests and the 300-order production simulator.

See [`ARCHITECTURE.md`](ARCHITECTURE.md) for the full system diagram, ER data model, concurrency guarantees, and trade-offs.
