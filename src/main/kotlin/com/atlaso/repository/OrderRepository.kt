package com.atlaso.repository

import com.atlaso.domain.order.Order
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

interface OrderRepository : JpaRepository<Order, UUID> {
    fun findFirstByTripIdOrderByCreatedAtDesc(tripId: UUID): Order?

    /**
     * Orders whose print PDF still needs rendering, for the retry sweep: placed before [before], and
     * with no render in flight (none started, or one that started before [staleBefore] and never
     * finished, e.g. cut off by a deploy).
     */
    @Query(
        "SELECT o FROM Order o WHERE o.printPdfAt IS NULL AND o.bookId IS NOT NULL AND o.printPdfAttempts < :maxAttempts " +
            "AND o.createdAt < :before AND (o.printPdfStartedAt IS NULL OR o.printPdfStartedAt < :staleBefore)"
    )
    fun findPendingPrintPdf(
        @Param("maxAttempts") maxAttempts: Int,
        @Param("before") before: Instant,
        @Param("staleBefore") staleBefore: Instant,
    ): List<Order>

    // Targeted updates for the print PDF job, so a render that finishes minutes later never writes
    // back a stale copy of the whole order (e.g. undoing costs entered in the admin panel meanwhile).

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Order o SET o.printPdfStartedAt = :now WHERE o.id = :id")
    fun markPrintPdfStarted(@Param("id") id: UUID, @Param("now") now: Instant): Int

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Order o SET o.printPdfAt = :now, o.printPdfStartedAt = NULL WHERE o.id = :id")
    fun markPrintPdfDone(@Param("id") id: UUID, @Param("now") now: Instant): Int

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Order o SET o.printPdfAttempts = o.printPdfAttempts + 1, o.printPdfStartedAt = NULL WHERE o.id = :id")
    fun recordPrintPdfFailure(@Param("id") id: UUID): Int

    @Query("SELECT o.printPdfAttempts FROM Order o WHERE o.id = :id")
    fun findPrintPdfAttempts(@Param("id") id: UUID): Int?

    /** Cheap protection check for cleanup — a trip with any order is never an orphan. */
    fun existsByTripId(tripId: UUID): Boolean
    fun findByRazorpayPaymentId(razorpayPaymentId: String): Order?
    fun findAllByOrderByCreatedAtDesc(): List<Order>

    @Query(value = "SELECT nextval('order_number_seq')", nativeQuery = true)
    fun nextNumber(): Long
}
