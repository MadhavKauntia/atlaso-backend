package com.atlaso.service

import com.atlaso.domain.order.Order
import com.atlaso.domain.trip.Trip
import com.atlaso.domain.trip.TripStatus
import com.atlaso.repository.OrderRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.UUID

class PrintPdfJobTest {

    private val orderRepo = mock<OrderRepository>()
    private val pdfExport = mock<PdfExportService>()
    private val slack = mock<SlackNotifier>()
    private val job = PrintPdfJob(orderRepo, pdfExport, slack)

    private val bookId = UUID.randomUUID()
    private fun order(attempts: Int = 0) = Order(
        id = UUID.randomUUID(), number = 42L, trip = Trip(id = UUID.randomUUID(), name = "T", status = TripStatus.ORDERED),
        amountMinor = 269910L, bookId = bookId, printPdfAttempts = attempts,
    ).also { whenever(orderRepo.findById(it.id!!)).thenReturn(Optional.of(it)) }

    @Test
    fun `a successful render marks the order started, then done, without alerting`() {
        val o = order()
        whenever(pdfExport.exportForOrder(bookId)).thenReturn(PrintRenderOutcome.RENDERED)

        assertEquals(PrintRenderOutcome.RENDERED, job.renderForOrder(o.id!!))

        inOrder(orderRepo, pdfExport) {
            verify(orderRepo).markPrintPdfStarted(eq(o.id!!), any())
            verify(pdfExport).exportForOrder(bookId)
            verify(orderRepo).markPrintPdfDone(eq(o.id!!), any())
        }
        verifyNoInteractions(slack)
    }

    @Test
    fun `never writes back the whole order, so changes made during a long render survive`() {
        val o = order()
        whenever(pdfExport.exportForOrder(bookId)).thenReturn(PrintRenderOutcome.RENDERED)
        job.renderForOrder(o.id!!)

        val failing = order()
        whenever(pdfExport.exportForOrder(bookId)).thenThrow(RuntimeException("boom"))
        whenever(orderRepo.findPrintPdfAttempts(failing.id!!)).thenReturn(1)
        job.renderForOrder(failing.id!!)

        // Neither outcome saves the (stale) entity: only targeted column updates.
        verify(orderRepo, never()).save(any<Order>())
    }

    @Test
    fun `a text-cover render is marked done but flagged to ops`() {
        val o = order()
        whenever(pdfExport.exportForOrder(bookId)).thenReturn(PrintRenderOutcome.RENDERED_TEXT_COVER)

        job.renderForOrder(o.id!!)
        verify(orderRepo).markPrintPdfDone(eq(o.id!!), any())
        verify(slack).notifyPrintPdfIssue(eq(42L), any())
    }

    @Test
    fun `a failure counts the attempt and stays pending, alerting only when attempts run out`() {
        val first = order(attempts = 0)
        whenever(pdfExport.exportForOrder(bookId)).thenThrow(RuntimeException("boom"))
        whenever(orderRepo.findPrintPdfAttempts(first.id!!)).thenReturn(1)

        assertNull(job.renderForOrder(first.id!!))
        verify(orderRepo).recordPrintPdfFailure(first.id!!)
        verify(orderRepo, never()).markPrintPdfDone(any(), any())
        verifyNoInteractions(slack)

        val last = order(attempts = PrintPdfJob.MAX_ATTEMPTS - 1)
        whenever(orderRepo.findPrintPdfAttempts(last.id!!)).thenReturn(PrintPdfJob.MAX_ATTEMPTS)
        job.renderForOrder(last.id!!)
        verify(slack).notifyPrintPdfIssue(eq(42L), argThat { contains("render-pdf") })
    }

    @Test
    fun `the sweep renders every pending order, skipping renders still in flight`() {
        val a = order(); val b = order()
        val staleBefore = argumentCaptor<Instant>()
        whenever(orderRepo.findPendingPrintPdf(eq(PrintPdfJob.MAX_ATTEMPTS), any(), staleBefore.capture())).thenReturn(listOf(a, b))
        whenever(pdfExport.exportForOrder(bookId)).thenReturn(PrintRenderOutcome.RENDERED)

        val before = Instant.now()
        job.sweep()

        verify(pdfExport, times(2)).exportForOrder(bookId)
        // Only renders started more than STALE_RENDER ago count as dead and get retried.
        val cutoff = Duration.between(staleBefore.firstValue, before)
        assertTrue(cutoff >= PrintPdfJob.STALE_RENDER.minusSeconds(1) && cutoff <= PrintPdfJob.STALE_RENDER.plusSeconds(1), "cutoff $cutoff")
    }
}
