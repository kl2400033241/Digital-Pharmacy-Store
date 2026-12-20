# Zing Zing Pharmacy — Digital Medical & Pharmacy

A full-stack online pharmacy. Customers browse the medicine catalog or upload a prescription photo, fill a cart, pay by UPI, card or cash on delivery, and follow each order through its delivery milestones. Admins manage stock, advance deliveries, manage user accounts and watch how the assistant's language models behave in production.

## Architecture

```
project-frontend/  React 19 + Vite SPA ──HTTPS/JSON + JWT──▶  project-backend/  Spring Boot REST API ──JPA──▶  PostgreSQL / H2
                                                                   │  ├─ HTTPS ──▶  Google Gemini API (optional: chat + prescription vision)
                                                                   │  ├─ local OCR binary (optional: prescription fallback)
MCP clients (Claude Desktop, Cursor) ──Streamable HTTP /mcp──▶     │  ├─ /actuator/prometheus ──▶  Prometheus / Grafana
                                                                   │  └─ alert webhook (optional: Slack / Teams / any JSON receiver)
```

Everything runs inside the Spring Boot backend: the REST API, transactions, assistant orchestration, analytics (native JPA queries), the prescription scanner, the MCP server, telemetry and alerting.

| Layer | Stack |
| --- | --- |
| Frontend | React 19, Vite, React Router, Bootstrap 5, Bootstrap Icons, custom responsive CSS (`src/styles/theme.css`, `src/App.css`, `src/styles/responsive.css`) |
| Backend | Java 21, Spring Boot 3.5, Spring Security (stateless JWT), Spring Data JPA, Bean Validation, Actuator, Micrometer + Prometheus registry |
| Database | PostgreSQL 17 (`digital_pharmacy`); in-memory H2 only via the explicit `h2` profile (tests) |

The backend follows a controller → service → repository structure (`com.zingzing.pharmacy`). DTOs are Java records, and a global exception handler returns consistent JSON errors.

## Features

- **Medicine catalog**: search by name, salt or brand; filter by category or in-stock only; stock badges (in stock / low / out).
- **Order Cart** (`/cart`): per-user cart with quantity controls capped by available stock, a live subtotal, delivery fee and total, and the attached prescription for Rx items.
- **Payment checkout** (`/payment`): two-column layout with delivery address, selectable UPI / Card / Cash on Delivery cards, client and server validation, and an automatic redirect to tracking after the order is placed.
- **Atomic order placement**: one `@Transactional` unit that locks medicine rows (`PESSIMISTIC_WRITE`), validates stock, decrements it in real time, records payment details and creates the order, items and first tracking event. Any failure rolls everything back.
- **Milestone order tracking**: `PLACED → VERIFIED → PACKED → OUT_FOR_DELIVERY → DELIVERED`, with a visual stepper, a timestamped history (who changed it and where), lookup by tracking number (`ZZP` + date + code), and a payment summary.
- **Admin console**: create and edit medicines, set or add or remove stock, hide items from the catalog; view all orders and advance milestones (skipped steps are recorded automatically); list and inspect users, change roles, suspend or reactivate accounts. Admins can't lock themselves out, and the last active admin is protected.
- **Security**: exactly two roles, `ADMIN` and `USER`. BCrypt password hashes. The user is reloaded on every request, so a suspension or role change takes effect immediately. Card numbers and CVVs never reach the server; only the brand and last four digits are stored.
- **Pharmacy Assistant**: a floating chat drawer on every signed-in page. Customers can check availability, price and Rx status, ask for an order in plain words ("Order 2 strips of Paracetamol and 1 Vitamin D3"), review an interactive confirmation card, track orders with a timeline, reorder their last order at current prices, upload a prescription, and rate each reply with a thumbs up or down. Admins can search stock, track any order, and run the inventory audit, sales analytics, stock reconciliation and **Show LLM metrics & alerts** reports from the chat.
- **Native analytics** (admin): inventory audit with valuation by category and restock suggestions (30-day demand, 7-day lead time, 21 days of cover), order and revenue analytics with top sellers and fulfilment times, and a stock and order reconciliation that checks line totals, order totals, tracking history, payment state and stock. All three are read-only JPA queries in `PharmacyAnalyticsService`, also available at `GET /api/admin/analytics/{inventory,sales,reconciliation}`.
- **Prescription Scanner**, **MCP server** and **LLM observability and alerting**: see the sections below.

### Pharmacy Assistant engine

