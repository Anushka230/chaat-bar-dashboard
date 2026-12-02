-- The Chaat Bar: initial schema. Money is NUMERIC, business times are stored as local (restaurant) timestamps.

CREATE TABLE owner_users (
    id             BIGSERIAL PRIMARY KEY,
    email          VARCHAR(255) NOT NULL UNIQUE,
    password_hash  VARCHAR(100) NOT NULL,
    display_name   VARCHAR(100) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_login_at  TIMESTAMPTZ
);

CREATE TABLE upload_history (
    id                BIGSERIAL PRIMARY KEY,
    file_name         VARCHAR(255) NOT NULL,
    file_type         VARCHAR(10)  NOT NULL CHECK (file_type IN ('EXCEL', 'PDF')),
    size_bytes        BIGINT       NOT NULL,
    sha256            CHAR(64)     NOT NULL,
    status            VARCHAR(30)  NOT NULL CHECK (status IN ('UPLOADED', 'PROCESSING', 'COMPLETED', 'COMPLETED_WITH_WARNINGS', 'FAILED')),
    records_imported  INTEGER      NOT NULL DEFAULT 0,
    records_skipped   INTEGER      NOT NULL DEFAULT 0,
    records_failed    INTEGER      NOT NULL DEFAULT 0,
    message           TEXT,
    uploaded_by       VARCHAR(255),
    uploaded_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    started_at        TIMESTAMPTZ,
    finished_at       TIMESTAMPTZ
);
CREATE INDEX idx_upload_history_uploaded_at ON upload_history (uploaded_at DESC);

-- The uploaded bytes are kept only while an upload can still be (re)processed; completed uploads drop them.
CREATE TABLE upload_files (
    upload_id BIGINT PRIMARY KEY REFERENCES upload_history (id) ON DELETE CASCADE,
    content   BYTEA NOT NULL
);

