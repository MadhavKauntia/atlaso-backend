package com.atlaso.controller

import com.atlaso.controller.dto.PhotoResponse
import com.atlaso.domain.photo.Photo
import com.atlaso.service.StorageService
import org.springframework.stereotype.Component

/**
 * Builds a [PhotoResponse] with direct (presigned) image + thumbnail URLs, so the browser loads
 * images straight from storage. Shared by the customer photo API and the admin book preview, so
 * both serve photos the same way.
 */
@Component
class PhotoResponseFactory(private val storageService: StorageService) {
    fun toResponse(photo: Photo): PhotoResponse {
        val url = runCatching { storageService.getAccessUrl(photo.storageKey, photo.contentType) }.getOrNull()
        val thumbUrl = photo.thumbnailKey?.let {
            runCatching { storageService.getAccessUrl(it, "image/jpeg") }.getOrNull()
        }
        return PhotoResponse.from(photo, url, thumbUrl)
    }
}
