package com.atlaso.controller

import com.atlaso.controller.dto.AdminBookDto
import com.atlaso.controller.dto.AdminBookPreviewDto
import com.atlaso.controller.dto.AdminOrderDto
import com.atlaso.controller.dto.ShipRequest
import com.atlaso.controller.dto.OrderCostsRequest
import com.atlaso.controller.dto.NudgeRequest
import com.atlaso.controller.dto.NudgeResult
import com.atlaso.service.AdminService
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import java.util.UUID

/**
 * Admin dashboard API. Guarded by [com.atlaso.config.AdminKeyInterceptor]
 * (X-Admin-Key header), so no per-user JWT is required.
 */
@RestController
@RequestMapping("/api/admin")
class AdminController(
    private val adminService: AdminService,
    private val printPdfJob: com.atlaso.service.PrintPdfJob,
) {
    /** Lightweight endpoint the dashboard uses to validate the admin key on login. */
    @GetMapping("/ping")
    fun ping(): ResponseEntity<Map<String, Boolean>> = ResponseEntity.ok(mapOf("ok" to true))

    @GetMapping("/orders")
    fun orders(): ResponseEntity<List<AdminOrderDto>> = ResponseEntity.ok(adminService.listOrders())

    @PostMapping("/orders/{id}/ship")
    fun ship(@PathVariable id: UUID, @RequestBody(required = false) body: ShipRequest?): ResponseEntity<AdminOrderDto> =
        ResponseEntity.ok(adminService.markShipped(id, body?.trackingNumber))

    /** Sets the order's printing, packing, shipping and Razorpay fee costs (paise). */
    @PutMapping("/orders/{id}/costs")
    fun costs(@PathVariable id: UUID, @RequestBody body: OrderCostsRequest): ResponseEntity<AdminOrderDto> =
        ResponseEntity.ok(adminService.updateCosts(id, body))

    /** Fetches the Razorpay fee for the order's payment and stores it. */
    @PostMapping("/orders/{id}/razorpay-fee/sync")
    fun syncRazorpayFee(@PathVariable id: UUID): ResponseEntity<AdminOrderDto> =
        ResponseEntity.ok(adminService.syncRazorpayFee(id))

    /** Emails the trip owner a "your book is still waiting" nudge, optionally with an existing or freshly generated coupon. */
    @PostMapping("/trips/{id}/nudge")
    fun nudge(@PathVariable id: UUID, @RequestBody(required = false) body: NudgeRequest?): ResponseEntity<NudgeResult> =
        ResponseEntity.ok(adminService.sendNudge(id, body?.couponCode, body?.generateCoupon ?: false))

    /** Re-renders an order's print PDF now (synchronous, ~1 min). Safety net if the background render failed. */
    @PostMapping("/orders/{id}/render-pdf")
    fun renderPdf(@PathVariable id: UUID): ResponseEntity<Map<String, String?>> {
        val outcome = printPdfJob.renderForOrder(id)
        return if (outcome != null) ResponseEntity.ok(mapOf("outcome" to outcome.name))
        else ResponseEntity.status(500).body(mapOf("error" to "Render failed, check the logs"))
    }

    @GetMapping("/books")
    fun books(): ResponseEntity<List<AdminBookDto>> = ResponseEntity.ok(adminService.listBooks())

    /** A book plus its photos, for the read-only preview on the customer site. */
    @GetMapping("/books/{id}")
    fun book(@PathVariable id: UUID): ResponseEntity<AdminBookPreviewDto> = ResponseEntity.ok(adminService.bookPreview(id))

    @GetMapping("/orders/{id}/receipt")
    fun receipt(@PathVariable id: UUID): ResponseEntity<ByteArray> {
        val (bytes, filename) = adminService.receiptPdf(id)
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$filename\"")
            .body(bytes)
    }

    @GetMapping("/orders/{id}/book-pdf")
    fun bookPdf(@PathVariable id: UUID): ResponseEntity<ByteArray> {
        val (bytes, filename) = adminService.bookPdf(id)
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$filename\"")
            .body(bytes)
    }
}
