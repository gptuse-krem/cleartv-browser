package com.cleartv.browser.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceKindTest {
    @Test fun androidTvProjectorIsTv() =
        assertEquals(DeviceKind.TV, DeviceKind.classify(television = true, touchscreen = false, smallestWidthDp = 540))

    @Test fun projectorWithoutTouchOnPlainAndroidIsTv() =
        assertEquals(DeviceKind.TV, DeviceKind.classify(television = false, touchscreen = false, smallestWidthDp = 720))

    @Test fun tabletBySmallestWidth() =
        assertEquals(DeviceKind.TABLET, DeviceKind.classify(television = false, touchscreen = true, smallestWidthDp = 600))

    @Test fun phone() =
        assertEquals(DeviceKind.PHONE, DeviceKind.classify(television = false, touchscreen = true, smallestWidthDp = 411))

    @Test fun fullscreenOfferOnlyForTvAndTablet() {
        assertTrue(DeviceKind.TV.offersFullscreen)
        assertTrue(DeviceKind.TABLET.offersFullscreen)
        assertFalse(DeviceKind.PHONE.offersFullscreen)
    }
}