The backend calls the Gemini `generateContent` API with compact function declarations (search, preview order, track, reorder, and inventory, sales, reconciliation and LLM insight reports for admins). The model's function calls run through the same validated tools as the rest of the app, so role checks, ownership, stock and prescription rules don't depend on the model. Tool results are returned as cards without a second model request, so a message costs at most one request on the free tier.

Engine chain for each message: the preferred model (`gemini-3.5-flash-lite` by default), then `gemini-3.1-flash-lite`, then `gemini-3.8-flash`. Each model is retried with exponential backoff and jitter on HTTP 429 or 5xx, honouring `retryDelay`. The last step is the built-in intent parser, so searching, ordering, tracking and reordering keep working with no key or when every model is rate limited. The chat header shows the active engine (for example *Gemini 3.5 Flash-Lite* or *Fallback Mode*).

The key comes from `GEMINI_API_KEY`, or a user can paste their own Google AI Studio key in **AI Engine Settings** (gear icon). A key entered there is kept only in server memory for that user's session. It is never written to disk, logged, stored in the browser or returned by the API (only a `••••1234` hint is shown).

Orders are never placed silently. A chat order creates a 15-minute priced preview. **Confirm** runs a single transaction that locks the medicine rows, rejects the order if prices changed, requires a prescription acknowledgement for Rx items, then creates the `orders` row (with tracking number), the `order_items` and the first `order_status_history` entry, and decrements `medicines.stock_quantity`.

### Prescription Scanner

Customers can click **Upload Prescription** in the Catalog header, on the Order Cart page or in the assistant drawer (the file icon next to the message box). A progress overlay shows the upload and then the scan.

