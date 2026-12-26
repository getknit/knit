package app.getknit.knit.mesh.bluetooth.ptt

import app.getknit.knit.ptt.PttChooserStart
import app.getknit.knit.ptt.PttChosen
import app.getknit.knit.ptt.PttDeviceRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.regex.Pattern

/**
 * Choosing the button in Android's own device list (GitHub #71, ADR 2026-12.9f2t): the filters, when not to ask, what a
 * result names, and which of Android's records are given back.
 */
class PttChoicePolicyTest {
    private val name = Pattern.compile(PttChoicePolicy.NAME_PATTERN)

    @Test
    fun theNameFilterFindsTheKnownButtons() {
        for (n in listOf("PTT-1", "BT-PTT-Z", "PTT-Z01", "Blu-PTT", "aptt v2")) {
            assertTrue(n, name.matcher(n).find())
        }
    }

    @Test
    fun theNameFilterMissesTheNeighboursOfTheSpikeScans() {
        // Named devices heard beside the BS-PTT in the 2026-12 scans, the FFE0 battery among them.
        for (n in listOf("Govee_H6102_2541", "LT-12100BG-A01772", "LE-OpenRun Pro", "EasyTouch 352012309", "Sound bar")) {
            assertFalse(n, name.matcher(n).find())
        }
    }

    @Test
    fun hm10IsFoundByNameNeverByItsGenericService() {
        val services = PttChoicePolicy.FILTERS.mapNotNull { it.service }
        assertFalse(PttProfiles.HM10.service in services)
        assertEquals(listOf(PttProfiles.INRICO.service, PttProfiles.AINA.service), services)
        assertEquals(PttChooserFilter(null, PttChoicePolicy.NAME_PATTERN), PttChoicePolicy.FILTERS.last())
        assertTrue(
            "one filter is either a service or the name",
            PttChoicePolicy.FILTERS.none { it.service != null && it.namePattern != null },
        )
    }

    @Test
    fun theListIsAskedForOnlyWhenItCanHearSomething() {
        fun refusal(
            screenGone: Boolean = false,
            supported: Boolean = true,
            adapterOn: Boolean? = true,
            locationOn: Boolean = true,
        ) = PttChoicePolicy.refusal(screenGone, supported, adapterOn, locationOn)
        assertEquals(PttChooserStart.Failed, refusal(supported = false))
        assertEquals(PttChooserStart.Failed, refusal(adapterOn = null))
        assertEquals(PttChooserStart.BluetoothOff, refusal(adapterOn = false, locationOn = false))
        assertEquals(PttChooserStart.LocationOff, refusal(locationOn = false))
        assertNull(refusal())
    }

    @Test
    fun aScreenAlreadyGoneIsCancelledBeforeAnythingElse() {
        // The disarm before open() can take 5 s; Android 10 to 12 would end the search with that screen, unanswered.
        assertEquals(PttChooserStart.Cancelled, PttChoicePolicy.refusal(true, supported = false, adapterOn = false, locationOn = false))
    }

    @Test
    fun onlyAndroid10To12EndTheSearchWithTheScreen() {
        for (sdk in 29..32) assertTrue("$sdk", PttChoicePolicy.searchEndsWithScreen(sdk))
        for (sdk in 33..37) assertFalse("$sdk", PttChoicePolicy.searchEndsWithScreen(sdk))
    }

    @Test
    fun theOpenBoundOutlastsTheSystemsTwentySeconds() {
        assertTrue(PttChoicePolicy.OPEN_BOUND_MS in 20_001L..25_000L)
    }

    @Test
    fun resultCodesThatAreNotOk() {
        assertEquals(PttChosen.Cancelled, PttChoicePolicy.notChosen(PttChoicePolicy.RESULT_CANCELED))
        assertEquals(PttChosen.Cancelled, PttChoicePolicy.notChosen(PttChoicePolicy.RESULT_USER_REJECTED))
        assertEquals(PttChosen.NothingFound, PttChoicePolicy.notChosen(PttChoicePolicy.RESULT_DISCOVERY_TIMEOUT))
        assertEquals("RESULT_INTERNAL_ERROR", PttChosen.Failed, PttChoicePolicy.notChosen(3))
        assertEquals("RESULT_SECURITY_ERROR", PttChosen.Failed, PttChoicePolicy.notChosen(4))
    }

