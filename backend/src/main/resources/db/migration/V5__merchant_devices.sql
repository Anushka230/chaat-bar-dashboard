-- "Merchant System Details" workbook: the hardware that runs the shop (POS terminal, printers, ...).
-- Step 1 columns hold the sheet's values as written; Step 2 columns are derived from them.
CREATE TABLE merchant_devices (
    id                 BIGSERIAL PRIMARY KEY,
    upload_id          BIGINT REFERENCES upload_history (id) ON DELETE SET NULL,
    -- step 1: as in the sheet
    sr_no              INTEGER,                      -- "Sr#" (blank for some rows)
    category           VARCHAR(60)  NOT NULL,
    device_type        VARCHAR(200) NOT NULL,
    description        VARCHAR(300) NOT NULL,        -- "Device Description /Details (Merchant System)"
    hardware_type      VARCHAR(40)  NOT NULL,        -- "External Device" / "Internal Device"
    -- step 2: derived
    device_type_clean  VARCHAR(200) NOT NULL,        -- whitespace tidied
    is_external        BOOLEAN      NOT NULL,        -- plugged-in hardware vs a software/virtual device
    row_key            CHAR(64)     NOT NULL UNIQUE, -- sha256 of the row: the same row is never stored twice
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_merchant_devices_category ON merchant_devices (category);
