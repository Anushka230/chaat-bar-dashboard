-- Online store: customer orders placed on the public storefront are ordinary rows in `orders`
-- (source = 'WEB'), so every existing chart, report and the Orders page include them.
-- `web_orders` holds only what is specific to the storefront.
ALTER TABLE orders DROP CONSTRAINT orders_source_check;
ALTER TABLE orders ADD CONSTRAINT orders_source_check CHECK (source IN ('EXCEL', 'POS', 'WEB'));

CREATE SEQUENCE web_order_seq START 1001;

CREATE TABLE web_orders (
    order_id       BIGINT PRIMARY KEY REFERENCES orders (id) ON DELETE CASCADE,
    customer_name  VARCHAR(40)  NOT NULL,                     -- first name only, for calling the order out at pickup
    fulfilment     VARCHAR(10)  NOT NULL CHECK (fulfilment IN ('Pickup', 'Dine-in')),
    payment_choice VARCHAR(10)  NOT NULL CHECK (payment_choice IN ('online', 'pickup')),
    note           VARCHAR(200),
    subtotal       NUMERIC(12, 2) NOT NULL,
    tax            NUMERIC(12, 2) NOT NULL,
    total          NUMERIC(12, 2) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);
