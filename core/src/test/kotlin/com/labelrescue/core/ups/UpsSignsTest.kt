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
        // Dec 14 export, scan 153925: a plain USPS Ground Advantage label, "USPS" read as "UPS" twice.
        assertFalse(UpsSigns.present("GROUND ADVANTAGE\nUPS\nCrealed 17(m 2026\nUPS GROUND ADVANTAGE\nUSPS TRACKING # EP"))
        assertTrue(UpsSigns.present("UPS\nSHIP TO:"))  // a lone UPS with no USPS service name still counts
        assertTrue(UpsSigns.present("UPS SUREPOST\nUSPS TRACKING #"))
    }

    @Test
    fun uspsNumberStartAsDualLabelSign() {
        // Owner, Dec 16: a 26-digit USPS number starting 9261 29 = a UPS SurePost / Ground Saver label.
        assertTrue(UpsSigns.uspsStart("92612909838531581003836497"))
        assertTrue(UpsSigns.uspsStart("9261 2909 8385 3158 1003 8364 97"))
        assertFalse(UpsSigns.uspsStart("9261290983853158100383"))        // 22 digits
        assertFalse(UpsSigns.uspsStart("92001909838531581003836497"))    // another 92 start
        assertFalse(UpsSigns.uspsStart("9400136208000312293331"))
        assertFalse(UpsSigns.uspsStart(null))
    }

    @Test fun mailInnovationsLabelHasNoOneZ() {
        assertTrue(UpsSigns.mailInnovationsOnly("PARCEL SELECT\nU.S. POSTAGE PAID\nUPS MAIL INNOVATIONS\neVS\nUSPS TRACKING # eVS"))
        assertFalse(UpsSigns.mailInnovationsOnly("UPS GROUND SAVER\nTRACKING #: 1Z 16D 13W YW 7335 3346\nUPS MAIL INNOVATIONS"))
        assertFalse(UpsSigns.mailInnovationsOnly("UPS SUREPOST\nUSPS TRACKING # eVS"))
        assertTrue(UpsSigns.mailInnovationsOnly("UPSMI\nUSPS PARCEL SELECT\nU.S. POSTAGE PAID\nWASHINGTON DC\nPERMIT NO. 3024\nUSPS TRACKING # USPS Ship"))
        assertFalse(UpsSigns.mailInnovationsOnly(null))
    }
    @Test fun printedOneZNeedsMostOfTheNumber() {
        // export 20261221-1911, photo 182842: the 1Z line was read, the service words were not
        assertTrue(UpsSigns.printedOneZ("1z 1y2f47 yw05125494 usps delmeat"))
        assertFalse(UpsSigns.printedOneZ("usps tracking # 1z 1y2f4"))
        assertFalse(UpsSigns.printedOneZ("usps ground advantage 9400 1362 0800 0434 3631 96"))
    }
    @Test fun upsOnlyNeedsPlainGroundOnTwoPhotosAndNoUspsWord() {
        // export 20261222-1655, photo 161316: a plain UPS Ground label as the text reader gave it
        val f = "AMAZON FULFILLMENT SERVICES\n14 LBS\nSHIP TO:\nVT 056 0--01\nUPS GFOUND\nTRACKING#:1Z X26 219 103 7417 1045\nBILLING: P/P"
        assertTrue(UpsSigns.upsOnly(listOf(f, f.replace("GFOUND", "GFIOUND"), "SMILE")))
        assertFalse(UpsSigns.upsOnly(listOf(f, "SMILE")))                                  // "UPS GROUND" on one photo only
        assertFalse(UpsSigns.upsOnly(listOf(f, f, "USPS TRACKING #eVS")))                  // a USPS word on any photo
        assertFalse(UpsSigns.upsOnly(listOf(f, f, "U.S. POSTAGE PAID")))
        val saver = "UPS GROUND SAVER\nTRACKING #: 1Z Y8R 011 YW 0073 8510"
        assertFalse(UpsSigns.upsOnly(listOf(saver, saver)))
        val torn = "UPS GROUND\nTRACKING #: 1Z Y8R 011 YW 0073 8510"                      // SAVER not read: the 1Z still says dual label
        assertFalse(UpsSigns.upsOnly(listOf(torn, torn)))
        assertFalse(UpsSigns.upsOnly(listOf("UPS GROUND ADVANTAGE\n1Z X26 219 03 7417 1045", "UPS GROUND ADVANTAGE")))   // USPS read as UPS
        assertFalse(UpsSigns.upsOnly(listOf("UPS GROUND", "UPS GROUND")))                  // no printed 1Z
    }
}
