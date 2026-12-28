package com.atlaso.service

import com.atlaso.controller.dto.OrderCostsRequest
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
    private val payments = mock<PaymentService>()
    private val svc = AdminService(
        orderRepo, mock<BookRepository>(), mock<ReceiptRenderer>(), mock<PrintPdfStore>(), mock<PhotoRepository>(),
        mock<PhotoResponseFactory>(), mock<TripRepository>(), mock<CouponService>(), mock<EmailService>(), payments,
        "", 10, 7, 30000,
    )
    private val id = UUID.randomUUID()
    private val order = Order(id = id, number = 10014L, trip = Trip(id = UUID.randomUUID(), name = "T", status = TripStatus.ORDERED), amountMinor = 299900L)

    @Test
    fun `stores the costs and returns them`() {
        whenever(orderRepo.findById(id)).thenReturn(Optional.of(order))
        whenever(orderRepo.save(any<Order>())).thenAnswer { it.arguments[0] }

        val dto = svc.updateCosts(id, OrderCostsRequest(printCostMinor = 120000, packingCostMinor = 15000, razorpayFeeMinor = 7078))

        assertEquals(120000L, dto.printCostMinor)
        assertEquals(15000L, dto.packingCostMinor)
        assertNull(dto.shippingCostMinor)
        assertEquals(7078L, dto.razorpayFeeMinor)
    }

    @Test
    fun `null clears a previously entered cost`() {
        order.shippingCostMinor = 9000
        whenever(orderRepo.findById(id)).thenReturn(Optional.of(order))
        whenever(orderRepo.save(any<Order>())).thenAnswer { it.arguments[0] }

        assertNull(svc.updateCosts(id, OrderCostsRequest()).shippingCostMinor)
    }

    @Test
    fun `rejects negative costs`() {
        assertThrows(IllegalArgumentException::class.java) { svc.updateCosts(id, OrderCostsRequest(razorpayFeeMinor = -1)) }
        verify(orderRepo, never()).save(any<Order>())
    }

    @Test
    fun `syncs the fee from the order's Razorpay payment`() {
        whenever(orderRepo.findById(id)).thenReturn(Optional.of(order.copy(razorpayPaymentId = "pay_1")))
        whenever(orderRepo.save(any<Order>())).thenAnswer { it.arguments[0] }
        whenever(payments.fetchPayment("pay_1")).thenReturn(
            PaymentService.RazorpayPayment("upi", 299900, null, null, "captured", "order_1", "INR", feeMinor = 7078)
        )

        assertEquals(7078L, svc.syncRazorpayFee(id).razorpayFeeMinor)
    }

    @Test
    fun `refuses to sync a free order with no payment`() {
        whenever(orderRepo.findById(id)).thenReturn(Optional.of(order))
        assertThrows(IllegalArgumentException::class.java) { svc.syncRazorpayFee(id) }
    }
}
