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
import org.springframework.stereotype.Service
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
}
