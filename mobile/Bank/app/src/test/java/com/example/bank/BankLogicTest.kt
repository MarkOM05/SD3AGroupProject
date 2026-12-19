package com.example.bank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BankLogicTest {

    // ---------------- validateProperty ----------------

    @Test
    fun validProperty_returnsNoError() {
        assertNull(BankLogic.validateProperty(90, 3, 350_000))
    }

    @Test
    fun zeroFloorArea_returnsError() {
        assertEquals(
            "Floor area must be a positive number",
            BankLogic.validateProperty(0, 3, 350_000)
        )
    }

    @Test
    fun nullFloorArea_returnsError() {
        assertEquals(
            "Floor area must be a positive number",
            BankLogic.validateProperty(null, 3, 350_000)
        )
    }

    @Test
    fun negativeBedrooms_returnsError() {
        assertEquals(
            "Bedrooms must be 0 or more",
            BankLogic.validateProperty(90, -1, 350_000)
        )
    }

    @Test
    fun zeroAskingPrice_returnsError() {
        assertEquals(
            "Asking price must be a positive number",
            BankLogic.validateProperty(90, 3, 0)
        )
    }

    @Test
    fun bedroomsZero_isValid() {
        assertNull(BankLogic.validateProperty(90, 0, 350_000))
    }

    // ---------------- computeDtiFallback ----------------

    @Test
    fun dti_zeroIncome_returnsZero() {
        assertEquals(0.0, BankLogic.computeDtiFallback(0.0, 500.0), 0.001)
    }

    @Test
    fun dti_normalValues() {
        // debts 500/month, income 60,000/year -> 10.0
        assertEquals(10.0, BankLogic.computeDtiFallback(60000.0, 500.0), 0.001)
    }

    @Test
    fun dti_roundsToOneDecimal() {
        // debts 100/month, income 30,000/year -> 4.0
        assertEquals(4.0, BankLogic.computeDtiFallback(30000.0, 100.0), 0.001)
    }

    // ---------------- mapStatus ----------------

    @Test
    fun mapStatus_declinedDecision() {
        assertEquals("Declined", BankLogic.mapStatus("Decline", "Applied"))
    }

    @Test
    fun mapStatus_declineCaseInsensitive() {
        assertEquals("Declined", BankLogic.mapStatus("decline", "Applied"))
    }

    @Test
    fun mapStatus_usesDocStatus() {
        assertEquals("AI Deliberated", BankLogic.mapStatus("Approve", "AI Deliberated"))
    }

    @Test
    fun mapStatus_nullStatus_defaultsToApplied() {
        assertEquals("Applied", BankLogic.mapStatus("Approve", null))
    }

    // ---------------- statusIndex ----------------

    private val steps = listOf(
        "Applied", "AI Deliberated", "Underwriter Approved", "Funded", "Closed"
    )

    @Test
    fun statusIndex_declinedIsOne() {
        assertEquals(1, BankLogic.statusIndex("Declined", steps))
    }

    @Test
    fun statusIndex_knownStatus() {
        assertEquals(3, BankLogic.statusIndex("Funded", steps))
    }

    @Test
    fun statusIndex_unknownDefaultsToZero() {
        assertEquals(0, BankLogic.statusIndex("SomethingElse", steps))
    }

    // ---------------- formatMessageTime ----------------

    @Test
    fun messageTime_today_isHHmm() {
        val now = 1_700_000_000_000L
        val out = BankLogic.formatMessageTime(now - 60_000L, now)
        assertTrue(out.matches(Regex("""\d{2}:\d{2}""")))
    }

    @Test
    fun messageTime_olderThan24h_includesDate() {
        val now = 1_700_000_000_000L
        val out = BankLogic.formatMessageTime(now - 2L * 24 * 60 * 60 * 1000, now)
        // dd MMM HH:mm
        assertTrue(out.contains(":"))
        assertTrue(out.length > 5)
    }

    @Test
    fun messageTime_zero_returnsEmpty() {
        assertEquals("", BankLogic.formatMessageTime(0L))
    }

    @Test
    fun messageTime_negative_returnsEmpty() {
        assertEquals("", BankLogic.formatMessageTime(-1L))
    }

    // ---------------- resolveBrokerId ----------------

    @Test
    fun brokerId_assignedTakesPriority() {
        assertEquals("a", BankLogic.resolveBrokerId("a", "b", "c"))
    }

    @Test
    fun brokerId_fallsBackToBrokerId() {
        assertEquals("b", BankLogic.resolveBrokerId(null, "b", "c"))
    }

    @Test
    fun brokerId_fallsBackToAssignedBroker() {
        assertEquals("c", BankLogic.resolveBrokerId(null, null, "c"))
    }

    @Test
    fun brokerId_allNull_returnsNull() {
        assertNull(BankLogic.resolveBrokerId(null, null, null))
    }

    // ---------------- static lists ----------------

    @Test
    fun counties_has26() {
        assertEquals(26, BankLogic.counties().size)
    }

    @Test
    fun propertyTypes_hasSix() {
        assertEquals(6, BankLogic.propertyTypes().size)
    }

    @Test
    fun berValues_has15() {
        assertEquals(15, BankLogic.berValues().size)
    }

    // Daft Unit Tests

    @Test
    fun listingUrl_daft_isSupported() {
        assertTrue(
            BankLogic.isSupportedListingUrl(
                "https://www.daft.ie/for-sale/70-the-glade-athenry-co-galway/6746675"
            )
        )
    }
}