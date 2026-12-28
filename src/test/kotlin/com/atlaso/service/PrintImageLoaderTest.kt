package com.atlaso.service

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PrintImageLoaderTest {

    private val storage = mock<StorageService>()
    private val loader = PrintImageLoader(storage).apply { backoffMs = 0 }

    @Test
    fun `loads every key once, even when a photo appears in several slots`() {
        whenever(storage.load("a")).thenReturn(byteArrayOf(1))
        whenever(storage.load("b")).thenReturn(byteArrayOf(2))

        val images = loader.loadAll(listOf("a", "b", "a"), "book x")

        assertEquals(setOf("a", "b"), images.keys)
        assertArrayEquals(byteArrayOf(1), images["a"])
        verify(storage, times(1)).load("a")
    }

    @Test
    fun `downloads several photos at the same time`() {
        // Every load blocks until 4 are in flight at once: a one-at-a-time loader would time out here.
        val inFlight = CountDownLatch(4)
        val loads = AtomicInteger()
        val parallelStorage = object : StorageService by storage {
            override fun load(key: String): ByteArray {
                loads.incrementAndGet()
                inFlight.countDown()
                check(inFlight.await(5, TimeUnit.SECONDS)) { "loads ran one at a time" }
                return key.toByteArray()
            }
        }
        val images = PrintImageLoader(parallelStorage).apply { parallelism = 4; attempts = 1 }
            .loadAll((1..8).map { "k$it" }, "book x")

        assertEquals(8, images.size)
        assertEquals(8, loads.get()) // no retries were needed
    }

    @Test
    fun `retries a transient failure`() {
        whenever(storage.load("a")).thenThrow(RuntimeException("blip")).thenReturn(byteArrayOf(7))

        assertArrayEquals(byteArrayOf(7), loader.loadAll(listOf("a"), "book x")["a"])
    }

    @Test
    fun `fails the whole load when a photo never loads, rather than returning a gap`() {
        whenever(storage.load("ok")).thenReturn(byteArrayOf(1))
        whenever(storage.load("gone")).thenThrow(RuntimeException("timeout"))

        val e = assertThrows(PrintImagesUnavailableException::class.java) { loader.loadAll(listOf("ok", "gone"), "book x") }
        assertEquals(setOf("gone"), e.missingKeys)
        verify(storage, times(3)).load("gone") // every attempt used first
    }

    @Test
    fun `nothing to load is fine`() {
        assertTrue(loader.loadAll(emptyList(), "book x").isEmpty())
    }
}
