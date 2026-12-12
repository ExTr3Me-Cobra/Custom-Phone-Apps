package com.labelrescue.core.ups

import org.junit.Assert.*
import org.junit.Test

class UpsLiveConfirmTest {
    private val good = "1Z5R89390357567127"

    @Test fun twoExactFramesConfirm() {
        val c = UpsLiveConfirm()
        assertNull(c.feed(listOf(good), listOf(good)))
        assertEquals(good, c.leader)
        val r = c.feed(listOf(good), listOf(good))!!
        assertEquals(good, r.tracking); assertFalse(r.fused)
    }

    @Test fun twoDifferentNumbersWait() {
        val other = "1Z999AA10123456784"
        assertTrue(UpsNumber.isValid(other))
        val c = UpsLiveConfirm()
        c.feed(listOf(good), listOf(good)); c.feed(listOf(other), listOf(other))
        assertNull(c.feed(listOf(other), listOf(other)))
        assertNull(c.feed(listOf(good), listOf(good)))
    }

    @Test fun fusesMisreadFrames() {
        val c = UpsLiveConfirm()
        assertNull(c.feed(emptyList(), listOf("1Z5R8939035756712Z")))
        assertNull(c.feed(emptyList(), listOf("1Z5R89390357S67127")))
        val r = c.feed(emptyList(), listOf("1Z5R8939O357567127"))!!
        assertEquals(good, r.tracking); assertTrue(r.fused)
    }

    @Test fun oldFramesDropOut() {
        val c = UpsLiveConfirm()
        c.feed(listOf(good), listOf(good))
        repeat(UpsLiveConfirm.WINDOW) { c.feed(emptyList(), emptyList()) }
        assertNull(c.feed(listOf(good), listOf(good)))
    }
}
