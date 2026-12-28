package com.atlaso.service

import com.atlaso.repository.OrderRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Renders an order's print PDF AFTER payment, so checkout never waits on a ~1 minute render.
 *
 * Kicked off after the order commits ([renderForOrderAsync], from both the paid and free order
 * paths). [sweep] retries anything left pending, e.g. a render cut short by a deploy, and the
 * admin re-render endpoint calls [renderForOrder] directly. A render marks the order as started,
 * so the sweep doesn't pile a second render onto one that's merely slow. The book is locked once
 * ordered, so a late render still prints exactly what was bought. Re-rendering is idempotent (same output,
 * same key).
 */
@Service
class PrintPdfJob(
    private val orderRepository: OrderRepository,
    private val pdfExportService: PdfExportService,
    private val slackNotifier: SlackNotifier,
) {
    private val logger = LoggerFactory.getLogger(PrintPdfJob::class.java)

    companion object {
        const val MAX_ATTEMPTS = 3
        /** Leave fresh orders to the post-commit render before the sweep picks them up. */
        private val SWEEP_GRACE: Duration = Duration.ofMinutes(10)
        /**
         * A render that started this long ago without finishing is presumed dead (e.g. a deploy
         * restarted the app mid-render) and becomes eligible for the sweep again. Renders normally
         * take well under a minute; this leaves room for a very slow storage link.
         */
        val STALE_RENDER: Duration = Duration.ofMinutes(30)
    }

    @Async("printPdfExecutor")
    fun renderForOrderAsync(orderId: UUID) {
        renderForOrder(orderId)
    }

    /**
     * Renders the print PDF for [orderId] and marks the order done. Returns the outcome, or null if
     * the render failed (attempt counted; alerts #orders once attempts run out). Never throws.
     */
    fun renderForOrder(orderId: UUID): PrintRenderOutcome? {
        val order = orderRepository.findById(orderId).orElse(null) ?: return null
        val bookId = order.bookId ?: run {
            logger.error("Order ATL-{} has no book; nothing to render", order.number)
            return null
        }
        val started = System.currentTimeMillis()
        // Targeted updates throughout (never save the whole order): the render takes a while, and
        // writing back this stale copy would undo anything changed meanwhile, e.g. admin costs.
        orderRepository.markPrintPdfStarted(orderId, Instant.now())
        logger.info("Print PDF for ATL-{} (book {}): rendering", order.number, bookId)
        return try {
            val outcome = pdfExportService.exportForOrder(bookId)
            orderRepository.markPrintPdfDone(orderId, Instant.now())
            logger.info("Print PDF for ATL-{} (book {}): {} in {} ms", order.number, bookId, outcome, System.currentTimeMillis() - started)
            if (outcome == PrintRenderOutcome.RENDERED_TEXT_COVER) {
                slackNotifier.notifyPrintPdfIssue(order.number, "no cover image was uploaded at checkout, so it was rendered with a plain-text cover. Check before printing.")
            }
            outcome
        } catch (e: Exception) {
            orderRepository.recordPrintPdfFailure(orderId)
            val attempts = orderRepository.findPrintPdfAttempts(orderId) ?: (order.printPdfAttempts + 1)
            logger.error("Print PDF render failed for ATL-{} (attempt {}/{})", order.number, attempts, MAX_ATTEMPTS, e)
            if (attempts == MAX_ATTEMPTS) {
                slackNotifier.notifyPrintPdfIssue(order.number, "render failed $MAX_ATTEMPTS times (${e.message}). Re-render from the admin API: POST /api/admin/orders/${order.id}/render-pdf")
            }
            null
        }
    }

    /** Retries orders whose print PDF is still pending (render failed, or cut off and gone stale). */
    @Scheduled(fixedDelay = 600_000L, initialDelay = 180_000L) // every 10 min, 3 min after start
    fun sweep() {
        val now = Instant.now()
        val pending = orderRepository.findPendingPrintPdf(MAX_ATTEMPTS, now.minus(SWEEP_GRACE), now.minus(STALE_RENDER))
        if (pending.isEmpty()) return
        logger.info("Print PDF sweep: {} pending order(s)", pending.size)
        pending.forEach { renderForOrder(it.id!!) }
    }
}
