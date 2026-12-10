# Zing Zing Pharmacy — Digital Medical & Pharmacy

A full-stack online pharmacy. Customers browse the medicine catalog, fill a cart, pay by UPI, card or cash on delivery, and follow each order through its delivery milestones. Admins manage stock, advance deliveries and manage user accounts.

## Architecture

```
project-frontend/  React 19 + Vite SPA ──HTTPS/JSON + JWT──▶  project-backend/  Spring Boot REST API ──JPA──▶  PostgreSQL / H2
```

| Layer | Stack |
| --- | --- |
| Frontend | React 19, Vite, React Router, Bootstrap 5, Bootstrap Icons, custom responsive CSS (`src/styles/theme.css`, `src/App.css`, `src/styles/responsive.css`) |
| Backend | Java 21, Spring Boot 3.5, Spring Security (stateless JWT), Spring Data JPA, Bean Validation, Actuator |
| Database | PostgreSQL in production; in-memory H2 for local development and tests |

The backend follows a controller → service → repository structure (`com.zingzing.pharmacy`). DTOs are Java records, and a global exception handler returns consistent JSON errors.

## Features

- **Medicine catalog**: search by name, salt or brand; filter by category or in-stock only; stock badges (in stock / low / out).
- **Cart**: per-user cart with quantity controls capped by available stock, and a live subtotal, delivery fee and total.
- **Payment checkout** (`/payment`): two-column layout with delivery address, selectable UPI / Card / Cash on Delivery cards, client and server validation, and an automatic redirect to tracking after the order is placed.
- **Atomic order placement**: one `@Transactional` unit that locks medicine rows (`PESSIMISTIC_WRITE`), validates stock, decrements it in real time, records payment details and creates the order, items and first tracking event. Any failure rolls everything back.
- **Milestone order tracking**: `PLACED → VERIFIED → PACKED → OUT_FOR_DELIVERY → DELIVERED`, with a visual stepper, a timestamped history (who changed it and where), lookup by tracking number (`ZZP` + date + code), and a payment summary.
- **Admin console**: create and edit medicines, set or add or remove stock, hide items from the catalog; view all orders and advance milestones (skipped steps are recorded automatically); list and inspect users, change roles, suspend or reactivate accounts. Admins can't lock themselves out, and the last active admin is protected.
- **Security**: exactly two roles, `ADMIN` and `USER`. BCrypt password hashes. The user is reloaded on every request, so a suspension or role change takes effect immediately. Card numbers and CVVs never reach the server; only the brand and last four digits are stored.

## Getting started

### Prerequisites

Java 21+, Node.js 20+. Maven comes with the project (`mvnw`). PostgreSQL is optional.

### Backend

```bash
cd project-backend
./mvnw spring-boot:run          # Windows: mvnw.cmd spring-boot:run
```

Runs on `http://localhost:8080` (health check: `GET /actuator/health`). On first start with an empty database it seeds 22 medicines, sample orders with tracking history, and the demo accounts. If `ADMIN_PASSWORD` / `USER_PASSWORD` are not set, a random one-time password is generated and printed to the console. Nothing is stored in a file.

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
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | Database connection, e.g. `jdbc:postgresql://localhost:5432/pharmacy` | in-memory H2 |
| `JWT_SECRET` | HMAC signing key, at least 32 bytes | random key per process |
| `JWT_EXPIRATION_MINUTES` | Token lifetime | `480` |
| `CORS_ALLOWED_ORIGINS` | Comma-separated frontend origins | `http://localhost:5173` |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | Seeded admin account | `admin.pharmacy@gmail.com` / generated |
| `USER_EMAIL` / `USER_PASSWORD` | Seeded customer account | `user.pharmacy@gmail.com` / generated |
| `SEED_DATA` | Seed demo data into an empty database | `true` |
| `PORT` | HTTP port | `8080` |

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

## Build and test

```bash
cd project-backend && ./mvnw test        # integration tests (MockMvc + H2)
cd project-frontend && npm run build     # production bundle in dist/
```
