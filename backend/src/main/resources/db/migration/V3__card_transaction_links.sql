-- Step 2 of the card integration: the card report (card_transactions) stays as imported; this derived table maps each transaction to POS data.
-- Nothing in orders / payment_* is touched, so no sales figure can change. The table is rebuilt after every card or POS upload.
CREATE TABLE card_transaction_links (
    card_transaction_id BIGINT PRIMARY KEY REFERENCES card_transactions (id) ON DELETE CASCADE,
    pos_order_id        BIGINT REFERENCES orders (id) ON DELETE SET NULL,
    pos_order_no        VARCHAR(40),                                   -- only set when exactly one POS card payment shares the date and amount
    match_type          VARCHAR(9) NOT NULL CHECK (match_type IN ('UNIQUE', 'AMBIGUOUS', 'NONE')),
    candidates          INTEGER    NOT NULL DEFAULT 0,                 -- how many POS orders share the date and amount
    visits              INTEGER    NOT NULL DEFAULT 0,                 -- non-voided transactions on the same masked card
    loyalty             VARCHAR(6) NOT NULL CHECK (loyalty IN ('New', 'Repeat', 'Loyal')),
    refreshed_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_card_links_match ON card_transaction_links (match_type);
CREATE INDEX idx_card_links_visits ON card_transaction_links (visits);

INSERT INTO card_transaction_links (card_transaction_id, pos_order_id, pos_order_no, match_type, candidates, visits, loyalty)
SELECT c.id,
       CASE WHEN p.n = 1 THEN p.order_id END,
       CASE WHEN p.n = 1 THEN p.order_no END,
       CASE WHEN p.n = 1 THEN 'UNIQUE' WHEN p.n > 1 THEN 'AMBIGUOUS' ELSE 'NONE' END,
       coalesce(p.n, 0),
       coalesce(v.visits, 0),
       CASE WHEN coalesce(v.visits, 0) >= 5 THEN 'Loyal' WHEN coalesce(v.visits, 0) >= 2 THEN 'Repeat' ELSE 'New' END
FROM card_transactions c
LEFT JOIN (SELECT o.business_date AS d, pd.amount AS a, count(DISTINCT o.id) AS n, min(o.id) AS order_id, min(o.order_no) AS order_no
           FROM orders o JOIN payment_headers ph ON ph.order_id = o.id JOIN payment_details pd ON pd.payment_header_id = ph.id
           WHERE o.status = 'Paid' AND pd.method_group = 'card' GROUP BY o.business_date, pd.amount) p ON p.d = c.tran_date AND p.a = c.amount
LEFT JOIN (SELECT card_number, count(*) AS visits FROM card_transactions WHERE NOT voided GROUP BY card_number) v ON v.card_number = c.card_number;
