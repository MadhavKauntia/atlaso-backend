-- The print PDF is now rendered AFTER payment, in the background, instead of blocking checkout.
-- print_pdf_at marks when it was rendered for the order; print_pdf_attempts caps the retry sweep.
ALTER TABLE orders
    ADD COLUMN print_pdf_at TIMESTAMP,
    ADD COLUMN print_pdf_attempts INTEGER NOT NULL DEFAULT 0;

-- Existing orders were exported before payment under the old flow (and some have hand-uploaded
-- covers), so mark them done: the sweep must never re-render them.
UPDATE orders SET print_pdf_at = created_at;
