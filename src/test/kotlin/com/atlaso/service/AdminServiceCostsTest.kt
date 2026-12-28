package com.atlaso.service

import com.atlaso.domain.order.Order
import com.atlaso.domain.trip.Trip
import com.atlaso.domain.trip.TripStatus
import com.atlaso.controller.PhotoResponseFactory
import com.atlaso.repository.BookRepository
import com.atlaso.repository.OrderRepository
import com.atlaso.repository.PhotoRepository
import com.atlaso.repository.TripRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Optional
import java.util.UUID

class AdminServiceCostsTest {
    private val orderRepo = mock<OrderRepository>()
    private val svc = AdminService(
        orderRepo, mock<BookRepository>(), mock<ReceiptRenderer>(), mock<PrintPdfStore>(), mock<PhotoRepository>(),
        mock<PhotoResponseFactory>(), mock<TripRepository>(), mock<CouponService>(), mock<EmailService>(),
        "", 10, 7, 30000,
    )
    private val id = UUID.randomUUID()
    private val order = Order(id = id, number = 10014L, trip = Trip(id = UUID.randomUUID(), name = "T", status = TripStatus.ORDERED), amountMinor = 299900L)

    @Test
    fun `stores the costs and returns them`() {
        whenever(orderRepo.findById(id)).thenReturn(Optional.of(order))
        whenever(orderRepo.save(any<Order>())).thenAnswer { it.arguments[0] }

        val dto = svc.updateCosts(id, 120000, 15000, null)

        assertEquals(120000L, dto.printCostMinor)
        assertEquals(15000L, dto.packingCostMinor)
        assertNull(dto.shippingCostMinor)
    }

    @Test
    fun `null clears a previously entered cost`() {
        order.shippingCostMinor = 9000
        whenever(orderRepo.findById(id)).thenReturn(Optional.of(order))
        whenever(orderRepo.save(any<Order>())).thenAnswer { it.arguments[0] }

        assertNull(svc.updateCosts(id, null, null, null).shippingCostMinor)
    }

    @Test
    fun `rejects negative costs`() {
        assertThrows(IllegalArgumentException::class.java) { svc.updateCosts(id, -1, null, null) }
        verify(orderRepo, never()).save(any<Order>())
    }
}
