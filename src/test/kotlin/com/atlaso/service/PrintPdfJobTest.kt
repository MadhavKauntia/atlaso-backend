package com.atlaso.service

import com.atlaso.domain.order.Order
import com.atlaso.domain.trip.Trip
import com.atlaso.domain.trip.TripStatus
import com.atlaso.repository.OrderRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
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
    fun `a successful render marks the order done without alerting`() {
        val o = order()
        whenever(pdfExport.exportForOrder(bookId)).thenReturn(PrintRenderOutcome.RENDERED)

        assertEquals(PrintRenderOutcome.RENDERED, job.renderForOrder(o.id!!))
        assertNotNull(o.printPdfAt)
        verify(orderRepo).save(o)
        verifyNoInteractions(slack)
    }

    @Test
    fun `a text-cover render is marked done but flagged to ops`() {
        val o = order()
        whenever(pdfExport.exportForOrder(bookId)).thenReturn(PrintRenderOutcome.RENDERED_TEXT_COVER)

        job.renderForOrder(o.id!!)
        assertNotNull(o.printPdfAt)
        verify(slack).notifyPrintPdfIssue(eq(42L), any())
    }

    @Test
    fun `a failure counts the attempt and stays pending, alerting only when attempts run out`() {
        val first = order(attempts = 0)
        whenever(pdfExport.exportForOrder(bookId)).thenThrow(RuntimeException("boom"))

        assertNull(job.renderForOrder(first.id!!))
        assertEquals(1, first.printPdfAttempts)
        assertNull(first.printPdfAt)
        verifyNoInteractions(slack)

        val last = order(attempts = PrintPdfJob.MAX_ATTEMPTS - 1)
        job.renderForOrder(last.id!!)
        assertEquals(PrintPdfJob.MAX_ATTEMPTS, last.printPdfAttempts)
        verify(slack).notifyPrintPdfIssue(eq(42L), argThat { contains("render-pdf") })
    }

    @Test
    fun `the sweep renders every pending order`() {
        val a = order(); val b = order()
        whenever(orderRepo.findPendingPrintPdf(eq(PrintPdfJob.MAX_ATTEMPTS), any())).thenReturn(listOf(a, b))
        whenever(pdfExport.exportForOrder(bookId)).thenReturn(PrintRenderOutcome.RENDERED)

        job.sweep()
        verify(pdfExport, times(2)).exportForOrder(bookId)
    }
}
