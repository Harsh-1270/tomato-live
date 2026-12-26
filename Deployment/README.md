# Tomato Live — Standalone Deployment Folder (Contabo VPS)

Upload just this `Deployment/` folder to your Contabo Windows Server and run **`Run_TomatoLive.bat`**.
Both the **Spring Boot API** and the **React SaaS Console** run together on a single port (**`8090`** by default — will not conflict with Granth Impex on `8089`).

## Folder Structure

```text
Deployment/
├── TomatoLiveBackend.jar          # Executable Spring Boot JAR (gitignored)
├── application.properties         # External runtime config with your secrets (gitignored)
├── application.properties.example # Safe template with exact hackathon settings
├── Run_TomatoLive.bat             # Windows launcher (starts server + opens browser)
├── update-deployment.ps1          # Rebuilds & copies JAR and React dist/ into static/
├── static/                        # Built React SPA from frontend/dist/ (gitignored)
└── logs/                          # Rotating logs: tomato-live.log (gitignored)
```

---

## First-Time Setup on Contabo

1. Ensure **Java 17 or 21** and **MySQL 8.0** are running on the server (the database `tomato_live` auto-creates on startup).
2. Open **`application.properties`** in this folder and replace the 3 `CHANGE_ME` values:
   - `spring.datasource.password` — your Contabo MySQL password (check `spring.datasource.username` too)
   - `app.ai.gemini-api-key` — your free Google AI Studio key (`gemini-3.5-flash-lite`)
   - `app.admin.password` — password for the `/ops` Command Center admin login (`admin@tomato.local` or your email)
   - *(Leave `app.payment.webhook-secret=whsec_aiopen_r2_test` and `app.eval.enabled=true` untouched — the automated tests require them!)*
   - *(`app.jwt.secret` is already pre-generated randomly for you in `application.properties`.)*
3. **Allow TCP port `8090`** in Windows Firewall (and Contabo firewall if enabled).
4. Double-click **`Run_TomatoLive.bat`** (or run it from Command Prompt).
   - App UI: `http://213.136.65.55:8090` (or `http://localhost:8090` on the VPS)
   - OpenAPI Docs: `http://213.136.65.55:8090/docs`
   - Health Check: `http://213.136.65.55:8090/actuator/health`

---

## Important Production Notes

- **Redis 7 (optional on Windows VPS):** `app.redis.enabled=false` runs location store, Pub/Sub fanout, and token-bucket rate limiting cleanly in memory on a single VPS node (no startup crash if Redis/Memurai isn't installed). If you install **Memurai** or **Redis 7** on port `6379`, flip `app.redis.enabled=true` and restart.
- **Browser Sandbox Webhook Button:** `crypto.subtle` (used by the **Pay (Valid Signature)** button in the UI) only runs on `https://` or `http://localhost`. Backend `POST /api/payments/webhook` works on both HTTP and HTTPS for automated judge tests & `curl`.
- **Reverse Proxy / HTTPS (SSE):** If you put Nginx or Caddy in front with a domain + HTTPS, disable response buffering for `/api/orders/*/track` and `/api/ops/stream` (`proxy_buffering off;` in Nginx; see `../deploy/nginx-host-snippet.conf`).
- **Keep `Deployment/` out of Git:** `application.properties`, `*.jar`, `static/`, and `logs/` are already gitignored so secrets never leak to your public GitHub repo.

---

## Updating Later

From the project root (`d:\Acciojob_Harsh_Patel`):
```powershell
# Update both backend JAR + frontend static/
.\Deployment\update-deployment.ps1

# Frontend only (no JAR rebuild, just refresh browser)
.\Deployment\update-deployment.ps1 -FrontendOnly

# Backend only (runs Maven tests first, then copies JAR)
.\Deployment\update-deployment.ps1 -BackendOnly -RunTests
```
