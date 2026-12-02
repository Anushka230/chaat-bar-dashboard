# The Chaat Bar: Merchant Dashboard (McKinney, TX)

Single-restaurant analytics and management dashboard: sales, orders, menu, payments, invoices, uploads and live POS synchronization.

| Layer | Tech |
|---|---|
| `frontend/` | Angular 20 (standalone, signals, lazy routes), Chart.js, served by nginx in Docker |
| `backend/` | Java 21, Spring Boot 3.5, Spring Security (JWT), Spring JDBC, Flyway, Apache POI, Apache PDFBox, Tesseract (OCR) |
| Database | PostgreSQL 16 (named Docker volume locally; managed Postgres in production) |

```
POS ──webhook / drop-folder──▶ Spring Boot ──▶ PostgreSQL ◀── Excel + PDF uploads
                                   │                           (owner login)
                                   └── Server-Sent Events ──▶ Angular dashboard (updates without reload)
```

Every dashboard figure is calculated from database records (`GET /api/dashboard`). The app ships **no** sample or bundled data.

## Run with Docker

```bash
cp .env.example .env        # fill in POSTGRES_PASSWORD, OWNER_EMAIL, OWNER_PASSWORD, JWT_SECRET (openssl rand -base64 32)
docker compose up -d --build
# open http://localhost:8080  (WEB_PORT)  and sign in with OWNER_EMAIL / OWNER_PASSWORD
```

First start: the owner account is created from `OWNER_EMAIL` / `OWNER_PASSWORD`, the schema is created by Flyway, and the dashboard shows an empty state until the first workbook is uploaded (Uploads & POS).
Data lives in the `pgdata` volume and survives `docker compose down` and restarts (`down -v` deletes it). Optional nightly dumps: `docker compose --profile backup up -d backup`; manual: `scripts/backup.sh`, restore: `scripts/restore.sh <dump>`.

## Environment variables (backend)

| Variable | Purpose |
|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | PostgreSQL connection (compose sets these). Or a single `DATABASE_URL=postgres://user:pass@host/db` (Render/Neon). |
| `JWT_SECRET` | **Required**, ≥ 32 random characters. Signs owner sessions. |
| `JWT_TTL_HOURS` | Session length (default 12). |
| `OWNER_EMAIL`, `OWNER_PASSWORD` | Creates the owner on first start (password ≥ 10 chars). `OWNER_RESET=true` overwrites the stored password from the environment once. |
| `POS_WEBHOOK_SECRET` | Shared secret for the POS webhook. Empty = webhook disabled. |
| `POS_IMPORT_DIR` | Optional drop folder (orders `.json`, workbooks, invoice PDFs). |
| `CORS_ALLOWED_ORIGINS` | Browser origins allowed to call the API (only needed when the frontend is on another origin, e.g. Vercel). |
| `UPLOAD_MAX_MB` | Per-file upload limit (default 40). |
| `APP_TIMEZONE` | Restaurant time zone (default `America/Chicago`). |
| `OCR_ENABLED`, `OCR_COMMAND` | OCR for scanned PDFs (default on, `tesseract`; installed in the Docker image). |

Secrets are read from the environment only; `.env` is git-ignored; the frontend holds no secrets (only a session token after login).

## Uploading files

Uploads & POS page → drag files in (or Browse). **Excel (.xlsx / .xls) and PDF can be dropped together**; each file has its own progress bar and result, and appears in the upload history with status *Uploaded → Processing → Completed / Completed with warnings / Failed*, records imported, duplicates skipped, failed records and error text. Failed files keep their data and have a **Retry** button.

- **Excel**: reads `Tblfgitems`, `TblSaleOrderHeader`, `TblSaleOrderDetail`, `TblSaleOrderPaymentHeader`, `TblSaleOrderPaymentDetail` (column names validated; only the header sheet is mandatory). Every row is upserted on the POS's own GID, so re-uploading the same or an updated workbook never duplicates or deletes anything: unchanged rows are *skipped*, new/changed rows are *imported*. One transaction per file. Customer names, phones and e-mails are **not** imported.
- **PDF invoices**: text is extracted with PDFBox; scanned PDFs are read with Tesseract OCR. Vendor, invoice number, date, due date, subtotal, tax, total, line items and paid/unpaid are stored in `invoices` / `vendors` / `invoice_items`; the original PDF is kept in the database. Anything that cannot be found stays empty (never guessed) and the invoice is flagged **Needs review**; review/correct/confirm on the Invoices & Expenses page. Duplicates (same file, or same vendor + invoice number) are skipped.

## POS integration

Direction: POS → backend → PostgreSQL → dashboard. Live orders are stored with `source = POS`; Excel history with `source = EXCEL`, and the UI labels them *Live POS* / *Historical*.

