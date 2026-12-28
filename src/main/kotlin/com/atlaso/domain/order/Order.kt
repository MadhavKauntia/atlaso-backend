package com.atlaso.domain.order

import com.atlaso.domain.trip.Trip
import jakarta.persistence.*
import org.hibernate.annotations.CreationTimestamp
import java.time.Instant
import java.util.UUID

/**
 * A paid order. Created when a Razorpay payment is verified; backs the
 * downloadable payment receipt.
 */
@Entity
@Table(name = "orders")
data class Order(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,

    /** Sequential human-facing number; rendered as ATL-{number} / ATL-R-{number}. */
    @Column(nullable = false)
    val number: Long,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "trip_id", nullable = false)
    val trip: Trip,

    @Column(name = "book_id")
    val bookId: UUID? = null,

    @Column(name = "book_title", length = 255)
    val bookTitle: String? = null,

    @Column(name = "razorpay_order_id", length = 64)
    val razorpayOrderId: String? = null,

    @Column(name = "razorpay_payment_id", length = 64)
    val razorpayPaymentId: String? = null,

    @Column(name = "payment_method", length = 32)
    val paymentMethod: String? = null,

    @Column(name = "amount_minor", nullable = false)
    val amountMinor: Long,

    @Column(nullable = false, length = 8)
    val currency: String = "INR",

    @Column(nullable = false)
    val quantity: Int = 1,

    @Column(name = "customer_name", length = 255)
    val customerName: String? = null,

    @Column(name = "customer_email", length = 255)
    val customerEmail: String? = null,

    @Column(name = "address_line1", length = 255)
    val addressLine1: String? = null,

    @Column(name = "address_line2", length = 255)
    val addressLine2: String? = null,

    @Column(length = 128)
    val city: String? = null,

    @Column(length = 128)
    val state: String? = null,

    @Column(length = 32)
    val pincode: String? = null,

    @Column(name = "ship_country", length = 64)
    val shipCountry: String? = null,

    @Column(length = 32)
    val phone: String? = null,

    @Column(name = "coupon_code", length = 64)
    val couponCode: String? = null,

    @Column(name = "razorpay_offer_id", length = 64)
    val razorpayOfferId: String? = null,

    /** Saving applied via the coupon (list amount - captured amount), in paise. */
    @Column(name = "discount_minor")
    val discountMinor: Long? = null,

    /** Partner (B2B) co-brand from the coupon, lowercase — printed as "atlaso x <name>" on the back cover. */
    @Column(name = "partner_name", length = 16)
    val partnerName: String? = null,

    @Column(nullable = false, length = 32)
    var status: String = "PAID",

    @Column(name = "tracking_number", length = 128)
    var trackingNumber: String? = null,

    @Column(name = "shipped_at")
    var shippedAt: Instant? = null,

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant? = null,

    /** When the print PDF was rendered for this order (after payment). Null = still pending. */
    @Column(name = "print_pdf_at")
    var printPdfAt: Instant? = null,

    /** When the in-flight print PDF render started; the sweep leaves it alone until it goes stale. Null = none running. */
    @Column(name = "print_pdf_started_at")
    var printPdfStartedAt: Instant? = null,

    /** Failed background render attempts; the retry sweep stops at [com.atlaso.service.PrintPdfJob.MAX_ATTEMPTS]. */
    @Column(name = "print_pdf_attempts", nullable = false)
    var printPdfAttempts: Int = 0,

    /** Fulfilment costs entered from the admin panel, in paise. Null = not entered yet. */
    @Column(name = "print_cost_minor")
    var printCostMinor: Long? = null,

    @Column(name = "packing_cost_minor")
    var packingCostMinor: Long? = null,

    @Column(name = "shipping_cost_minor")
    var shippingCostMinor: Long? = null,

    /** Razorpay's fee on the payment, GST included, in paise. 0 for free orders; null = unknown. */
    @Column(name = "razorpay_fee_minor")
    var razorpayFeeMinor: Long? = null,
)
