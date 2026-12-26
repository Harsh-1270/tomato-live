# Tomato Live — Order Dispatch & Live Tracking Platform

A real-time order dispatch and live tracking system built with **Java Spring Boot 3 (Maven)**, **MySQL 8 (InnoDB)**, **Redis 7**, **Server-Sent Events (SSE)**, **grounded AI tool-calling support**, and a **React + TypeScript + Tailwind + Leaflet** SaaS operations console.

> **Live Deployment:** [https://tomato.brightwavesol.com](https://tomato.brightwavesol.com) · **OpenAPI Docs:** [https://tomato.brightwavesol.com/docs](https://tomato.brightwavesol.com/docs) · **Health:** [https://tomato.brightwavesol.com/actuator/health](https://tomato.brightwavesol.com/actuator/health)

---

## Architecture

```text
React SaaS Console (/ops, /track, /kitchen, /rider)
          │   REST + Authorization Bearer SSE
          ▼
Spring Boot 3 API (Java 17 local / Java 21 virtual threads in Docker)
   ├── auth/      Stateless HS256 JWT (CUSTOMER, RESTAURANT, RIDER, ADMIN)
   ├── eval/      Flag-gated POST /api/eval/actors (riders start OFFLINE)
   ├── order/     State machine, Idempotency-Key SHA-256 store, MySQL outbox
   ├── payment/   Raw-byte HMAC-SHA256 webhook, replay window, UNIQUE(event_id)
   ├── location/  Redis GEO pipelined 5s pings, 60s offline sweeper, batch flusher
   ├── dispatch/  FOR UPDATE SKIP LOCKED worker, lock-ordered accept, batching, surge
   ├── tracking/  Redis Pub/Sub fanout, SSE streams, phase-aware dynamic ETA
   ├── support/   Gemini/Groq tool-calling AI + deterministic fallback + delay classifier
   └── ops/       Admin dashboard APIs + multiplexed GET /api/ops/stream SSE
          │
          ├── MySQL 8.0 (InnoDB, generated-column UNIQUE safety nets, CHECK capacity)
          └── Redis 7   (GEO, last_seen ZSET, Pub/Sub, Lua token-bucket rate limiter)
```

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
- `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD` (MySQL 8 with `createDatabaseIfNotExist=true`)
- `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`
- `JWT_SECRET` (≥ 32 random chars)
- `PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test`
- `EVAL_ENDPOINTS_ENABLED=true`
- `AI_PROVIDER=gemini`, `GEMINI_API_KEY=<free key>` *(or `AI_PROVIDER=openai_compat` with Groq `AI_BASE_URL`/`AI_API_KEY`)*
- `APP_ADMIN_EMAIL`, `APP_ADMIN_PASSWORD` *(bootstraps Ops Command Center admin login)*
