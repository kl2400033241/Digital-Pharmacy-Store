# Zing Zing Pharmacy — Digital Medical & Pharmacy

A full-stack online pharmacy. Customers browse the medicine catalog, fill a cart, pay by UPI, card or cash on delivery, and follow each order through its delivery milestones. Admins manage stock, advance deliveries and manage user accounts.

## Architecture

```
project-frontend/  React 19 + Vite SPA ──HTTPS/JSON + JWT──▶  project-backend/  Spring Boot REST API ──JPA──▶  PostgreSQL / H2
                                                                   │  ├─ mpiexec ──▶  mpi-db-server/  mpi4py ranks ──▶  PostgreSQL
                                                                   │  └─ HTTPS ───▶  Google Gemini API (optional)
```

The REST API, transactions and the assistant orchestration live in the Spring Boot backend. `mpi-db-server/` only holds the parallel MPI batch runner that the backend starts for analytics jobs.

| Layer | Stack |
| --- | --- |
| Frontend | React 19, Vite, React Router, Bootstrap 5, Bootstrap Icons, custom responsive CSS (`src/styles/theme.css`, `src/App.css`, `src/styles/responsive.css`) |
| Backend | Java 21, Spring Boot 3.5, Spring Security (stateless JWT), Spring Data JPA, Bean Validation, Actuator |
| Database | PostgreSQL 17 (`digital_pharmacy`); in-memory H2 only via the explicit `h2` profile (tests) |

The backend follows a controller → service → repository structure (`com.zingzing.pharmacy`). DTOs are Java records, and a global exception handler returns consistent JSON errors.

## Features

- **Medicine catalog**: search by name, salt or brand; filter by category or in-stock only; stock badges (in stock / low / out).
- **Cart**: per-user cart with quantity controls capped by available stock, and a live subtotal, delivery fee and total.
- **Payment checkout** (`/payment`): two-column layout with delivery address, selectable UPI / Card / Cash on Delivery cards, client and server validation, and an automatic redirect to tracking after the order is placed.
- **Atomic order placement**: one `@Transactional` unit that locks medicine rows (`PESSIMISTIC_WRITE`), validates stock, decrements it in real time, records payment details and creates the order, items and first tracking event. Any failure rolls everything back.
- **Milestone order tracking**: `PLACED → VERIFIED → PACKED → OUT_FOR_DELIVERY → DELIVERED`, with a visual stepper, a timestamped history (who changed it and where), lookup by tracking number (`ZZP` + date + code), and a payment summary.
- **Admin console**: create and edit medicines, set or add or remove stock, hide items from the catalog; view all orders and advance milestones (skipped steps are recorded automatically); list and inspect users, change roles, suspend or reactivate accounts. Admins can't lock themselves out, and the last active admin is protected.
- **Security**: exactly two roles, `ADMIN` and `USER`. BCrypt password hashes. The user is reloaded on every request, so a suspension or role change takes effect immediately. Card numbers and CVVs never reach the server; only the brand and last four digits are stored.

- **Pharmacy Assistant**: a floating chat drawer on every signed-in page. Customers can check availability, price and Rx status, ask for an order in plain words ("Order 2 strips of Paracetamol and 1 Vitamin D3"), review an interactive confirmation card, track orders with a timeline, and reorder their last order at current prices. Admins can search stock, track any order and run the MPI batch reports from the chat.
- **Parallel MPI batch jobs** (admin): inventory and low-stock audit with reorder recommendations, order and revenue analytics, and stock and order reconciliation. They run across several MPI ranks against `digital_pharmacy`, and each run reports per-rank telemetry. See [`mpi-db-server/README.md`](mpi-db-server/README.md).

### Pharmacy Assistant engine

The backend calls the Gemini `generateContent` API with compact function declarations (search, preview order, track, reorder, and batch analytics for admins). The model's function calls run through the same validated tools as the rest of the app, so role checks, ownership, stock and prescription rules don't depend on the model. Tool results are returned as cards without a second model request, so a message costs at most one request on the free tier.