    @Test
    fun aChosenAddressIsUpperCased() {
        val ref = PttChoicePolicy.chosen("f4:84:4c:41:19:d9", null, null, sdkInt = 33)
        assertEquals(PttDeviceRef("F4:84:4C:41:19:D9", null, PttProfiles.AUTO), ref)
    }

    @Test
    fun anAddressNoStackCouldDialIsRefused() {
        for (a in listOf(null, "", "F4:84:4C:41:19", "F4-84-4C-41-19-D9", "G4:84:4C:41:19:D9", "F4:84:4C:41:19:D9:00")) {
            assertNull("$a", PttChoicePolicy.chosen(a, null, null, sdkInt = 35))
        }
    }

    @Test
    fun theAddressTypeIsKeptOnlyWhereItCanBeReadAndIsPublicOrRandom() {
        val a = "F4:84:4C:41:19:D9"
        assertEquals(0, PttChoicePolicy.chosen(a, 0, null, sdkInt = 35)?.addressType)
        assertEquals(1, PttChoicePolicy.chosen(a, 1, null, sdkInt = 36)?.addressType)
        assertNull("ADDRESS_TYPE_ANONYMOUS", PttChoicePolicy.chosen(a, 0xFF, null, sdkInt = 35)?.addressType)
        assertNull("ADDRESS_TYPE_UNKNOWN", PttChoicePolicy.chosen(a, 0xFFFF, null, sdkInt = 35)?.addressType)
        assertNull("below API 35 nothing reads it", PttChoicePolicy.chosen(a, 0, null, sdkInt = 34)?.addressType)
    }

    @Test
    fun theProfileComesFromTheAdvertElseAuto() {
        val a = "F4:84:4C:41:19:D9"
        assertEquals("hm10", PttChoicePolicy.chosen(a, 0, listOf(PttProfiles.HM10.service), 35)?.profile)
        assertEquals("inrico", PttChoicePolicy.chosen(a, 0, listOf(PttProfiles.INRICO.service), 35)?.profile)
        assertEquals("an advert with no known service", PttProfiles.AUTO, PttChoicePolicy.chosen(a, 0, emptyList(), 35)?.profile)
        assertEquals("Android 13: the address only", PttProfiles.AUTO, PttChoicePolicy.chosen(a, null, null, 33)?.profile)
    }

    @Test
    fun releaseGivesBackEveryOtherDevicesRecords() {
        val records = listOf(PttAssociation(3, "aa:bb:cc:dd:ee:01"), PttAssociation(5, "f4:84:4c:41:19:d9"))
        assertEquals(listOf(records[0]), PttChoicePolicy.stale(records, "F4:84:4C:41:19:D9"))
    }

    @Test
    fun releaseKeepsOnlyTheNewestRecordOfTheKeptButton() {
        // Choosing the same device again makes a second record with a new id.
        val records = listOf(PttAssociation(7, "f4:84:4c:41:19:d9"), PttAssociation(9, "f4:84:4c:41:19:d9"))
        assertEquals(listOf(records[0]), PttChoicePolicy.stale(records, "F4:84:4C:41:19:D9"))
    }

    @Test
    fun forgetGivesBackEverything() {
        val records = listOf(PttAssociation(7, "f4:84:4c:41:19:d9"), PttAssociation(null, "AA:BB:CC:DD:EE:01"))
        assertEquals(records, PttChoicePolicy.stale(records, null))
    }

    @Test
    fun beforeApi33TheKeptButtonsRecordStays() {
        val records = listOf(PttAssociation(null, "F4:84:4C:41:19:D9"), PttAssociation(null, "AA:BB:CC:DD:EE:01"))
        assertEquals(listOf(records[1]), PttChoicePolicy.stale(records, "F4:84:4C:41:19:D9"))
        assertEquals(emptyList<PttAssociation>(), PttChoicePolicy.stale(emptyList(), "F4:84:4C:41:19:D9"))
    }
}
