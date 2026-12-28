package com.atlaso.service

import com.atlaso.domain.book.Book
import com.atlaso.domain.book.BookStatus
import com.atlaso.domain.book.PhotoSlot
import com.atlaso.repository.BookRepository
import com.atlaso.repository.PhotoRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * Renders a book's print PDF. The slow part (downloading ~50 photos from storage) runs OUTSIDE any
 * database transaction: the book is read in one short transaction and marked PDF_READY in another,
 * so a render never pins a pooled DB connection for its whole duration.
 */
@Service
class PdfExportService(
    private val bookRepository: BookRepository,
    private val bookGenerationService: BookGenerationService,
    private val photoRepository: PhotoRepository,
    private val pdfRenderer: PdfRenderer,
    private val printPdfStore: PrintPdfStore,
    private val printImageLoader: PrintImageLoader,
    transactionManager: PlatformTransactionManager,
) {
    private val logger = LoggerFactory.getLogger(PdfExportService::class.java)
    private val tx = TransactionTemplate(transactionManager)

    /** What the renderer needs from the book, copied out of the read transaction. */
    private data class PrintSnapshot(val title: String, val subtitle: String?, val pages: List<PrintPage>) {
        val storageKeys get() = pages.flatMap { p -> p.slots.map { it.second } }
    }
    private data class PrintPage(val pageNumber: Int, val slots: List<Pair<PhotoSlot, String>>)

    fun exportBook(bookId: UUID, userId: UUID, coverPng: ByteArray? = null, backPng: ByteArray? = null): Book {
        val book = bookGenerationService.getBookForUser(bookId, userId)

        if (book.status != BookStatus.READY_FOR_PREVIEW && book.status != BookStatus.FAILED && book.status != BookStatus.PDF_READY) {
            throw IllegalStateException(
                "Book $bookId cannot be exported in status ${book.status}. " +
                    "Expected READY_FOR_PREVIEW, PDF_READY, or FAILED."
            )
        }

        setStatus(bookId, BookStatus.EXPORTING_PDF)
        try {
            return renderAndStore(bookId, coverPng, backPng)
        } catch (e: Exception) {
            logger.error("PDF export failed for book {}", bookId, e)
            setStatus(bookId, BookStatus.FAILED)
            throw e
        }
    }

    /** Owner-checked: stores the cover PNGs the after-payment render will use. */
    fun saveCoverImages(bookId: UUID, userId: UUID, coverPng: ByteArray?, backPng: ByteArray?) {
        bookGenerationService.getBookForUser(bookId, userId) // ownership (throws → 404)
        printPdfStore.saveCoverImages(bookId, coverPng, backPng)
    }

    /**
     * After-payment print render, using the cover PNGs uploaded at checkout. No ownership check:
     * called only by [PrintPdfJob] for a recorded order. Never flips the book to
     * EXPORTING_PDF/FAILED, so a failed background render doesn't disturb what the customer sees;
     * the caller retries and alerts.
     */
    fun exportForOrder(bookId: UUID): PrintRenderOutcome {
        val (status, pdfUrl) = tx.execute {
            bookRepository.findById(bookId).orElseThrow { BookNotFoundException(bookId) }.let { it.status to it.pdfUrl }
        }!!
        val (front, back) = printPdfStore.loadCoverImages(bookId)
        // No uploaded cover (an older frontend exported before payment): keep that PDF rather than
        // overwrite it with a plain-text cover.
        if (front == null && status == BookStatus.PDF_READY && pdfUrl != null) {
            return PrintRenderOutcome.KEPT_EXISTING
        }
        renderAndStore(bookId, front, back)
        return if (front == null) PrintRenderOutcome.RENDERED_TEXT_COVER else PrintRenderOutcome.RENDERED
    }

    /** Renders front cover + interior + back cover into one PDF, stores it, and marks the book PDF_READY. */
    private fun renderAndStore(bookId: UUID, coverPng: ByteArray?, backPng: ByteArray?): Book {
        val snapshot = tx.execute { snapshot(bookId) }!!

        // Outside any transaction: the slow part. Throws if a photo can't be loaded, so a book bound
        // for print never goes out with a blank slot.
        val images = printImageLoader.loadAll(snapshot.storageKeys, "book $bookId")

        val pages = snapshot.pages.map { page ->
            PageRenderData(
                pageNumber = page.pageNumber,
                slots = page.slots.map { (slot, key) ->
                    SlotRenderData(
                        x = slot.position.x,
                        y = slot.position.y,
                        width = slot.size.width,
                        height = slot.size.height,
                        imageBytes = images.getValue(key),
                        caption = slot.caption,
                        rotation = slot.rotation,
                        offsetX = slot.offsetX ?: 0.5,
                        offsetY = slot.offsetY ?: 0.5,
                        zoomScale = slot.zoomScale ?: 1.0,
                    )
                },
            )
        }

        // One print-ready file: front cover, interior pages, back cover.
        val printPdf = pdfRenderer.renderPrintBook(
            title = snapshot.title,
            subtitle = snapshot.subtitle,
            pages = pages,
            frontCoverPng = coverPng,
            backCoverPng = backPng
        )
        val key = printPdfStore.save(bookId, printPdf)
        logger.info("Saved print PDF for book {} ({} interior pages, {} bytes)", bookId, pages.size, printPdf.size)

        return tx.execute {
            val book = bookRepository.findById(bookId).orElseThrow { BookNotFoundException(bookId) }
            book.pdfUrl = key
            book.status = BookStatus.PDF_READY
            bookRepository.save(book)
        }!!
    }

    /** Reads the book's pages and each slot's storage key. Fails if a slot's photo no longer exists. */
    private fun snapshot(bookId: UUID): PrintSnapshot {
        val book = bookRepository.findById(bookId).orElseThrow { BookNotFoundException(bookId) }
        val photoIds = book.pages.flatMap { p -> p.slots.map { it.photoId } }.toSet()
        val keys = photoRepository.findAllById(photoIds).associate { it.id!! to it.storageKey }
        val pages = book.pages.map { page ->
            PrintPage(page.pageNumber, page.slots.map { slot ->
                val key = keys[slot.photoId]
                    ?: throw IllegalStateException("Photo ${slot.photoId} on page ${page.pageNumber} of book $bookId no longer exists")
                slot to key
            })
        }
        return PrintSnapshot(book.title, book.subtitle, pages)
    }

    private fun setStatus(bookId: UUID, status: BookStatus) {
        tx.executeWithoutResult {
            val book = bookRepository.findById(bookId).orElseThrow { BookNotFoundException(bookId) }
            book.status = status
            bookRepository.save(book)
        }
    }

    @Transactional(readOnly = true)
    fun loadPdf(bookId: UUID, userId: UUID): Pair<ByteArray, String> {
        val book = bookGenerationService.getBookForUser(bookId, userId)

        if (book.pdfUrl == null || book.status != BookStatus.PDF_READY) {
            throw IllegalStateException("PDF is not available for book $bookId")
        }

        val bytes = printPdfStore.load(book)
        val filename = "${book.title.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.pdf"
        return Pair(bytes, filename)
    }
}

enum class PrintRenderOutcome { RENDERED, RENDERED_TEXT_COVER, KEPT_EXISTING }