1. Set `POS_WEBHOOK_SECRET` on the server.
2. The POS (or an integration tool) POSTs completed orders to `POST /api/pos/orders` with `X-Pos-Signature: sha256=<hex HMAC-SHA256 of the raw body with the secret>` (or `X-Api-Key: <secret>` if it cannot sign). Body: one order or an array (≤ 1000):
```json
{"externalId":"A-1001","timestamp":"2026-12-02T19:10:00","channel":"dine-in","status":"Paid",
 "subtotal":20.00,"tax":1.65,"total":21.65,"tip":0,"discount":0,
 "payments":[{"method":"card","amount":21.65}],
 "lines":[{"name":"Pani Puri","category":"Chaat","qty":2,"unitPrice":7.99}]}
```
3. Idempotent on `externalId`; identical re-deliveries are counted as duplicates, changed ones update the order. Every delivery is logged (`pos_sync_logs`); failed ones keep their payload and can be retried from the dashboard. The page shows connection status, last successful sync, last received transaction, totals and failures.
4. POS that can only export files: set `POS_IMPORT_DIR`; the folder is scanned every minute (`PosConnector` SPI, `DropFolderConnector`).

**Not included:** a direct integration with a specific POS vendor (Square, Toast, Clover, …). That requires the vendor's API documentation and credentials; implement `PosConnector` and map their orders to `PosOrder`. Nothing here pretends otherwise.

## API (all `/api` routes need `Authorization: Bearer <token>` except login and the webhook)

| Method & path | Purpose |
|---|---|
| `POST /api/auth/login` | `{email,password}` → `{token,expiresAt,user}` (rate-limited: 8 failures / 15 min) |
| `GET /api/auth/me`, `POST /api/auth/password` | current owner; change password |
| `GET /api/dashboard` | all aggregates computed from the DB (daily, hourly, item sales, pairs, basket, voids, menu, sources) |
| `GET /api/events` | Server-Sent Events: `data-changed`, `upload-updated`, `invoices-changed` |
| `GET /api/orders?page&size&q&from&to&status&channel&payment&source` | paginated orders; `GET /api/orders/{id}` items + payments |
| `POST /api/uploads` (multipart `file`) → 202 | queue one Excel/PDF; `GET /api/uploads`, `GET /api/uploads/{id}`, `POST /api/uploads/{id}/retry` |
| `GET /api/invoices`, `GET /api/invoices/summary`, `GET/PUT/DELETE /api/invoices/{id}`, `GET /api/invoices/{id}/file` | invoices & expenses; review/confirm; original PDF |
| `POST /api/pos/orders` | webhook (HMAC signature, no JWT) |
| `GET /api/pos/status`, `GET /api/pos/logs`, `POST /api/pos/logs/{id}/retry`, `POST /api/pos/sync` | integration status, log, retry, pull connectors now |
| `GET /actuator/health` | health (blocked on the nginx proxy) |

## Database (Flyway `V1__init.sql`)

`owner_users`, `products`, `orders` (`unique(source, external_id)`), `order_items`, `payment_headers`, `payment_details`, `vendors`, `invoices` (`unique(file_sha256)`, `unique(vendor_id, lower(invoice_number))`), `invoice_items`, `invoice_files`, `upload_history`, `upload_files`, `pos_integrations`, `pos_sync_logs`. Foreign keys with cascades, CHECK constraints on status columns, indexes on date / status / foreign keys, `NUMERIC` money.

## Tests

```bash
docker compose up -d db && docker compose exec db psql -U chaatbar -c "CREATE DATABASE chaatbar_test"   # once
cd backend  && TEST_DB_PASSWORD=<POSTGRES_PASSWORD> mvn test     # 21 tests against a real PostgreSQL (wiped each run)
cd frontend && npx ng test --watch=false --browsers=ChromeHeadless  # 15 unit tests
```
The backend suite covers authentication/authorization, Excel import (incremental, no duplicates, bad files), PDF extraction/duplicates/review/original file, the signed POS webhook (idempotency, failure + retry) and the orders API. Test workbooks and PDFs are generated in code: no real data is committed.

## Deploy (Vercel + Render, as before)

- **API → Render** (`render.yaml`): web service (Docker) + Postgres. Set `OWNER_EMAIL` and `CORS_ALLOWED_ORIGINS` in the dashboard; `OWNER_PASSWORD`, `JWT_SECRET`, `POS_WEBHOOK_SECRET` are generated. **Render's free Postgres expires after 30 days and has no backups: use a paid plan or Neon for the real restaurant.**
- **Frontend → Vercel** (`frontend/vercel.json`): `cd frontend && vercel --prod`. `frontend/public/config.json` holds the API URL (`apiBase`).
- Docker Compose is the all-in-one alternative (nginx proxies `/api`, so no CORS is needed).
