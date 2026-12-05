-- Tips: the amount itself lives where it always has, in payment_details.tip_amount (Excel imports and the POS feed already fill it).
-- Only the online store needs two extra columns: a pay-at-counter order has no payment row until the owner settles it, so its tip waits here.
ALTER TABLE web_orders
    ADD COLUMN tip        NUMERIC(12, 2) NOT NULL DEFAULT 0 CHECK (tip >= 0 AND tip <= 500),
    ADD COLUMN tip_choice VARCHAR(8)     NOT NULL DEFAULT 'none' CHECK (tip_choice IN ('none', '5', '10', '15', 'custom'));
