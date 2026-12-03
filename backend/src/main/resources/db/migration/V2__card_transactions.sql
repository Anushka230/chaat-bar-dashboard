-- Credit-card transactions from the card processor's "Merchant Report with Details" (sheet "Full Card Trans Data").
-- Kept apart from orders/payments on purpose: these rows are processor records, not sales, so they can never change a sales or payment total.
-- The processor already masks the card number (first 6 and last 4 digits); the database refuses a full number.
CREATE TABLE card_transactions (
    id           BIGSERIAL PRIMARY KEY,
    upload_id    BIGINT,
    detail_no    INTEGER,                         -- "Detail #" (the processor's batch line number: NOT unique on its own)
    card_number  VARCHAR(30)   NOT NULL,
    tokenized    BOOLEAN       NOT NULL DEFAULT FALSE,
    tran_date    DATE          NOT NULL,
    amount       NUMERIC(12,2) NOT NULL,
    auth_code    VARCHAR(60),
    tran_ref     VARCHAR(60),
    entry_mode   VARCHAR(120),
    terminal_id  VARCHAR(60),
    auth_amount  NUMERIC(12,2),
    auth_date    DATE,
    network_id   VARCHAR(60),
    voided       BOOLEAN       NOT NULL DEFAULT FALSE,
    input_method VARCHAR(120),
    row_key      CHAR(64)      NOT NULL UNIQUE,   -- sha256 of the row's fields (+ occurrence): importing the same line twice is a no-op
    CONSTRAINT ck_card_number_masked CHECK (card_number !~ '^[0-9]{13,19}$')
);
CREATE INDEX idx_card_tx_date ON card_transactions (tran_date);
