package com.atlaso.repository

import com.atlaso.domain.book.Book
import com.atlaso.domain.book.BookStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.Optional
import java.util.UUID

/** One row of the admin book list: the book plus its owner, without loading pages or photos. */
interface AdminBookRow {
    val id: UUID
    val tripId: UUID
    val version: Int
    val title: String
    val status: BookStatus
    val generatedAt: Instant?
    val ownerEmail: String?
    val ownerName: String?
    val pageCount: Int
}

interface BookRepository : JpaRepository<Book, UUID> {
    fun findByTripIdOrderByVersionDesc(tripId: UUID): List<Book>

    /** Ids of a trip's books, without loading the entities. */
    @Query("SELECT b.id FROM Book b WHERE b.trip.id = :tripId")
    fun findIdsByTripId(@Param("tripId") tripId: UUID): List<UUID>

    fun findByIdAndTripUserId(id: UUID, userId: UUID): Optional<Book>

    @Query(
        """
        SELECT b.id AS id, t.id AS tripId, b.version AS version, b.title AS title, b.status AS status,
               b.generatedAt AS generatedAt, u.email AS ownerEmail, u.name AS ownerName, SIZE(b.pages) AS pageCount
        FROM Book b JOIN b.trip t LEFT JOIN t.user u
        ORDER BY b.generatedAt DESC
        """
    )
    fun findAdminRows(): List<AdminBookRow>

    /** True once a trip has any book — used to lock further photo uploads for that trip. */
    fun existsByTripId(tripId: UUID): Boolean

    /**
     * One-time GENERATING -> FAILED transition. Returns 1 only for the call that actually flips the
     * row, so a repeated failure callback can't trigger the refund more than once.
     */
    @Modifying
    @Query("UPDATE Book b SET b.status = :failed WHERE b.id = :id AND b.status = :generating")
    fun markFailedIfGenerating(@Param("id") id: UUID, @Param("generating") generating: BookStatus, @Param("failed") failed: BookStatus): Int
}
