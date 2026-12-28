package com.atlaso.service

import com.atlaso.domain.book.Book
import com.atlaso.domain.book.BookStatus
import com.atlaso.domain.book.Layout
import com.atlaso.domain.book.Page
import com.atlaso.domain.book.PhotoSlot
import com.atlaso.domain.book.Position
import com.atlaso.domain.book.Size
import com.atlaso.domain.photo.Photo
import com.atlaso.domain.photo.PhotoMetadata
import com.atlaso.domain.trip.Trip
import com.atlaso.domain.trip.TripStatus
import com.atlaso.repository.BookRepository
import com.atlaso.repository.PhotoRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.SimpleTransactionStatus
import java.time.Instant
import java.util.Optional
import java.util.UUID

class PdfExportServiceTest {

    private val bookRepo = mock<BookRepository>()
    private val photoRepo = mock<PhotoRepository>()
    private val storage = mock<StorageService>()
    private val renderer = mock<PdfRenderer>()
    private val store = mock<PrintPdfStore>()
    private val svc = PdfExportService(
        bookRepo, mock<BookGenerationService>(), photoRepo, renderer, store,
        PrintImageLoader(storage).apply { backoffMs = 0 },
        mock<PlatformTransactionManager> { on { getTransaction(anyOrNull()) } doReturn SimpleTransactionStatus() },
    )

    private val trip = Trip(id = UUID.randomUUID(), name = "Wedding", status = TripStatus.ORDERED)
    private val photoA = photo(); private val photoB = photo()
    private val book = Book(id = UUID.randomUUID(), trip = trip, title = "Wedding", status = BookStatus.READY_FOR_PREVIEW).also { b ->
        b.pages.add(Page(pageNumber = 1, layout = Layout.SINGLE_FULL, slots = listOf(slot(photoA))))
        // photoA again on page 2: downloaded once, drawn twice
        b.pages.add(Page(pageNumber = 2, layout = Layout.TWO_HORIZONTAL, slots = listOf(slot(photoB, rotation = 90), slot(photoA))))
    }

    private fun photo() = UUID.randomUUID().let { id ->
        Photo(id = id, trip = trip, storageKey = "${trip.id}/$id.jpg", originalFilename = "x.jpg", contentType = "image/jpeg",
            fileSize = 1, metadata = PhotoMetadata(width = 10, height = 10, takenAt = Instant.EPOCH, orientation = 1))
    }
    private fun slot(p: Photo, rotation: Int = 0) = PhotoSlot(p.id!!, Position(0.0, 0.0), Size(1.0, 1.0), rotation = rotation)

    @BeforeEach
    fun setUp() {
        whenever(bookRepo.findById(book.id!!)).thenReturn(Optional.of(book))
        whenever(bookRepo.save(any<Book>())).thenAnswer { it.arguments[0] }
        whenever(photoRepo.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(photoA, photoB))
        whenever(store.loadCoverImages(book.id!!)).thenReturn(byteArrayOf(9) to byteArrayOf(8))
        whenever(renderer.renderPrintBook(any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(byteArrayOf(1, 2, 3))
        whenever(store.save(eq(book.id!!), any())).thenReturn("pdfs/${book.id}/book.pdf")
    }

    @Test
    fun `renders every page with its photos and marks the book PDF_READY`() {
        whenever(storage.load(photoA.storageKey)).thenReturn(byteArrayOf(0xA))
        whenever(storage.load(photoB.storageKey)).thenReturn(byteArrayOf(0xB))

        assertEquals(PrintRenderOutcome.RENDERED, svc.exportForOrder(book.id!!))

        val pages = argumentCaptor<List<PageRenderData>>()
        verify(renderer).renderPrintBook(eq("Wedding"), anyOrNull(), pages.capture(), anyOrNull(), anyOrNull())
        val slots = pages.firstValue.map { p -> p.slots.map { it.imageBytes!!.single() to it.rotation } }
        assertEquals(listOf(listOf(0xA.toByte() to 0), listOf(0xB.toByte() to 90, 0xA.toByte() to 0)), slots)
        verify(storage, times(1)).load(photoA.storageKey) // shared photo fetched once
        assertEquals(BookStatus.PDF_READY, book.status)
        assertEquals("pdfs/${book.id}/book.pdf", book.pdfUrl)
    }

    @Test
    fun `a photo that can't be loaded fails the render instead of printing a blank slot`() {
        whenever(storage.load(photoA.storageKey)).thenReturn(byteArrayOf(0xA))
        whenever(storage.load(photoB.storageKey)).thenThrow(RuntimeException("S3 timeout"))

        assertThrows(PrintImagesUnavailableException::class.java) { svc.exportForOrder(book.id!!) }

        verify(renderer, never()).renderPrintBook(any(), anyOrNull(), any(), anyOrNull(), anyOrNull())
        verify(store, never()).save(any(), any())
        assertEquals(BookStatus.READY_FOR_PREVIEW, book.status) // customer-facing state untouched
    }

    @Test
    fun `a slot whose photo was deleted fails the render`() {
        whenever(photoRepo.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(photoA))

        val e = assertThrows(IllegalStateException::class.java) { svc.exportForOrder(book.id!!) }
        assertTrue(e.message!!.contains(photoB.id.toString()))
        verify(store, never()).save(any(), any())
    }
}
