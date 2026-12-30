package com.atlaso.service

import com.atlaso.controller.dto.ConfirmUploadRequest
import com.atlaso.controller.dto.InitiateUploadRequest
import com.atlaso.domain.photo.Photo
import com.atlaso.domain.photo.PhotoMetadata
import com.atlaso.domain.photo.UploadGrant
import com.atlaso.domain.trip.Trip
import com.atlaso.domain.trip.TripStatus
import com.atlaso.repository.OrderRepository
import com.atlaso.repository.PhotoRepository
import com.atlaso.repository.TripRepository
import com.atlaso.repository.UploadGrantRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.Optional
import java.util.UUID
import javax.imageio.ImageIO

class PhotoUploadServiceTest {

    private val photoRepo = mock<PhotoRepository>()
    private val storage = mock<StorageService>()
    private val tripService = mock<TripService>()
    private val grantRepo = mock<UploadGrantRepository>()
    private val tripRepo = mock<TripRepository>()
    private val orderRepo = mock<OrderRepository>()
    private val svc = PhotoUploadService(photoRepo, storage, tripService, grantRepo, tripRepo, orderRepo)

    private val tripId = UUID.randomUUID()
    private val photoId = UUID.randomUUID()
    private val key = "$tripId/$photoId.png"

    private fun png(w: Int = 10, h: Int = 10): ByteArray {
        val out = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "png", out)
        return out.toByteArray()
    }

    private fun jpeg(w: Int = 10, h: Int = 10): ByteArray {
        val out = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "jpeg", out)
        return out.toByteArray()
    }

    private fun grant(
        createdAt: Instant = Instant.now(),
        size: Long = 1000,
        thumb: String? = null,
        thumbSize: Long? = null,
    ) = UploadGrant(
        id = UUID.randomUUID(), tripId = tripId, photoId = photoId, storageKey = key,
        thumbnailKey = thumb, contentType = "image/png", maxSizeBytes = size,
        thumbnailMaxSizeBytes = thumbSize, createdAt = createdAt
    )

    private fun conf(storageKey: String = key, thumb: String? = null) = ConfirmUploadRequest(
        photoId = photoId, storageKey = storageKey, originalFilename = "p.png", contentType = "image/png",
        fileSize = 1000, width = 10, height = 10, takenAt = null, latitude = null, longitude = null, thumbnailStorageKey = thumb
    )

    @BeforeEach
    fun setup() {
        whenever(tripService.getTrip(tripId)).thenReturn(Trip(id = tripId, name = "T", status = TripStatus.UPLOADING_PHOTOS))
        // confirmUploads row-locks the trip before converting reservations.
        whenever(tripRepo.findByIdForUpdate(tripId)).thenReturn(Optional.of(Trip(id = tripId, name = "T", status = TripStatus.UPLOADING_PHOTOS)))
        // Defaults for the happy path — individual tests override to trigger a specific rejection.
        whenever(storage.head(key)).thenReturn(ObjectHead(contentLength = 1000, contentType = "image/png"))
        whenever(storage.load(key)).thenReturn(png())
        whenever(grantRepo.markConsumed(any())).thenReturn(1)
        whenever(photoRepo.saveAll(any<List<Photo>>())).thenAnswer { it.arguments[0] }
    }

    @Test
    fun `initiate is rejected once the trip has been ordered`() {
        whenever(orderRepo.existsByTripId(tripId)).thenReturn(true) // photo set is locked
        assertThrows(IllegalArgumentException::class.java) {
            svc.initiateUploads(
                tripId,
                listOf(InitiateUploadRequest(filename = "a.jpg", contentType = "image/jpeg", fileSize = 1000)),
                userId = UUID.randomUUID()
            )
        }
    }

    @Test
    fun `initiate is allowed after a book is generated, as long as the trip isn't ordered`() {
        whenever(orderRepo.existsByTripId(tripId)).thenReturn(false)
        whenever(storage.getUploadUrl(any(), any(), any())).thenReturn("https://upload")
        val res = svc.initiateUploads(
            tripId,
            listOf(InitiateUploadRequest(filename = "a.jpg", contentType = "image/jpeg", fileSize = 1000)),
            userId = UUID.randomUUID()
        )
        assertEquals(1, res.size)
    }

    @Test
    fun `confirm is rejected once the trip is ordered (grant initiated before the order, confirmed after)`() {
        whenever(orderRepo.existsByTripId(tripId)).thenReturn(true) // order was placed after the grant
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf())) }
    }

    @Test
    fun `confirm rejects a photo that was never initiated`() {
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(null)
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf())) }
    }

    @Test
    fun `confirm rejects an expired grant`() {
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant(createdAt = Instant.now().minusSeconds(48 * 3600)))
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf())) }
    }

    @Test
    fun `confirm rejects a mismatched storage key`() {
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant())
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf(storageKey = "$tripId/other.png"))) }
    }

    @Test
    fun `confirm rejects when the object size doesn't match the reservation`() {
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant(size = 1000))
        whenever(storage.head(key)).thenReturn(ObjectHead(contentLength = 999, contentType = "image/png"))
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf())) }
    }

    @Test
    fun `confirm rejects a content-type mismatch`() {
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant())
        whenever(storage.head(key)).thenReturn(ObjectHead(contentLength = 1000, contentType = "application/pdf"))
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf())) }
    }

    @Test
    fun `confirm rejects a thumbnail whose size doesn't match`() {
        val thumbKey = "$tripId/${photoId}_thumb.jpg"
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant(thumb = thumbKey, thumbSize = 200))
        whenever(storage.head(thumbKey)).thenReturn(ObjectHead(contentLength = 199, contentType = "image/jpeg"))
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf(thumb = thumbKey))) }
    }

    @Test
    fun `confirm rejects bytes that aren't a real image`() {
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant())
        whenever(storage.load(key)).thenReturn("this is not an image".toByteArray())
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf())) }
    }

    @Test
    fun `confirm rejects a valid PNG header with no decodable pixel data`() {
        // Truncate a real PNG after its signature+IHDR: metadata still detects image/png and
        // dimensions, but there is no IDAT/IEND so ImageIO cannot decode it — must be rejected.
        val headerOnly = png(10, 10).copyOfRange(0, 33) // 8-byte signature + 25-byte IHDR chunk
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant())
        whenever(storage.load(key)).thenReturn(headerOnly)
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf())) }
    }

    @Test
    fun `confirm rejects a grant already consumed by a concurrent request`() {
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant())
        whenever(grantRepo.markConsumed(any())).thenReturn(0) // lost the atomic consume race
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf())) }
    }

    @Test
    fun `confirm rejects when the object's actual format differs from the declared type`() {
        // Grant + HEAD say PNG, but the stored bytes are really a JPEG — reject the mismatch.
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant())
        whenever(storage.load(key)).thenReturn(jpeg())
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf())) }
    }

    @Test
    fun `confirm rejects a thumbnail whose bytes aren't a real image`() {
        val thumbKey = "$tripId/${photoId}_thumb.jpg"
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant(thumb = thumbKey, thumbSize = 200))
        whenever(storage.head(thumbKey)).thenReturn(ObjectHead(contentLength = 200, contentType = "image/jpeg"))
        whenever(storage.load(thumbKey)).thenReturn("not an image".toByteArray())
        assertThrows(IllegalArgumentException::class.java) { svc.confirmUploads(tripId, listOf(conf(thumb = thumbKey))) }
    }

    @Test
    fun `confirm records the thumbnail size toward the trip byte quota`() {
        val thumbKey = "$tripId/${photoId}_thumb.jpg"
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(grant(thumb = thumbKey, thumbSize = 200))
        whenever(storage.head(thumbKey)).thenReturn(ObjectHead(contentLength = 200, contentType = "image/jpeg"))
        whenever(storage.load(thumbKey)).thenReturn(jpeg())

        val result = svc.confirmUploads(tripId, listOf(conf(thumb = thumbKey)))

        assertEquals(200L, result[0].thumbnailSizeBytes)
    }

    @Test
    fun `confirm accepts a valid upload, consumes the grant, uses server-validated dimensions`() {
        val g = grant(size = 1000)
        whenever(grantRepo.findByPhotoIdAndTripId(photoId, tripId)).thenReturn(g)
        whenever(storage.load(key)).thenReturn(png(w = 12, h = 8))

        val result = svc.confirmUploads(tripId, listOf(conf()))

        assertEquals(1, result.size)
        assertEquals(12, result[0].metadata.width)
        assertEquals(8, result[0].metadata.height)
        verify(grantRepo).markConsumed(g.id!!)
    }

    @Test
    fun `initiate counts outstanding grants toward the photo quota`() {
        whenever(tripRepo.findByIdForUpdate(tripId)).thenReturn(Optional.of(Trip(id = tripId, name = "T", status = TripStatus.CREATED)))
        whenever(photoRepo.countByTripId(tripId)).thenReturn(0)
        whenever(grantRepo.countByTripIdAndConsumedFalseAndCreatedAtAfter(any(), any())).thenReturn(PhotoUploadService.MAX_PHOTOS_PER_TRIP.toLong())
        val req = InitiateUploadRequest(filename = "p.jpg", contentType = "image/jpeg", fileSize = 1000)
        assertThrows(IllegalArgumentException::class.java) { svc.initiateUploads(tripId, listOf(req)) }
    }

    @Test
    fun `initiate enforces the cumulative byte quota`() {
        whenever(tripRepo.findByIdForUpdate(tripId)).thenReturn(Optional.of(Trip(id = tripId, name = "T", status = TripStatus.CREATED)))
        whenever(photoRepo.countByTripId(tripId)).thenReturn(0)
        whenever(grantRepo.countByTripIdAndConsumedFalseAndCreatedAtAfter(any(), any())).thenReturn(0)
        whenever(photoRepo.sumFileSizeByTripId(tripId)).thenReturn(0)
        whenever(grantRepo.sumReservedBytes(any(), any())).thenReturn(PhotoUploadService.MAX_BYTES_PER_TRIP) // already at the cap
        val req = InitiateUploadRequest(filename = "p.jpg", contentType = "image/jpeg", fileSize = 1000)
        assertThrows(IllegalArgumentException::class.java) { svc.initiateUploads(tripId, listOf(req)) }
    }

    @Test
    fun `getPhotosForTrip returns photos chronologically (capture time, then upload time)`() {
        val trip = Trip(id = tripId, name = "T", status = TripStatus.BOOK_GENERATED)
        val base = Instant.parse("2025-10-12T09:00:00Z")
        fun photo(taken: Instant?, uploaded: Instant) = Photo(
            id = UUID.randomUUID(), trip = trip, storageKey = "k/${UUID.randomUUID()}",
            originalFilename = "x.jpg", contentType = "image/jpeg", fileSize = 100,
            metadata = PhotoMetadata(width = 10, height = 10, takenAt = taken), uploadedAt = uploaded,
        )
        val third = photo(base.plusSeconds(300), base)
        val first = photo(base.plusSeconds(100), base)
        val second = photo(base.plusSeconds(200), base)
        val noExif = photo(null, base.plusSeconds(50)) // no takenAt -> sorts by uploadedAt (earliest here)
        whenever(photoRepo.findByTripId(tripId)).thenReturn(listOf(third, first, second, noExif))

        val result = svc.getPhotosForTrip(tripId, userId = UUID.randomUUID())

        assertEquals(listOf(noExif.id, first.id, second.id, third.id), result.map { it.id })
    }

    // --- deleting a photo (guest mid-upload, or owner) ---

    private fun storedPhoto() = Photo(
        id = photoId, trip = Trip(id = tripId, name = "T", status = TripStatus.UPLOADING_PHOTOS),
        storageKey = key, thumbnailKey = "$tripId/${photoId}_thumb.jpg", originalFilename = "x.png",
        contentType = "image/png", fileSize = 1, metadata = PhotoMetadata(width = 10, height = 10, takenAt = null, orientation = 1),
    )

    @Test
    fun `a guest with the trip's token can delete a photo mid-upload`() {
        val photo = storedPhoto()
        whenever(photoRepo.findByIdAndTripId(photoId, tripId)).thenReturn(Optional.of(photo))

        svc.deletePhoto(photoId, tripId, userId = null, guestToken = "guest-token")

        verify(tripService).assertTripAccess(tripId, null, "guest-token")
        verify(storage).delete(key)
        verify(storage).delete(photo.thumbnailKey!!)
        verify(photoRepo).delete(photo)
    }

    @Test
    fun `the signed-in owner can delete a photo`() {
        val owner = UUID.randomUUID()
        val photo = storedPhoto()
        whenever(photoRepo.findByIdAndTripId(photoId, tripId)).thenReturn(Optional.of(photo))

        svc.deletePhoto(photoId, tripId, userId = owner, guestToken = null)

        verify(tripService).assertTripAccess(tripId, owner, null)
        verify(photoRepo).delete(photo)
    }

    @Test
    fun `without the owner's sign-in or a valid guest token nothing is deleted`() {
        doThrow(GuestTokenException("Invalid or missing guest token")).whenever(tripService).assertTripAccess(tripId, null, "wrong")

        assertThrows(GuestTokenException::class.java) { svc.deletePhoto(photoId, tripId, userId = null, guestToken = "wrong") }

        verify(storage, never()).delete(any())
        verify(photoRepo, never()).delete(any())
    }
}
