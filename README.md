# Tomato Live — Order Dispatch & Live Tracking Backend

> **Status:** Day 3 complete (SSE tracking + dynamic ETA + Redis Pub/Sub, Gemini/Groq tool-calling AI support + delay classifier, Ops APIs + multiplexed `/api/ops/stream`, and zero-dependency G2 load simulator). Backend API contract is now frozen for Day 4 React SaaS UI & Contabo deploy.

## Structure
- `backend/` — Java + Spring Boot 3.3 (Maven) modular monolith
- `frontend/` — React + Vite + TypeScript + Tailwind SaaS console (built Day 4)
- `simulator/` — 100-rider / 200–300-order load simulator (built Day 3)
- `docker-compose.yml` — local MySQL 8 + Redis 7 dev services
- `deploy/` — Contabo-safe production Docker Compose, Nginx/Caddy configs, `.env.example`

## Local Development
```bash
docker compose up -d mysql redis
cd backend
./mvnw spring-boot:run
```
OpenAPI docs: `http://localhost:8080/docs`

## Contabo VPS Deployment (Safe for Shared Servers)
See `deploy/docker-compose.prod.yml` and `deploy/.env.example`.
- MySQL 8 and Redis 7 stay strictly inside an isolated Docker network (`tomato-internal`) with zero host ports exposed.
- Backend binds only to `127.0.0.1:${BACKEND_PORT:-18080}` and Frontend to `127.0.0.1:${FRONTEND_PORT:-18081}`.
- Plugs cleanly behind an existing Nginx (`deploy/nginx-host-snippet.conf`) or Caddy (`deploy/Caddyfile`) without colliding with existing apps on ports `80`/`443`/`3306`/`6379`.
