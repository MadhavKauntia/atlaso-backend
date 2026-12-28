-- When the current print PDF render for an order started. The retry sweep skips an order whose
-- render started recently (it's still running, just slow), and retries it once it's gone stale
-- (e.g. a deploy killed it mid-render). Cleared again if the render fails.
ALTER TABLE orders ADD COLUMN print_pdf_started_at TIMESTAMP;
