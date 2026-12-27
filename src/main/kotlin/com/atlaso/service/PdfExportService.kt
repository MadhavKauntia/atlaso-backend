package com.atlaso.service

import com.atlaso.domain.book.Book
import com.atlaso.domain.book.BookStatus
import com.atlaso.repository.BookRepository
import com.atlaso.repository.PhotoRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
@Transactional
class PdfExportService(
    private val bookRepository: BookRepository,
    private val bookGenerationService: BookGenerationService,
    private val photoRepository: PhotoRepository,
    private val storageService: StorageService,
    private val pdfRenderer: PdfRenderer,
    private val printPdfStore: PrintPdfStore,
) {
    private val logger = LoggerFactory.getLogger(PdfExportService::class.java)

    private companion object {
        const val IMAGE_LOAD_ATTEMPTS = 3
        const val IMAGE_LOAD_BACKOFF_MS = 200L
    }

    fun exportBook(bookId: UUID, userId: UUID, coverPng: ByteArray? = null, backPng: ByteArray? = null): Book {
        val book = bookGenerationService.getBookForUser(bookId, userId)

        if (book.status != BookStatus.READY_FOR_PREVIEW && book.status != BookStatus.FAILED && book.status != BookStatus.PDF_READY) {
            throw IllegalStateException(
                "Book $bookId cannot be exported in status ${book.status}. " +
                    "Expected READY_FOR_PREVIEW, PDF_READY, or FAILED."
            )
        }

        book.status = BookStatus.EXPORTING_PDF
        bookRepository.save(book)

        try {
            return renderAndStore(book, coverPng, backPng)
        } catch (e: Exception) {
            logger.error("PDF export failed for book {}", bookId, e)
            book.status = BookStatus.FAILED
            bookRepository.save(book)
            throw e
        }
    }

    /** Owner-checked: stores the cover PNGs the after-payment render will use. */
    fun saveCoverImages(bookId: UUID, userId: UUID, coverPng: ByteArray?, backPng: ByteArray?) {
        bookGenerationService.getBookForUser(bookId, userId) // ownership (throws → 404)
        printPdfStore.saveCoverImages(bookId, coverPng, backPng)
    }

    /**
     * Renders the print PDF for an ordered book, after payment, using the cover PNGs uploaded at
     * checkout. No ownership check: called only by [PrintPdfJob] for a recorded order. Never flips
     * the book to EXPORTING_PDF/FAILED, so a failed background render doesn't disturb what the
     * customer sees; the caller retries and alerts.
     */
    fun exportForOrder(bookId: UUID): PrintRenderOutcome {
        val book = bookRepository.findById(bookId).orElseThrow { BookNotFoundException(bookId) }
        val (front, back) = printPdfStore.loadCoverImages(bookId)
        // No uploaded cover (an older frontend exported before payment): keep that PDF rather than
        // overwrite it with a plain-text cover.
        if (front == null && book.status == BookStatus.PDF_READY && book.pdfUrl != null) {
            return PrintRenderOutcome.KEPT_EXISTING
        }
        renderAndStore(book, front, back)
        return if (front == null) PrintRenderOutcome.RENDERED_TEXT_COVER else PrintRenderOutcome.RENDERED
    }

    /** Renders front cover + interior + back cover into one PDF, stores it, and marks the book PDF_READY. */
    private fun renderAndStore(book: Book, coverPng: ByteArray?, backPng: ByteArray?): Book {
        val pageRenderDataList = book.pages.map { page ->
            val slotDataList = page.slots.map { slot ->
                val photo = try {
                    photoRepository.findById(slot.photoId).orElse(null)
                } catch (e: Exception) {
                    logger.warn("Failed to find photo {} for slot", slot.photoId, e)
                    null
                }
                // Retry transient S3 read failures before giving up — a single blip must
                // not silently blank a slot in a book bound for print.
                val imageBytes = if (photo == null) null else retryOrNull(
                    attempts = IMAGE_LOAD_ATTEMPTS,
                    backoffMs = IMAGE_LOAD_BACKOFF_MS,
                    onError = { attempt, e -> logger.warn("Load attempt {}/{} failed for photo {}", attempt, IMAGE_LOAD_ATTEMPTS, slot.photoId, e) }
                ) { storageService.load(photo.storageKey) }
                if (photo != null && imageBytes == null) {
                    logger.error("Could not load photo {} after {} attempts; slot will render as a placeholder", slot.photoId, IMAGE_LOAD_ATTEMPTS)
                }
                SlotRenderData(
                    x = slot.position.x,
                    y = slot.position.y,
                    width = slot.size.width,
                    height = slot.size.height,
                    imageBytes = imageBytes,
                    caption = slot.caption,
                    rotation = slot.rotation,
                    offsetX = slot.offsetX ?: 0.5,
                    offsetY = slot.offsetY ?: 0.5,
                    zoomScale = slot.zoomScale ?: 1.0
                )
            }
            PageRenderData(
                pageNumber = page.pageNumber,
                slots = slotDataList
            )
        }

        // One print-ready file: front cover, interior pages, back cover.
        val printPdf = pdfRenderer.renderPrintBook(
            title = book.title,
            subtitle = book.subtitle,
            pages = pageRenderDataList,
            frontCoverPng = coverPng,
            backCoverPng = backPng
        )
        val key = printPdfStore.save(book.id!!, printPdf)
        logger.info("Saved print PDF for book {} ({} interior pages, {} bytes)", book.id, pageRenderDataList.size, printPdf.size)

        book.pdfUrl = key
        book.status = BookStatus.PDF_READY
        return bookRepository.save(book)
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
