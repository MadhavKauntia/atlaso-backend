package com.atlaso.controller.dto

import com.atlaso.domain.book.BookStatus
import com.atlaso.domain.order.Order
import java.time.Instant
import java.util.UUID

data class ShipRequest(val trackingNumber: String? = null)

/** Fulfilment costs for an order, in paise. Each value replaces the stored one; null clears it. */
data class OrderCostsRequest(
    val printCostMinor: Long? = null,
    val packingCostMinor: Long? = null,
    val shippingCostMinor: Long? = null,
    val razorpayFeeMinor: Long? = null,
)

/** Either an existing [couponCode], or [generateCoupon] for a fresh single-use code on the nudge offer. Neither = no coupon. */
data class NudgeRequest(val couponCode: String? = null, val generateCoupon: Boolean = false)

data class NudgeResult(
    val tripId: UUID,
    val email: String,
    val bookId: UUID,
    val couponCode: String?,
    val finalPriceMinor: Long?,
)

data class AdminOrderDto(
    val id: UUID,
    val number: Long,
    val status: String,
    val createdAt: Instant?,
    val shippedAt: Instant?,
    val trackingNumber: String?,
    val bookTitle: String?,
    val bookId: UUID?,
    val tripId: UUID,
    val quantity: Int,
    val amountMinor: Long,
    val currency: String,
    val paymentMethod: String?,
    val razorpayPaymentId: String?,
    val razorpayOrderId: String?,
    val customerName: String?,
    val customerEmail: String?,
    val addressLine1: String?,
    val addressLine2: String?,
    val city: String?,
    val state: String?,
    val pincode: String?,
    val country: String?,
    val phone: String?,
    val couponCode: String?,
    /** B2B co-brand — back cover reads "atlaso x <partnerName>". */
    val partnerName: String?,
    val printCostMinor: Long?,
    val packingCostMinor: Long?,
    val shippingCostMinor: Long?,
    val razorpayFeeMinor: Long?,
) {
    companion object {
        fun from(o: Order) = AdminOrderDto(
            id = o.id!!,
            number = o.number,
            status = o.status,
            createdAt = o.createdAt,
            shippedAt = o.shippedAt,
            trackingNumber = o.trackingNumber,
            bookTitle = o.bookTitle,
            bookId = o.bookId,
            tripId = o.trip.id!!,
            quantity = o.quantity,
            amountMinor = o.amountMinor,
            currency = o.currency,
            paymentMethod = o.paymentMethod,
            razorpayPaymentId = o.razorpayPaymentId,
            razorpayOrderId = o.razorpayOrderId,
            customerName = o.customerName,
            customerEmail = o.customerEmail,
            addressLine1 = o.addressLine1,
            addressLine2 = o.addressLine2,
            city = o.city,
            state = o.state,
            pincode = o.pincode,
            country = o.shipCountry,
            phone = o.phone,
            couponCode = o.couponCode,
            partnerName = o.partnerName,
            printCostMinor = o.printCostMinor,
            packingCostMinor = o.packingCostMinor,
            shippingCostMinor = o.shippingCostMinor,
            razorpayFeeMinor = o.razorpayFeeMinor,
        )
    }
}

/** A book in the admin list. [latest] marks the trip's newest version (the one the customer sees). */
data class AdminBookDto(
    val id: UUID,
    val tripId: UUID,
    val version: Int,
    val title: String,
    val status: BookStatus,
    val generatedAt: Instant?,
    val ownerEmail: String?,
    val ownerName: String?,
    val pageCount: Int,
    val latest: Boolean,
    /** Set when this exact book was ordered. */
    val orderNumber: Long?,
)

/** Everything the read-only book preview needs: the book as the customer API returns it, plus its trip's photos. */
data class AdminBookPreviewDto(
    val book: BookResponse,
    val photos: List<PhotoResponse>,
    val ownerEmail: String?,
    val ownerName: String?,
    val latest: Boolean,
    val orderNumber: Long?,
)
