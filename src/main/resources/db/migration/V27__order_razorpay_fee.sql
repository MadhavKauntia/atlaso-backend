-- Razorpay's fee on the order's payment, GST included (the payment entity's `fee`), in paise.
-- Filled at payment time; older orders are fetched or typed in from the admin panel. Null = unknown.
ALTER TABLE orders ADD COLUMN razorpay_fee_minor BIGINT;
