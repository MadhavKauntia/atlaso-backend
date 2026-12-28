-- What we spent fulfilling each order, entered by hand from the admin panel (paise, like amount_minor).
-- Null = not entered yet, distinct from a real zero.
ALTER TABLE orders ADD COLUMN print_cost_minor BIGINT;
ALTER TABLE orders ADD COLUMN packing_cost_minor BIGINT;
ALTER TABLE orders ADD COLUMN shipping_cost_minor BIGINT;
