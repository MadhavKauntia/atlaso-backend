package com.atlaso.repository

import com.atlaso.domain.order.Order
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface OrderRepository : JpaRepository<Order, UUID> {
    fun findFirstByTripIdOrderByCreatedAtDesc(tripId: UUID): Order?

    /** Orders whose print PDF still needs rendering, for the retry sweep. */
    @Query("SELECT o FROM Order o WHERE o.printPdfAt IS NULL AND o.bookId IS NOT NULL AND o.printPdfAttempts < :maxAttempts AND o.createdAt < :before")
    fun findPendingPrintPdf(@org.springframework.data.repository.query.Param("maxAttempts") maxAttempts: Int, @org.springframework.data.repository.query.Param("before") before: java.time.Instant): List<Order>

    /** Cheap protection check for cleanup — a trip with any order is never an orphan. */
    fun existsByTripId(tripId: UUID): Boolean
    fun findByRazorpayPaymentId(razorpayPaymentId: String): Order?
    fun findAllByOrderByCreatedAtDesc(): List<Order>

    @Query(value = "SELECT nextval('order_number_seq')", nativeQuery = true)
    fun nextNumber(): Long
}
