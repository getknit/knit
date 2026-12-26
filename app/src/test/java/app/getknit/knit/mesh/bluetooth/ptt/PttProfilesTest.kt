package app.getknit.knit.mesh.bluetooth.ptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.UUID

/**
 * The button families' exact-byte tables (GitHub #71, the bluetooth design pass's "exact-byte decode"): a value a table
 * does not list is [PttPress.Other], never a press. The HM-10 bytes are the BTECH BS-PTT's, captured on 2026-12-13.
 */
class PttProfilesTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    private fun PttProfile.of(vararg b: Int) = decode(bytes(*b))

    @Test
    fun hm10DecodesTheCapturedBsPttValuesExactly() {
        assertEquals(PttPress.Down, PttProfiles.HM10.of(0x01, 0x00))
        assertEquals(PttPress.Up, PttProfiles.HM10.of(0x00, 0x00))
    }

    @Test
    fun hm10TakesThePttZ01OneByteForm() {
        assertEquals(PttPress.Down, PttProfiles.HM10.of(0x01))
        assertEquals(PttPress.Up, PttProfiles.HM10.of(0x00))
    }

    @Test
    fun hm10RefusesEveryOtherValue() {
        // "non-zero = down" is what the public notes say; the table is exact, so none of these is a press.
        assertEquals(PttPress.Other("02"), PttProfiles.HM10.of(0x02))
        assertEquals(PttPress.Other("ff"), PttProfiles.HM10.of(0xFF))
        assertEquals(PttPress.Other("01 01"), PttProfiles.HM10.of(0x01, 0x01))
        assertEquals(PttPress.Other("00 01"), PttProfiles.HM10.of(0x00, 0x01))
        assertEquals(PttPress.Other("01 00 00"), PttProfiles.HM10.of(0x01, 0x00, 0x00))
        assertEquals(PttPress.Other("empty"), PttProfiles.HM10.of())
    }

    @Test
    fun aLongFrameIsOtherWithItsHexCut() {
        val long = PttProfiles.HM10.decode(ByteArray(20) { 0x01 })
        assertEquals(PttPress.Other("01 01 01 01 01 01 01 01 +12"), long)
    }

    @Test
    fun inricoTakesOneByteZeroAndOneOnly() {
        assertEquals(PttPress.Down, PttProfiles.INRICO.of(0x01))
        assertEquals(PttPress.Up, PttProfiles.INRICO.of(0x00))
        assertEquals("its emergency key is not a press", PttPress.Other("08"), PttProfiles.INRICO.of(0x08))
        assertEquals(PttPress.Other("01 00"), PttProfiles.INRICO.of(0x01, 0x00))
        assertEquals(PttPress.Other("empty"), PttProfiles.INRICO.of())
    }

    @Test
    fun ainaReadsOnlyThePtt1BitOfItsDocumentedMask() {
        assertEquals(PttPress.Down, PttProfiles.AINA.of(0x01))
        assertEquals("PTT1 with PTT2 held", PttPress.Down, PttProfiles.AINA.of(0x05))
        assertEquals(PttPress.Up, PttProfiles.AINA.of(0x00))
        assertEquals("PTT2 alone is PTT1 up", PttPress.Up, PttProfiles.AINA.of(0x04))
        assertEquals("an undocumented bit", PttPress.Other("09"), PttProfiles.AINA.of(0x09))
        assertEquals("the config bits are not a button", PttPress.Other("30"), PttProfiles.AINA.of(0x30))
        assertEquals(PttPress.Other("01 00"), PttProfiles.AINA.of(0x01, 0x00))
        assertEquals(PttPress.Other("empty"), PttProfiles.AINA.of())
    }

    @Test
    fun theProfileIsChosenByTheServicesDiscovered() {
        val ffe0 = PttProfiles.HM10.service
        val inrico = PttProfiles.INRICO.service
        assertSame(PttProfiles.HM10, PttProfiles.forServices(setOf(ffe0, PttProfiles.BATTERY_SERVICE), preferred = null))
        assertSame("the specific service before generic FFE0", PttProfiles.INRICO, PttProfiles.forServices(setOf(ffe0, inrico), null))
        assertSame("the association's choice when served", PttProfiles.HM10, PttProfiles.forServices(setOf(ffe0, inrico), "hm10"))
        assertSame("a choice the puck does not serve is passed over", PttProfiles.HM10, PttProfiles.forServices(setOf(ffe0), "inrico"))
        assertNull(PttProfiles.forServices(setOf(UUID.randomUUID(), PttProfiles.BATTERY_SERVICE), "hm10"))
        assertNull(PttProfiles.forServices(emptySet(), null))
    }

    @Test
    fun aBatteryLevelIsOneByteInRange() {
        assertEquals(53, PttProfiles.batteryPercent(bytes(0x35))) // the BS-PTT's read
        assertEquals(100, PttProfiles.batteryPercent(bytes(100)))
        assertNull(PttProfiles.batteryPercent(bytes(101)))
        assertNull(PttProfiles.batteryPercent(bytes(0xFF)))
        assertNull(PttProfiles.batteryPercent(bytes()))
        assertNull(PttProfiles.batteryPercent(bytes(50, 0)))
    }

    @Test
    fun anAdvertNamesItsFamilyAndAnyOtherIsAuto() {
        assertEquals("hm10", PttProfiles.forAdvert(listOf(PttProfiles.HM10.service)))
        assertEquals("inrico", PttProfiles.forAdvert(listOf(PttProfiles.HM10.service, PttProfiles.INRICO.service)))
        assertEquals(PttProfiles.AUTO, PttProfiles.forAdvert(emptyList()))
        assertEquals(PttProfiles.AUTO, PttProfiles.forAdvert(listOf(PttProfiles.BATTERY_SERVICE)))
    }

    @Test
    fun autoNamesNoProfileSoDiscoveryPicksBySpecificServiceFirst() {
        assertNull(PttProfiles.byName(PttProfiles.AUTO))
        val both = setOf(PttProfiles.HM10.service, PttProfiles.AINA.service)
        assertSame(PttProfiles.AINA, PttProfiles.forServices(both, PttProfiles.AUTO))
        assertSame(PttProfiles.HM10, PttProfiles.forServices(setOf(PttProfiles.HM10.service), PttProfiles.AUTO))
    }
}
