package com.atlaso.service

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/** One or more of a book's photos couldn't be downloaded, so the print PDF must not be rendered. */
class PrintImagesUnavailableException(val missingKeys: Set<String>) :
    RuntimeException("Couldn't load ${missingKeys.size} photo(s) for the print PDF: ${missingKeys.take(5).joinToString()}")

/**
 * Downloads the photos for a print PDF from storage, several at a time.
 *
 * A book has ~50 photos of ~1 MB each, and storage reads are slow one by one (each is a separate S3
 * round trip, and a slow S3 route can drop a single download to tens of KB/s). Fetching them
 * [parallelism] at a time cuts the render from minutes to seconds without changing peak memory:
 * the renderer holds every photo in memory before drawing anyway.
 *
 * Each photo gets [attempts] tries. There's deliberately no cap on how long one download may take:
 * a large photo on a slow link is still progressing, and a dead connection is already cut off by the
 * S3 client's idle (socket) timeout. If any photo still can't be loaded the whole load fails, so the
 * caller retries later instead of printing a blank slot.
 */
@Component
class PrintImageLoader(
    private val storageService: StorageService,
) {
    private val logger = LoggerFactory.getLogger(PrintImageLoader::class.java)

    var parallelism = 8
    var attempts = 3
    var backoffMs = 500L

    /** Loads every distinct key in [keys]. [label] names the book in progress logs. */
    fun loadAll(keys: Collection<String>, label: String): Map<String, ByteArray> {
        val distinct = keys.toSet()
        if (distinct.isEmpty()) return emptyMap()

        val started = System.currentTimeMillis()
        val done = AtomicInteger()
        val total = distinct.size
        logger.info("Loading {} photos for {} ({} at a time)", total, label, minOf(parallelism, total))

        val pool = Executors.newFixedThreadPool(minOf(parallelism, total), namedThreads())
        try {
            val futures = distinct.associateWith { key ->
                pool.submit(Callable {
                    val bytes = retryOrNull(
                        attempts = attempts,
                        backoffMs = backoffMs,
                        onError = { attempt, e -> logger.warn("Load attempt {}/{} failed for {} ({})", attempt, attempts, key, label, e) },
                    ) { storageService.load(key) }
                    val n = done.incrementAndGet()
                    if (n % 10 == 0 && n < total) {
                        logger.info("Loaded {}/{} photos for {} in {} ms", n, total, label, System.currentTimeMillis() - started)
                    }
                    bytes
                })
            }
            val results = futures.mapValues { (_, f) ->
                try { f.get() } catch (e: ExecutionException) { null }
            }
            val missing = results.filterValues { it == null }.keys
            if (missing.isNotEmpty()) {
                logger.error("Couldn't load {}/{} photos for {}: {}", missing.size, total, label, missing)
                throw PrintImagesUnavailableException(missing)
            }
            logger.info("Loaded all {} photos for {} in {} ms", total, label, System.currentTimeMillis() - started)
            return results.mapValues { it.value!! }
        } finally {
            // Also stops in-flight downloads if the caller is interrupted or a result throws.
            pool.shutdownNow()
        }
    }

    private fun namedThreads(): ThreadFactory {
        val n = AtomicInteger()
        return ThreadFactory { r -> Thread(r, "print-img-${n.incrementAndGet()}").apply { isDaemon = true } }
    }
}