Engine chain for each message: the preferred model (`gemini-3.5-flash-lite` by default), then `gemini-3.1-flash-lite`, then `gemini-3.8-flash`. Each model is retried with exponential backoff and jitter on HTTP 429 or 5xx, honouring `retryDelay`. The last step is the built-in intent parser, so searching, ordering, tracking and reordering keep working with no key or when every model is rate limited. The chat header shows the active engine (for example *Gemini 3.5 Flash-Lite* or *Fallback Mode*).

The key comes from `GEMINI_API_KEY`, or a user can paste their own Google AI Studio key in **AI Engine Settings** (gear icon). A key entered there is kept only in server memory for that user's session. It is never written to disk, logged, stored in the browser or returned by the API (only a `••••1234` hint is shown).

Orders are never placed silently. A chat order creates a 15-minute priced preview. **Confirm** runs a single transaction that locks the medicine rows, rejects the order if prices changed, requires a prescription acknowledgement for Rx items, then creates the `orders` row (with tracking number), the `order_items` and the first `order_status_history` entry, and decrements `medicines.stock_quantity`.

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

One command creates the roles and database, starts the backend so Hibernate creates the tables (`app_users`, `medicines`, `orders`, `order_items`, `order_status_history`) and seeds the demo data, then prints a verification report:

```powershell
cd project-backend
powershell -ExecutionPolicy Bypass -File scripts\setup-postgres.ps1
```

The script asks for the `postgres` superuser password in a hidden prompt (or uses `PGPASSWORD`). It uses `DB_PASSWORD` for the `digital_pharmacy` role if set, otherwise it generates a strong password for that session and sets the role to it. No password is written to disk. The report, which contains no secrets, is saved to `target/postgres-report.txt`.

At startup the backend logs the active engine and JDBC URL (`Database engine: PostgreSQL ... | JDBC URL: jdbc:postgresql://localhost:5432/digital_pharmacy`). H2 is only used when you explicitly select the `h2` profile (`SPRING_PROFILES_ACTIVE=h2`), which is also what the tests use.

### Backend

```bash
cd project-backend
./mvnw spring-boot:run          # Windows: mvnw.cmd spring-boot:run
```

Runs on `http://localhost:8080` (health check: `GET /actuator/health`). Set `DB_PASSWORD` (or use the setup script above). On first start with an empty database it seeds 22 medicines, sample orders with tracking history, and the demo accounts. If `ADMIN_PASSWORD` / `USER_PASSWORD` are not set, a random one-time password is generated and printed to the console. Nothing is stored in a file.

### Frontend

```bash
cd project-frontend
cp .env.example .env            # adjust values locally; .env is gitignored
npm install
npm run dev                     # http://localhost:5173
```

## Environment variables

**Backend** (see `project-backend/.env.example`):

| Variable | Purpose | Default |
| --- | --- | --- |
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | PostgreSQL connection | `jdbc:postgresql://localhost:5432/digital_pharmacy` / `digital_pharmacy` / none (required) |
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
| `MPI_ENABLED` / `MPI_HOME_DIR` | MPI batch runner switch and location | `true` / `../mpi-db-server` |
| `MPI_EXEC` / `MPI_PYTHON` | Explicit `mpiexec` and Python paths | runner's `.venv` |
| `MPI_DEFAULT_RANKS` / `MPI_MAX_RANKS` | Default and maximum MPI ranks (one PostgreSQL connection each) | `4` / `8` |
| `MPI_TIMEOUT_SECONDS` | Kill a batch job that runs longer | `180` |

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
| `GET /api/admin/mpi/runtime`, `POST /api/admin/mpi/jobs`, `GET /api/admin/mpi/jobs/latest` | ADMIN | MPI runner status, run a batch job (`{"job":"INVENTORY\|ANALYTICS\|RECONCILE\|ALL","ranks":4}`), last result |
| `GET /api/assistant/status`, `PUT /api/assistant/settings` | signed in | Active engine and model; session API key and model choice |
| `POST /api/assistant/chat`, `DELETE /api/assistant/history` | signed in | Chat with the assistant; clear the conversation |
| `POST /api/assistant/orders/{previewId}/confirm`, `DELETE /api/assistant/orders/{previewId}` | USER | Confirm or cancel an assistant order preview |

## Build and test

```bash
cd project-backend && ./mvnw test        # integration tests (MockMvc + H2)
cd project-frontend && npm run build     # production bundle in dist/
```
