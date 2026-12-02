package com.labelrescue.core.ups

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpsSignsTest {
    @Test
    fun tornSurePostLabel() {
        assertTrue(UpsSigns.present("PRETTYGARDEN\nSHIP TO: USPS 0564\nUPS SUREPOST\n1Z X25 4W5"))
        assertTrue(UpsSigns.present("1Z X25 4W5"))
        assertTrue(UpsSigns.present("UPS Ground Saver"))
    }

    @Test
    fun plainUspsLabelsDontCount() {
        assertFalse(UpsSigns.present("USPS TRACKING # EP\n9400 1362 0800 0312 2933 31\nPRIORITY MAIL"))
        assertFalse(UpsSigns.present("USPS GROUND ADVANTAGE\nSIZE 12"))
    }
}
