package com.atlaso.service

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant

class NudgeEmailTemplateTest {

    private val url = "https://myatlaso.com/trips/abc/preview"
    private val offer = NudgeOffer(
        code = "VIETNAM10",
        label = "10% off",
        fullPriceMinor = 299900,
        finalPriceMinor = 269910,
        validUntil = Instant.parse("2027-01-03T12:00:00Z"),
    )

    @Test
    fun `with a coupon it shows the code, both prices and the expiry`() {
        val html = EmailService.buildNudgeHtml("Bindu G B", "Vietnam", url, null, offer)
        assertTrue(html.contains("Hi Bindu,"))
        assertTrue(html.contains("VIETNAM10"))
        assertTrue(html.contains("₹2,999"))
        assertTrue(html.contains("₹2,699.10"))
        assertTrue(html.contains("Valid until 3 Jan"))
        assertTrue(html.contains(url))
    }

    @Test
    fun `without a coupon it has no offer box`() {
        val html = EmailService.buildNudgeHtml(null, "Vietnam", url, null, null)
        assertTrue(html.contains("Hi,"))
        assertFalse(html.contains("with code"))
    }

    @Test
    fun `escapes the user-controlled title and name`() {
        val html = EmailService.buildNudgeHtml("<b>x</b>", "Goa <script>", url, null, null)
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("Goa &lt;script&gt;"))
        assertTrue(html.contains("Hi &lt;b&gt;x&lt;/b&gt;,"))
    }

    @Test
    fun `subject mentions the offer when there is one`() {
        assertEquals("10% off your Vietnam photobook", EmailService.nudgeSubject("Vietnam", offer))
        assertEquals("Your Vietnam photobook is still waiting", EmailService.nudgeSubject("Vietnam", null))
    }
}

class EmailUtmTest {
    @Test
    fun `tags a link with email UTM params, keeping any existing query`() {
        assertEquals(
            "https://myatlaso.com/trips/t/preview?utm_source=email&utm_medium=email&utm_campaign=nudge",
            EmailService.withUtm("https://myatlaso.com/trips/t/preview", "nudge"),
        )
        assertEquals(
            "https://myatlaso.com/x?a=1&utm_source=email&utm_medium=email&utm_campaign=book_ready",
            EmailService.withUtm("https://myatlaso.com/x?a=1", "book_ready"),
        )
    }

    @Test
    fun `the nudge email's footer link is tagged too`() {
        val html = EmailService.buildNudgeHtml("Bindu", "Vietnam", "https://myatlaso.com/trips/t/preview", null, null)
        assertTrue(html.contains("https://myatlaso.com?utm_source=email&utm_medium=email&utm_campaign=nudge"))
    }
}

class NudgeCouponCodeTest {
    @Test
    fun `builds the code from the title letters, the percent and three unambiguous chars`() {
        val code = AdminService.nudgeCouponCode("Vietnam 2026!", 10, java.util.Random(1))
        assertTrue(code.matches(Regex("VIETNAM10[A-HJ-KM-NP-Z2-9]{3}")), code)
    }

    @Test
    fun `caps the stem at eight letters and falls back when the title has none`() {
        assertTrue(AdminService.nudgeCouponCode("Switzerland", 10).startsWith("SWITZERL10"))
        assertTrue(AdminService.nudgeCouponCode("2026", 10).startsWith("ATLASO10"))
    }
}
