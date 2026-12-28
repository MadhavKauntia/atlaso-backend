package com.atlaso.service

import com.atlaso.controller.PhotoResponseFactory
import com.atlaso.controller.dto.AdminBookDto
import com.atlaso.controller.dto.AdminBookPreviewDto
import com.atlaso.controller.dto.AdminOrderDto
import com.atlaso.controller.dto.BookResponse
import com.atlaso.domain.book.Book
import com.atlaso.domain.order.Order
import com.atlaso.repository.BookRepository
import com.atlaso.repository.OrderRepository
import com.atlaso.repository.PhotoRepository
import com.atlaso.repository.TripRepository
import com.atlaso.controller.dto.NudgeResult
import com.atlaso.controller.dto.OrderCostsRequest
import com.atlaso.domain.trip.TripStatus
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import com.atlaso.domain.coupon.Coupon
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class AdminService(
    private val orderRepository: OrderRepository,
    private val bookRepository: BookRepository,
    private val receiptRenderer: ReceiptRenderer,
    private val printPdfStore: PrintPdfStore,
    private val photoRepository: PhotoRepository,
    private val photoResponses: PhotoResponseFactory,
    private val tripRepository: TripRepository,
    private val couponService: CouponService,
    private val emailService: EmailService,
    private val paymentService: PaymentService,
    @Value("\${atlaso.nudge.offer-id:}") private val nudgeOfferId: String,
    @Value("\${atlaso.nudge.discount-percent:10}") private val nudgeDiscountPercent: Long,
    @Value("\${atlaso.nudge.coupon-validity-days:7}") private val nudgeCouponValidityDays: Long,
    @Value("\${atlaso.nudge.max-discount-minor:30000}") private val nudgeMaxDiscountMinor: Long,
) {
    private val logger = org.slf4j.LoggerFactory.getLogger(AdminService::class.java)

    fun listOrders(): List<AdminOrderDto> =
        orderRepository.findAllByOrderByCreatedAtDesc().map { AdminOrderDto.from(it) }

    @Transactional
    fun markShipped(orderId: UUID, trackingNumber: String?): AdminOrderDto {
        val order = orderRepository.findById(orderId).orElseThrow { RuntimeException("Order not found") }
        order.status = "SHIPPED"
        order.shippedAt = Instant.now()
        order.trackingNumber = trackingNumber?.ifBlank { null }
        val saved = orderRepository.save(order)
        logger.info("Order ATL-{} marked SHIPPED (tracking: {})", saved.number, saved.trackingNumber ?: "none")
        return AdminOrderDto.from(saved)
    }

    /** Records what an order cost us: printing, packing, shipping and the Razorpay fee. Each value replaces the stored one; null clears it. */
    @Transactional
    fun updateCosts(orderId: UUID, costs: OrderCostsRequest): AdminOrderDto {
        with(costs) {
            require(listOfNotNull(printCostMinor, packingCostMinor, shippingCostMinor, razorpayFeeMinor).all { it >= 0 }) { "Costs can't be negative" }
        }
        val order = orderRepository.findById(orderId).orElseThrow { RuntimeException("Order not found") }
        order.printCostMinor = costs.printCostMinor
        order.packingCostMinor = costs.packingCostMinor
        order.shippingCostMinor = costs.shippingCostMinor
        order.razorpayFeeMinor = costs.razorpayFeeMinor
        val saved = orderRepository.save(order)
        logger.info("Order ATL-{} costs set: {}", saved.number, costs)
        return AdminOrderDto.from(saved)
    }

    /** Pulls the Razorpay fee for an order's payment and stores it. For orders placed before the fee was recorded. */
    @Transactional
    fun syncRazorpayFee(orderId: UUID): AdminOrderDto {
        val order = orderRepository.findById(orderId).orElseThrow { RuntimeException("Order not found") }
        val paymentId = order.razorpayPaymentId
            ?: throw IllegalArgumentException("This order has no Razorpay payment")
        val fee = paymentService.fetchPayment(paymentId)?.feeMinor
            ?: throw IllegalStateException("Razorpay didn't return a fee for $paymentId, check the logs")
        order.razorpayFeeMinor = fee
        val saved = orderRepository.save(order)
        logger.info("Order ATL-{} Razorpay fee synced: {}", saved.number, fee)
        return AdminOrderDto.from(saved)
    }

    fun receiptPdf(orderId: UUID): Pair<ByteArray, String> {
        val order = orderRepository.findById(orderId).orElseThrow { RuntimeException("Order not found") }
        return receiptRenderer.render(order) to "atlaso-receipt-ATL-R-${order.number}.pdf"
    }

    /** The single print PDF for an order's book: front cover, interior pages, back cover. */
    fun bookPdf(orderId: UUID): Pair<ByteArray, String> {
        val (order, book) = orderAndBook(orderId)
        return printPdfStore.load(book) to "atlaso-${order.number}-${safeTitle(book)}.pdf"
    }

    /** Every book, newest first, flagging each trip's latest version and any book that was ordered. */
    @Transactional(readOnly = true)
    fun listBooks(): List<AdminBookDto> {
        val rows = bookRepository.findAdminRows()
        val latestVersion = rows.groupBy { it.tripId }.mapValues { (_, books) -> books.maxOf { it.version } }
        val orderNumbers = orderNumbersByBook()
        return rows.map { r ->
            AdminBookDto(
                id = r.id, tripId = r.tripId, version = r.version, title = r.title, status = r.status,
                generatedAt = r.generatedAt, ownerEmail = r.ownerEmail, ownerName = r.ownerName,
                pageCount = r.pageCount, latest = latestVersion[r.tripId] == r.version,
                orderNumber = orderNumbers[r.id],
            )
        }
    }

    /**
     * A book exactly as the customer preview loads it: the same [BookResponse] the customer book API
     * returns, plus the trip's photos in the same order and with the same direct image URLs.
     */
    @Transactional(readOnly = true)
    fun bookPreview(bookId: UUID): AdminBookPreviewDto {
        val book = bookRepository.findById(bookId).orElseThrow { BookNotFoundException(bookId) }
        val trip = book.trip
        val photos = photoRepository.findByTripId(trip.id!!)
            .sortedBy { it.metadata.takenAt ?: it.uploadedAt } // same order as the customer photo API
            .map { photoResponses.toResponse(it) }
        val latest = bookRepository.findByTripIdOrderByVersionDesc(trip.id!!).firstOrNull()?.id == book.id
        return AdminBookPreviewDto(
            book = BookResponse.from(book),
            photos = photos,
            ownerEmail = trip.user?.email,
            ownerName = trip.user?.name,
            latest = latest,
            orderNumber = orderNumbersByBook()[book.id],
        )
    }

    /**
     * Emails a trip's owner a nudge to order the book they previewed. Optionally includes a coupon:
     * either an existing [couponCode], or with [generateCoupon] a fresh single-use code tied to the
     * shared nudge Razorpay offer (NUDGE_OFFER_ID). Refuses (400) if the trip is already ordered,
     * has no book or owner email, or the coupon wouldn't apply at checkout, so we never email a code
     * that doesn't work. A generated coupon rolls back if the email fails.
     */
    @Transactional
    fun sendNudge(tripId: UUID, couponCode: String?, generateCoupon: Boolean): NudgeResult {
        val code = couponCode?.trim()?.takeIf { it.isNotEmpty() }
        require(!(code != null && generateCoupon)) { "Pass either couponCode or generateCoupon, not both" }

        val trip = tripRepository.findById(tripId).orElseThrow { TripNotFoundException(tripId) }
        require(trip.status != TripStatus.ORDERED) { "Trip is already ordered" }
        val email = trip.user?.email?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Trip has no owner email")
        val book = bookRepository.findByTripIdOrderByVersionDesc(tripId).firstOrNull()
            ?: throw IllegalArgumentException("Trip has no book")

        val offer = when {
            generateCoupon -> generatedNudgeOffer(book.title, email)
            code != null -> existingCouponOffer(code)
            else -> null
        }

        val sent = emailService.sendNudgeEmail(email, trip.user?.name, tripId, book.id!!, book.title, book.coverPhoto?.id, offer)
        logger.info("Nudge for trip {} to {} (coupon {}): sent={}", tripId, email, offer?.code ?: "none", sent)
        if (!sent) throw IllegalStateException("Brevo did not accept the nudge email, check the logs")
        return NudgeResult(tripId = tripId, email = email, bookId = book.id!!, couponCode = offer?.code, finalPriceMinor = offer?.finalPriceMinor)
    }

    /** Creates a single-use coupon on the shared nudge offer and returns it as an email offer. */
    private fun generatedNudgeOffer(bookTitle: String, email: String): NudgeOffer {
        require(nudgeOfferId.isNotBlank()) { "NUDGE_OFFER_ID is not configured" }
        val code = generateSequence { nudgeCouponCode(bookTitle, nudgeDiscountPercent) }
            .take(5).firstOrNull { couponService.findByCode(it) == null }
            ?: throw IllegalStateException("Could not generate a unique coupon code")
        val validUntil = Instant.now().plus(java.time.Duration.ofDays(nudgeCouponValidityDays))
        couponService.save(
            Coupon(
                code = code,
                razorpayOfferId = nudgeOfferId,
                description = "Nudge ${nudgeDiscountPercent}% for $email",
                discountType = "PERCENT",
                discountValue = nudgeDiscountPercent,
                maxDiscountMinor = nudgeMaxDiscountMinor, // mirrors the offer's max discount in Razorpay
                minAmountMinor = Pricing.UNIT_PRICE_MINOR, // mirrors the offer's min amount
                maxUses = 1,
                validUntil = validUntil,
            )
        )
        val discount = minOf(Pricing.UNIT_PRICE_MINOR * nudgeDiscountPercent / 100, nudgeMaxDiscountMinor)
        return NudgeOffer(code, "$nudgeDiscountPercent% off", Pricing.UNIT_PRICE_MINOR, Pricing.UNIT_PRICE_MINOR - discount, validUntil)
    }

    /** Validates an existing coupon and returns it as an email offer. */
    private fun existingCouponOffer(code: String): NudgeOffer {
        val v = couponService.validate(code, Pricing.UNIT_PRICE_MINOR)
        require(v.valid) { "Coupon $code can't be used: ${v.message}" }
        require(v.free || v.offerId != null) { "Coupon $code has no Razorpay offer, so it wouldn't discount at checkout" }
        val coupon = couponService.findByCode(code)!!
        val label = when {
            v.free -> "100% off"
            coupon.discountType.equals("PERCENT", ignoreCase = true) && coupon.discountValue != null -> "${coupon.discountValue}% off"
            else -> "${EmailService.rupees(v.discountMinor)} off"
        }
        return NudgeOffer(v.code, label, Pricing.UNIT_PRICE_MINOR, v.finalMinor, coupon.validUntil)
    }

    private fun orderNumbersByBook(): Map<UUID, Long> =
        orderRepository.findAll().mapNotNull { o -> o.bookId?.let { it to o.number } }.toMap()

    private fun orderAndBook(orderId: UUID): Pair<Order, Book> {
        val order = orderRepository.findById(orderId).orElseThrow { RuntimeException("Order not found") }
        val bookId = order.bookId ?: throw IllegalStateException("No book linked to this order")
        val book = bookRepository.findById(bookId).orElseThrow { RuntimeException("Book not found") }
        if (book.pdfUrl == null) throw IllegalStateException("Book PDF is not available")
        return order to book
    }

    private fun safeTitle(book: Book): String = book.title.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    companion object {
        private val CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789" // no 0/O/1/I/L lookalikes

        /** e.g. "Vietnam" + 10 → "VIETNAM10K7Q": up to 8 letters of the title, the percent, 3 random chars. */
        internal fun nudgeCouponCode(bookTitle: String, percent: Long, random: java.util.Random = java.security.SecureRandom()): String {
            val stem = bookTitle.uppercase().filter { it in 'A'..'Z' }.take(8).ifEmpty { "ATLASO" }
            val suffix = (1..3).map { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] }.joinToString("")
            return "$stem$percent$suffix"
        }
    }
}