CREATE TABLE products (
    id             BIGSERIAL PRIMARY KEY,
    gid            BIGINT UNIQUE,                 -- item GID in the POS export (NULL for items first seen in a live POS order)
    name           VARCHAR(200) NOT NULL,
    category_code  INTEGER,
    category       VARCHAR(60)  NOT NULL DEFAULT 'Other',
    unit_price     NUMERIC(10, 2),
    hot_item       BOOLEAN      NOT NULL DEFAULT FALSE,
    disabled       BOOLEAN      NOT NULL DEFAULT FALSE,
    row_hash       CHAR(32),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_products_name ON products (lower(name));

CREATE TABLE orders (
    id                BIGSERIAL PRIMARY KEY,
    source            VARCHAR(8)   NOT NULL CHECK (source IN ('EXCEL', 'POS')),   -- historical import vs live POS sync
    external_id       VARCHAR(64)  NOT NULL,                                       -- header GID (EXCEL) or POS order id (POS)
    order_no          VARCHAR(40),
    order_ts          TIMESTAMP    NOT NULL,
    business_date     DATE         NOT NULL,
    hour_of_day       SMALLINT     NOT NULL,
    channel           VARCHAR(12)  NOT NULL CHECK (channel IN ('Counter', 'Dine-in', 'Carry-out')),
    order_type_raw    VARCHAR(40),
    status            VARCHAR(12)  NOT NULL CHECK (status IN ('Paid', 'Cancelled', 'New')),
    discount          NUMERIC(10, 2) NOT NULL DEFAULT 0,
    tax_percent       NUMERIC(6, 3),
    void_reason       VARCHAR(60),
    customer_ref      VARCHAR(40),                                                  -- POS customer id only; names/phones/e-mails are never imported
    row_hash          CHAR(32)     NOT NULL,
    import_id         BIGINT REFERENCES upload_history (id) ON DELETE SET NULL,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_orders_source_external UNIQUE (source, external_id)
);
CREATE INDEX idx_orders_business_date ON orders (business_date);
CREATE INDEX idx_orders_ts ON orders (order_ts DESC);
CREATE INDEX idx_orders_status ON orders (status);

CREATE TABLE order_items (
    id          BIGSERIAL PRIMARY KEY,
    order_id    BIGINT        NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    source_gid  BIGINT,                                   -- detail GID in the export (NULL for live POS lines)
    product_id  BIGINT        NOT NULL REFERENCES products (id),
    qty         NUMERIC(10, 3) NOT NULL,
    unit_price  NUMERIC(10, 2) NOT NULL,
    status      VARCHAR(12)   NOT NULL DEFAULT 'New',      -- New | Void
    void_reason VARCHAR(60),
    CONSTRAINT uq_order_items_gid UNIQUE (order_id, source_gid)
);
CREATE INDEX idx_order_items_order ON order_items (order_id);
CREATE INDEX idx_order_items_product ON order_items (product_id);

CREATE TABLE payment_headers (
    id              BIGSERIAL PRIMARY KEY,
    order_id        BIGINT NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    source_gid      BIGINT,
    bill_amount     NUMERIC(12, 2) NOT NULL DEFAULT 0,
    tax_amount      NUMERIC(12, 2) NOT NULL DEFAULT 0,
    coupon_amount   NUMERIC(12, 2) NOT NULL DEFAULT 0,
    service_charge  NUMERIC(12, 2) NOT NULL DEFAULT 0,
    total_amount    NUMERIC(12, 2) NOT NULL DEFAULT 0,
    CONSTRAINT uq_payment_headers_gid UNIQUE (order_id, source_gid)
);
CREATE INDEX idx_payment_headers_order ON payment_headers (order_id);

CREATE TABLE payment_details (
    id                 BIGSERIAL PRIMARY KEY,
    payment_header_id  BIGINT NOT NULL REFERENCES payment_headers (id) ON DELETE CASCADE,
    source_gid         BIGINT,
    method             VARCHAR(30) NOT NULL,                -- as exported: CreditCard, Cash, Check, GiftCert...
    method_group       VARCHAR(5)  NOT NULL CHECK (method_group IN ('card', 'cash', 'other')),
    card_type          VARCHAR(30),
    amount             NUMERIC(12, 2) NOT NULL DEFAULT 0,
    change_amount      NUMERIC(12, 2) NOT NULL DEFAULT 0,
    tip_amount         NUMERIC(12, 2) NOT NULL DEFAULT 0,
    CONSTRAINT uq_payment_details_gid UNIQUE (payment_header_id, source_gid)
);
CREATE INDEX idx_payment_details_header ON payment_details (payment_header_id);

CREATE TABLE vendors (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(200) NOT NULL,
    name_key    VARCHAR(200) NOT NULL UNIQUE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE invoices (
    id                BIGSERIAL PRIMARY KEY,
    vendor_id         BIGINT REFERENCES vendors (id),
    invoice_number    VARCHAR(80),
    invoice_date      DATE,
    due_date          DATE,
    subtotal          NUMERIC(12, 2),
    tax               NUMERIC(12, 2),
    total             NUMERIC(12, 2),
    currency          CHAR(3)      NOT NULL DEFAULT 'USD',
    payment_status    VARCHAR(10)  NOT NULL DEFAULT 'UNKNOWN' CHECK (payment_status IN ('PAID', 'UNPAID', 'UNKNOWN')),
    status            VARCHAR(12)  NOT NULL CHECK (status IN ('EXTRACTED', 'NEEDS_REVIEW', 'CONFIRMED', 'FAILED')),
    confidence        VARCHAR(6)   NOT NULL DEFAULT 'low',
    extraction_method VARCHAR(5)   NOT NULL DEFAULT 'TEXT' CHECK (extraction_method IN ('TEXT', 'OCR')),
    warnings          TEXT,
    file_name         VARCHAR(255) NOT NULL,
    file_sha256       CHAR(64)     NOT NULL UNIQUE,
    upload_id         BIGINT REFERENCES upload_history (id) ON DELETE SET NULL,
    uploaded_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    reviewed_at       TIMESTAMPTZ
);
CREATE UNIQUE INDEX uq_invoices_vendor_number ON invoices (vendor_id, lower(invoice_number)) WHERE vendor_id IS NOT NULL AND invoice_number IS NOT NULL;
CREATE INDEX idx_invoices_date ON invoices (invoice_date);

CREATE TABLE invoice_items (
    id          BIGSERIAL PRIMARY KEY,
    invoice_id  BIGINT NOT NULL REFERENCES invoices (id) ON DELETE CASCADE,
    line_no     INTEGER NOT NULL,
    description VARCHAR(300) NOT NULL,
    qty         NUMERIC(12, 3),
    unit_price  NUMERIC(12, 2),
    amount      NUMERIC(12, 2)
);
CREATE INDEX idx_invoice_items_invoice ON invoice_items (invoice_id);

-- Original PDF kept in the database so it survives container restarts and is covered by the DB backup.
CREATE TABLE invoice_files (
    invoice_id   BIGINT PRIMARY KEY REFERENCES invoices (id) ON DELETE CASCADE,
    content      BYTEA        NOT NULL,
    content_type VARCHAR(60)  NOT NULL DEFAULT 'application/pdf',
    size_bytes   BIGINT       NOT NULL
);

CREATE TABLE pos_integrations (
    id              BIGSERIAL PRIMARY KEY,
    code            VARCHAR(30)  NOT NULL UNIQUE,
    name            VARCHAR(100) NOT NULL,
    mode            VARCHAR(10)  NOT NULL CHECK (mode IN ('WEBHOOK', 'POLLING', 'FILE')),
    enabled         BOOLEAN      NOT NULL DEFAULT FALSE,
    status          VARCHAR(15)  NOT NULL DEFAULT 'NOT_CONNECTED' CHECK (status IN ('NOT_CONNECTED', 'CONNECTED', 'ERROR')),
    last_success_at TIMESTAMPTZ,
    last_event_at   TIMESTAMP,                       -- order_ts of the newest order received (business local time)
    last_error      TEXT,
    failed_count    INTEGER      NOT NULL DEFAULT 0
);
INSERT INTO pos_integrations (code, name, mode) VALUES ('primary', 'Restaurant POS', 'WEBHOOK');

CREATE TABLE pos_sync_logs (
    id              BIGSERIAL PRIMARY KEY,
    integration_id  BIGINT      NOT NULL REFERENCES pos_integrations (id),
    received_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    kind            VARCHAR(10) NOT NULL CHECK (kind IN ('WEBHOOK', 'POLL', 'FILE', 'MANUAL', 'RETRY')),
    status          VARCHAR(10) NOT NULL CHECK (status IN ('SUCCESS', 'PARTIAL', 'FAILED')),
    orders_received INTEGER     NOT NULL DEFAULT 0,
    accepted        INTEGER     NOT NULL DEFAULT 0,
    duplicates      INTEGER     NOT NULL DEFAULT 0,
    failed          INTEGER     NOT NULL DEFAULT 0,
    error           TEXT,
    payload         TEXT,                             -- raw body, kept only for FAILED/PARTIAL events so they can be retried
    retried_at      TIMESTAMPTZ
);
CREATE INDEX idx_pos_sync_logs_received ON pos_sync_logs (received_at DESC);
