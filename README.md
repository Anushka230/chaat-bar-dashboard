# The Chaat Bar – Merchant Dashboard

| Part | Tech |
|---|---|
| `frontend/` | Angular 20 (standalone, signals, lazy routes), Chart.js |
| `backend/` | Java 21, Spring Boot 3.5, Apache POI streaming reader |
| `tools/build_data.py` | pandas reference implementation used to cross-check the backend |

The backend reads `TheChaatBarData.xlsx` (bundled; override with `DATA_FILE`) and serves a pre-aggregated dataset at `GET /api/dataset`.
The Angular app filters it client-side by date range. Revenue = *Paid* orders only (total = bill + tax); open "New" tickets and cancelled orders are reported separately.

## Uploads and POS integration
All of it is on the **Uploads & POS** page and needs the API (the Vercel snapshot is read-only).
- **Upload files** (`POST /api/uploads`, header `X-Admin-Key`): `.xlsx` replaces the sales data (validated first; a bad file leaves the data untouched); `.pdf` invoices/receipts are read with Apache PDFBox into a documents ledger (vendor, number, date, subtotal, tax, total, line items, confidence). Documents are expenses and never added to sales revenue. Scanned/image PDFs have no text layer and are rejected with a message (OCR is not included).
- **POS webhook** (`POST /api/pos/orders`, header `X-Api-Key`): vendor-neutral JSON order (see the page for an example), merged into sales, hours, items and payments. Idempotent on `externalId`.
- **Drop folder** (`POS_IMPORT_DIR`): `.json` orders, `.xlsx` exports and `.pdf` invoices dropped there are ingested every minute and moved to `processed/` or `failed/`.
- **Vendor APIs**: implement `PosConnector.pull()` (map vendor orders to `PosOrder`); `PosSyncService` polls every connector. No vendor (Square, Toast, Clover…) is wired up yet, since that needs credentials to test.
- Data added through the API is stored in `DATA_DIR` (default `./data`): use a persistent disk in production, or it is lost on restart.
- Env vars: `ADMIN_KEY`, `POS_API_KEY` (each feature is disabled until its key is set), `DATA_DIR`, `POS_IMPORT_DIR`, `APP_TIMEZONE`, `CORS_ALLOWED_ORIGINS`.

## Run locally
```
cd backend  && mvn spring-boot:run          # http://localhost:8080/api/dataset
cd frontend && npm i && npm start           # http://localhost:4200  (set apiBase in public/config.json to http://localhost:8080)
```
Tests: `mvn test` reconciles the aggregates with totals from the workbook. Add `-Ddataset.dump=<file>` to export the snapshot.

## Deploy
- **Frontend → Vercel**: `cd frontend && vercel --prod`. Ships a `dataset.json` snapshot, so it works with no API.
- **Backend → any JVM/Docker host** (Vercel cannot run a Spring Boot server): `render.yaml` is a Render blueprint. Set `CORS_ALLOWED_ORIGINS` to the Vercel URL, then put the API URL in `frontend/public/config.json` (`{"apiBase":"https://…"}`) and redeploy. The site falls back to the snapshot whenever the API is unreachable.
- Upload new data: `curl -H "X-Admin-Key: $ADMIN_KEY" -F file=@export.xlsx $API/api/admin/import` (disabled unless `ADMIN_KEY` is set).

Note: the snapshot and the bundled workbook contain business sales data; the deployed site is public unless you enable Vercel deployment protection.