1. `POST /api/prescriptions/scan` (multipart field `file`, signed-in customers only) accepts JPG, PNG or WEBP up to 8 MB. The type is checked from the file's magic bytes, not its name.
2. **Gemini Vision** (when the user's session key or `GEMINI_API_KEY` is active): the image goes to `generateContent` as `inlineData` with a JSON `responseSchema` (medicine name, strength, quantity, dosage, duration, confidence, plus doctor and date). Models are tried in the same order as the chat. Each image call may take up to `GEMINI_VISION_TIMEOUT_SECONDS` (60 s); all attempts of one scan share `GEMINI_VISION_BUDGET_SECONDS` (90 s), and after a timeout only one more model is tried, so a slow scan falls back with an "AI handwriting recognition timed out" notice instead of stacking waits. The browser first shrinks photos to about 1600 px on the longest side (JPEG), which speeds up both the upload and the model.
3. **Local OCR fallback**: with no key, a rejected key or failing models, the backend runs the OCR binary from `OCR_COMMAND` (default `tesseract`). Each line is parsed for name, strength, quantity (`#10`, `x2`, `qty 3`, `2 strips`), schedule (`1-0-1`, `BD`, `TDS`) and duration. If the binary is not installed the scan still answers, with an "OCR unavailable" notice asking the customer to add the items manually.
4. Every line is matched against the catalog with the assistant's medicine matcher. In-stock matches are added to the cart with their quantities (capped by stock); out-of-stock, ambiguous and unreadable lines (confidence below 0.4) are listed for review with suggestions.
5. The response carries a `prescriptionReference` (`RX-…`, kept in server memory for `PRESCRIPTION_REFERENCE_TTL_HOURS`, at most 10 per user). The frontend attaches it to the cart when Rx medicines were added, and checkout sends it with the order. The backend checks that it belongs to the user and has not expired, then saves it on the order for pharmacist verification.
6. The browser then opens the Order Cart with a banner listing the added items and the lines that need review.

Images are never written to disk by the application (`uploads/` is gitignored in case a deployment adds storage). The OCR step uses a temporary file that is deleted immediately, and only a SHA-256 of the image is kept with the reference.

### MCP server

The backend exposes a read-only [Model Context Protocol](https://modelcontextprotocol.io) server at `POST /mcp` (Streamable HTTP, JSON-RPC 2.0: `initialize`, `tools/list`, `tools/call`, `ping`). Its tools are `search_medicines`, `preview_order`, `track_order`, `get_inventory_summary`, `get_sales_analytics`, `reconcile_stock` and `get_llm_telemetry_and_alerts`. None of them changes data or returns customer contact details.

Set `MCP_SERVER_TOKEN` to require `Authorization: Bearer <token>`. Without a token the server only answers loopback clients, and with `MCP_ALLOW_LOCAL=false` (recommended in production) it refuses every request until a token is set. `MCP_ENABLED=false` turns it off. See [`MCP_README.md`](MCP_README.md) and [`mcp-config.json`](mcp-config.json) for Claude Desktop and Cursor setup.

### LLM observability and alerting

- **Telemetry**: every assistant turn and prescription scan (each Gemini call and each Fallback Mode run) is persisted to the PostgreSQL table `llm_call_logs` and written as a structured JSON log line (logger `pharmacy.llm`): id, timestamp, request id (`X-Request-ID`), model, task (`order_preview`, `search`, `prescription_scan`, `admin_analytics`, `general_chat`), latency, status (`SUCCESS`, `FALLBACK`, `RATE_LIMITED`, `AUTH_ERROR`, `PARSE_ERROR`, `TIMEOUT`, `NETWORK_ERROR`, `LOW_CONFIDENCE`), matched and unresolved items, token usage, the Langfuse trace id (when tracing is on) and a sanitized reason (keys, tokens, passwords and e-mail addresses are masked before anything is stored or exported). No user identity is stored.
- **Persistence (`llm_call_logs`)**: columns `id`, `request_id`, `task`, `model`, `status`, `latency_ms`, `input_tokens`, `output_tokens`, `total_tokens` (all `INT NOT NULL DEFAULT 0`), `matched_count`, `unresolved_count`, `reason`, `langfuse_trace_id`, `created_at`; indexes on `created_at DESC`, `(task, status)`, `request_id` and `total_tokens DESC`. Hibernate creates the table next to the five core tables (with `JPA_DDL_AUTO=update`, the default), which it leaves unchanged. Rows are written on a background queue: a slow or unavailable database never delays or fails a chat reply or scan; failed writes are logged and counted in `pharmacy.llm.persist.failures`, and the admin views fall back to the last 500 calls held in memory.
- **Token usage**: `promptTokenCount`, `candidatesTokenCount` and `totalTokenCount` from Gemini's `usageMetadata` are stored as input, output and total tokens. Fallback Mode runs, HTTP errors, rate limits and timeouts (no usage metadata) store `0`. A reply that Google answered but that was unusable (`PARSE_ERROR`) keeps the tokens it cost.
- **Model comparison**: per model and per task, over the last 2,000 persisted calls (so it survives restarts): success, fallback and error rates, average and p95 latency, unresolved (mistake) rate, input / output / total and average tokens, thumbs up and down (`POST /api/assistant/feedback`), and the best and weakest task. All-time token totals come from `llm_call_logs`.
- **Langfuse tracing (optional)**: set `LANGFUSE_BASE_URL` (e.g. `https://cloud.langfuse.com`, `https://us.cloud.langfuse.com` or your self-hosted URL), `LANGFUSE_PUBLIC_KEY` and `LANGFUSE_SECRET_KEY`, and every recorded call is exported as an OpenTelemetry span to `<base>/api/public/otel/v1/traces` (OTLP/HTTP with Basic auth, batched in the background). Span attributes: `gen_ai.request.model`, `gen_ai.response.model`, integer `gen_ai.usage.input_tokens` / `gen_ai.usage.output_tokens` / `gen_ai.usage.total_tokens`, `langfuse.observation.type` (`generation` for Gemini, `span` for Fallback Mode), `pharmacy.llm.task`, `pharmacy.llm.status`, `pharmacy.llm.latency_ms`, `pharmacy.llm.matched_count`, `pharmacy.llm.unresolved_count`, the scrubbed `pharmacy.llm.reason`, `pharmacy.llm.call_id` and `pharmacy.request_id`. Prompts, replies, images and user details are never exported. The span's trace id is saved in `llm_call_logs.langfuse_trace_id`. With any of the three variables missing, or `LANGFUSE_ENABLED=false`, tracing is off and the app starts normally. Stray quotes, spaces and invisible characters from copy-pasting are stripped, a host without a scheme gets `https://`, and a value that is still unusable is logged as a `WARN` (`Langfuse tracing disabled: ...`) naming the problem without echoing the value. At startup look for `Langfuse tracing enabled: exporting LLM calls to ...`; rejected keys show up as `Failed to export spans ... 401` from `HttpExporter`.
- **Alerts** (with de-duplication and a cooldown, `ALERT_COOLDOWN_SECONDS`): `AUTH_KEY_REJECTED` (critical) on a 401/403 from Gemini; `FALLBACK_SPIKE` when fallbacks or 429s exceed 30% of the last 10 model calls, or after 3 consecutive failures; `HIGH_LATENCY` above 5000 ms; `QUALITY` when a reply matched nothing or got a thumbs down. Alerts are listed at `GET /api/admin/alerts`, acknowledged with `POST /api/admin/alerts/{id}/acknowledge`, and optionally POSTed as JSON to `ALERT_WEBHOOK_URL`.
- **Metrics**: Actuator with the Prometheus registry. `/actuator/health` is public; `/actuator/metrics`, `/actuator/prometheus` and `/actuator/info` need an ADMIN token. Business meters: `pharmacy.llm.calls` (timer; tags `model`, `task`, `status`), `pharmacy.alerts.triggered` (`type`, `severity`), `pharmacy.prescription.scans` (`engine`, `outcome`), `pharmacy.orders.created` (`payment`, `prescription`; exported to Prometheus as `pharmacy_orders_total` because OpenMetrics reserves the `_created` suffix), `pharmacy.llm.feedback`, `pharmacy.llm.tokens` (counter; tags `model`, `task`, `type` = `input` / `output`), `pharmacy.llm.persist.failures` (`stage`) and `pharmacy.http.requests`.
- **Request logging**: every response carries an `X-Request-ID` (a valid incoming one is reused, otherwise a UUID is generated). Each request writes one JSON line (`timestamp`, `requestId`, `method`, `path`, `status`, `durationMs`, `role`) to the console and to the rolling file `logs/pharmacy-app.log` (10 MB per file, 14 days, gitignored). All log output passes through a scrubber that masks `Authorization`, `x-goog-api-key`, passwords, tokens, JWTs and API keys.
- **Admin UI**: the **Observability & LLM Insights** tab in the Admin Console shows active alerts with acknowledge buttons, health and Prometheus counters, token consumption (total, input / output, average per call), the model comparison table with per-model tokens, and the recent call log (with tokens per call and a marker for calls traced in Langfuse) filtered by model and status. All of it is read from `llm_call_logs`, so history survives backend restarts.

## Getting started

### Prerequisites

Java 21+, Node.js 20+, PostgreSQL 15+ (17 recommended). Maven comes with the project (`mvnw`).

### Database (PostgreSQL)

All data lives in the PostgreSQL database **`digital_pharmacy`**:

| PostgreSQL role | Type | Purpose |
| --- | --- | --- |
| `digital_pharmacy` | login | Application login; owns the database and the tables Hibernate creates; member of `digital_pharmacy_admin` |
| `digital_pharmacy_admin` | no login | Full privileges on all tables and sequences in `public` |
| `digital_pharmacy_user` | no login | `SELECT, INSERT, UPDATE` on application tables; no `DELETE`, DDL or drop rights (grant it to limited logins such as reporting users) |

One command creates the roles and database, starts the backend so Hibernate creates the tables (`app_users`, `medicines`, `orders`, `order_items`, `order_status_history`, plus the telemetry table `llm_call_logs`) and seeds the demo data, then prints a verification report:

```powershell
cd project-backend
powershell -ExecutionPolicy Bypass -File scripts\setup-postgres.ps1
```

The script asks for the `postgres` superuser password in a hidden prompt (or uses `PGPASSWORD`). It uses `DB_PASSWORD` for the `digital_pharmacy` role if set, otherwise it generates a strong password for that session and sets the role to it. No password is written to disk. The report, which contains no secrets, is saved to `target/postgres-report.txt`.

At startup the backend logs the active engine and JDBC URL (`Database engine: PostgreSQL ... | JDBC URL: jdbc:postgresql://localhost:5432/digital_pharmacy`). H2 is only used when you explicitly select the `h2` profile (`SPRING_PROFILES_ACTIVE=h2`), which is also what the tests use.

### Backend

```bash
cd project-backend
cp .env.example .env            # fill in locally; .env is gitignored and loaded automatically
./mvnw spring-boot:run          # Windows: mvnw.cmd spring-boot:run
```

Spring Boot reads `project-backend/.env` from the working directory (`spring.config.import=optional:file:.env[.properties]`). Real environment variables from the OS, the IDE run configuration or the hosting platform always override it, and a missing file is ignored, so deployments just set environment variables as usual. Tests never read `.env`. `DOTENV_PATH` points the import at another file.

**Eclipse:** use *File → Import → Maven → Existing Maven Projects*, pick `project-backend` (the Git repository stays where it is), then *Maven → Update Project* if needed. The project needs JDK 21 or newer (`java.version` in `pom.xml`) and a current m2e. Run `com.zingzing.pharmacy.PharmacyApplication` as a Java Application with the project folder as the working directory, which is Eclipse's default, so `.env` is picked up. Eclipse metadata and `*.launch` files are gitignored.

Runs on `http://localhost:8080` (health check: `GET /actuator/health`). Set `DB_PASSWORD` (or use the setup script above). On first start with an empty database it seeds 22 medicines, sample orders with tracking history, and the demo accounts. If `ADMIN_PASSWORD` / `USER_PASSWORD` are not set, a random one-time password is generated and printed to the console. Nothing is stored in a file.

### Frontend

```bash
cd project-frontend
cp .env.example .env.local      # adjust values locally; .env and .env.local are gitignored
npm install
npm run dev                     # http://localhost:5173
```

**VS Code:** open the `project-frontend` folder. `.vscode/launch.json` has a "Vite dev server" configuration and a Chrome debug configuration. Personal settings go in `.vscode/settings.json`, which is gitignored. Only `VITE_*` variables reach the browser and they are public, so backend secrets (`DB_PASSWORD`, `GEMINI_API_KEY`, `LANGFUSE_SECRET_KEY`, `JWT_SECRET`) never go in frontend env files.

### Deployment

Nothing secret is committed, so each host injects settings as environment variables:

- **Backend:** build with `./mvnw -DskipTests package` and run `java -jar target/pharmacy-backend-1.0.0.jar`. Set `DB_URL` (or `DB_HOST`/`DB_PORT`/`DB_NAME`), `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `ADMIN_PASSWORD`, `USER_PASSWORD`, `GEMINI_API_KEY`, the `LANGFUSE_*` keys, `CORS_ALLOWED_ORIGINS=<frontend URL>`, `MCP_ALLOW_LOCAL=false` and, if remote MCP clients need access, `MCP_SERVER_TOKEN`. `PORT` is honoured. No `.env` file is needed on the server.
- **Frontend (e.g. Vercel, `vercel.json` included):** build command `npm run build`, output `dist`, and set `VITE_API_BASE_URL=<backend URL>` in the project's environment variables. Vite inlines it at build time, so redeploy after changing it.

## Environment variables

**Backend** (see `project-backend/.env.example`):

| Variable | Purpose | Default |
| --- | --- | --- |
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | PostgreSQL connection | `jdbc:postgresql://${DB_HOST}:${DB_PORT}/${DB_NAME}` / `digital_pharmacy` / none (required) |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | Build the JDBC URL when `DB_URL` is unset | `localhost` / `5432` / `digital_pharmacy` |
| `SPRING_PROFILES_ACTIVE` | `h2` = throwaway in-memory database instead of PostgreSQL | none |
| `JWT_SECRET` | HMAC signing key, at least 32 bytes | random key per process |
| `JWT_EXPIRATION_MINUTES` | Token lifetime | `480` |
| `CORS_ALLOWED_ORIGINS` | Comma-separated frontend origins | `http://localhost:5173` |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | Seeded admin account | `admin.pharmacy@gmail.com` / generated |
| `USER_EMAIL` / `USER_PASSWORD` | Seeded customer account | `user.pharmacy@gmail.com` / generated |
| `SEED_DATA` | Seed demo data into an empty database | `true` |
| `PORT` | HTTP port | `8080` |
| `GEMINI_API_KEY` | Google AI Studio key for the assistant (optional) | none: built-in assistant |
| `GEMINI_MODEL` | Preferred model: `gemini-3.5-flash-lite`, `gemini-3.1-flash-lite` or `gemini-3.8-flash` | `gemini-3.5-flash-lite` |
| `GEMINI_MAX_RETRIES` | Backoff retries per model on HTTP 429 / 5xx | `2` |
| `GEMINI_TIMEOUT_SECONDS` | Per-call limit for chat requests | `20` |
| `GEMINI_VISION_TIMEOUT_SECONDS` / `GEMINI_VISION_BUDGET_SECONDS` | Per-call limit for prescription image requests, and the total for all vision attempts of one scan | `60` / `90` |
| `PRESCRIPTION_MAX_BYTES` | Largest prescription image accepted | `8388608` (8 MB) |
| `PRESCRIPTION_REFERENCE_TTL_HOURS` | How long a prescription reference stays valid for checkout | `24` |
| `OCR_COMMAND` / `OCR_TIMEOUT_SECONDS` | Local OCR binary for the scanner fallback, and its time limit | `tesseract` / `20` |
| `MCP_ENABLED` | Serve the MCP endpoint at `/mcp` | `true` |
| `MCP_SERVER_TOKEN` | Bearer token MCP clients must send | none: loopback clients only |
| `MCP_ALLOW_LOCAL` | Allow loopback clients without a token (set `false` in production) | `true` |
| `ALERT_WEBHOOK_URL` | Optional HTTPS endpoint that receives alert JSON | none |
| `ALERT_COOLDOWN_SECONDS` | Minimum gap before the same alert notifies again | `300` |
| `ALERT_FALLBACK_WINDOW` / `ALERT_FALLBACK_RATE` | Fallback-spike window and threshold | `10` / `0.3` |
| `ALERT_CONSECUTIVE_FAILURES` / `ALERT_HIGH_LATENCY_MS` | Failure streak and latency thresholds | `3` / `5000` |
| `LOG_FILE` | Rolling structured log file | `logs/pharmacy-app.log` |
| `LANGFUSE_BASE_URL` | Langfuse host; spans go to `<url>/api/public/otel/v1/traces` | none: tracing off |
| `LANGFUSE_PUBLIC_KEY` / `LANGFUSE_SECRET_KEY` | Langfuse project API keys (Basic auth for OTLP) | none: tracing off |
| `LANGFUSE_ENABLED` | `false` turns tracing off even when the keys are set | on when URL and keys are set |

**Frontend** (see `project-frontend/.env.example`):

| Variable | Purpose |
| --- | --- |
| `VITE_API_BASE_URL` | Backend base URL |
| `VITE_DEMO_USER_EMAIL` / `VITE_DEMO_USER_PASSWORD` | Optional values for the "Customer demo" button |
| `VITE_DEMO_ADMIN_EMAIL` / `VITE_DEMO_ADMIN_PASSWORD` | Optional values for the "Admin demo" button |

`VITE_*` values are compiled into the public bundle, so use them only for local demo accounts. `vercel.json` rewrites every route to `index.html` for SPA hosting.

## API overview

| Endpoint | Access | Purpose |
| --- | --- | --- |
| `POST /api/auth/register`, `POST /api/auth/login`, `GET /api/auth/me` | public / signed in | Authentication (JWT) |
| `GET /api/medicines`, `/categories`, `/{id}` | public | Catalog search and filters |
| `POST /api/medicines`, `PUT /api/medicines/{id}`, `PATCH /api/medicines/{id}/stock` | ADMIN | Catalog and stock management |
| `POST /api/orders` | USER | Place an order (atomic, reduces stock) |
| `GET /api/orders`, `/{id}`, `/track/{trackingNumber}` | owner or ADMIN | Order history and tracking |
| `PATCH /api/orders/{id}/status` | ADMIN | Advance a tracking milestone |
| `GET /api/admin/dashboard`, `GET/PATCH /api/admin/users[/{id}]` | ADMIN | Stats and user management |
| `POST /api/prescriptions/scan` | USER | Scan a prescription image (multipart `file`; JPG/PNG/WEBP ≤ 8 MB) |
| `GET /api/admin/analytics/inventory`, `/sales`, `/reconciliation` | ADMIN | Native inventory audit, sales analytics and stock reconciliation |
| `GET /api/admin/observability`, `/observability/calls`, `/observability/models` | ADMIN | Dashboard (health, counters, thresholds, model stats, recent calls; filters `model`, `status`, `task`, `limit`) |
| `GET /api/admin/alerts?all=`, `POST /api/admin/alerts/{id}/acknowledge` | ADMIN | Active (or all) alerts; acknowledge one |
| `POST /api/assistant/feedback` | signed in | Rate a reply or scan: `{"callId":"…","rating":"up\|down","comment":"…"}` |
| `POST /mcp` | MCP token or loopback | MCP server (JSON-RPC 2.0 over Streamable HTTP) |
| `GET /actuator/health` / `GET /actuator/prometheus`, `/metrics`, `/info` | public / ADMIN | Health check / metrics |
| `GET /api/assistant/status`, `PUT /api/assistant/settings` | signed in | Active engine and model; session API key and model choice |
| `POST /api/assistant/chat`, `DELETE /api/assistant/history` | signed in | Chat with the assistant; clear the conversation |
| `POST /api/assistant/orders/{previewId}/confirm`, `DELETE /api/assistant/orders/{previewId}` | USER | Confirm or cancel an assistant order preview |

## Build and test

```bash
cd project-backend && ./mvnw test        # unit + integration tests (MockMvc + H2, stubbed Gemini, mocked OCR)
cd project-frontend && npm run build     # production bundle in dist/
```
