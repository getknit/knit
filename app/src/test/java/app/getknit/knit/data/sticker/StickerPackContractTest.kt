package app.getknit.knit.data.sticker

import app.getknit.knit.data.sticker.StickerPackContract.Parsed
import app.getknit.knit.data.sticker.StickerPackContract.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The import's request shape (`docs/STICKER_PACKS.md`, ADR 2026-12.xhy9): every refusal it names, and what it keeps. */
class StickerPackContractTest {
    private val outside = { uri: String -> uri.startsWith("content://com.example.packs/") }

    private fun parse(
        contract: Int? = StickerPackContract.VERSION,
        packId: String? = "garden",
        version: Int? = 1,
        title: String? = "Garden friends",
        publisher: String? = "Example Studio",
        ids: List<String?>? = listOf("circle", "star"),
        labels: List<String?>? = listOf("Coral circle", "Violet star"),
        uris: List<String?> = listOf("content://com.example.packs/garden/circle.webp", "content://com.example.packs/garden/star.webp"),
    ) = StickerPackContract.parse(contract, packId, version, title, publisher, ids, labels, uris, outside)

    private fun refused(parsed: Parsed): Reason = (parsed as Parsed.Refused).refusal.reason

    @Test
    fun aWellFormedRequestKeepsEveryStickerInTheCallersOrder() {
        val request = (parse() as Parsed.Ok).request
        assertEquals("garden", request.packId)
        assertEquals(1, request.version)
        assertEquals("Garden friends", request.title)
        assertEquals(listOf("circle", "star"), request.stickers.map { it.id })
        assertEquals(listOf("Coral circle", "Violet star"), request.stickers.map { it.label })
        assertEquals("content://com.example.packs/garden/star.webp", request.stickers[1].uri)
    }

    @Test
    fun aContractAboveThisKnitsIsUnsupportedSoTheCallerCanAskAgainWithOneItSpeaks() {
        assertEquals(Reason.Unsupported, refused(parse(contract = StickerPackContract.VERSION + 1)))
        assertEquals("unsupported_contract", Reason.Unsupported.wire)
    }

    @Test
    fun aMissingContractOrABadIdOrVersionIsABadRequest() {
        assertEquals(Reason.BadRequest, refused(parse(contract = null)))
        assertEquals(Reason.BadRequest, refused(parse(contract = 0)))
        assertEquals(Reason.BadRequest, refused(parse(packId = null)))
        assertEquals(Reason.BadRequest, refused(parse(packId = "Garden")))
        assertEquals(Reason.BadRequest, refused(parse(packId = "../x")))
        assertEquals(Reason.BadRequest, refused(parse(packId = "a".repeat(65))))
        assertEquals(Reason.BadRequest, refused(parse(version = 0)))
        assertEquals(Reason.BadRequest, refused(parse(version = null)))
    }

    @Test
    fun wordsOverTheirBoundOrBlankAreRefusedRatherThanCut() {
        assertEquals(Reason.BadRequest, refused(parse(title = "t".repeat(StickerPackContract.MAX_TITLE + 1))))
        assertEquals(Reason.BadRequest, refused(parse(publisher = " ")))
        assertEquals(Reason.BadRequest, refused(parse(labels = listOf("x".repeat(StickerPackContract.MAX_LABEL + 1), "ok"))))
        assertEquals(Reason.BadRequest, refused(parse(labels = listOf("‮", "ok"))))
    }

    @Test
    fun anotherAppsWordsLoseTheirControlAndDirectionCharacters() {
        val request = (parse(title = "Garden‮ friends\n", labels = listOf("Coral\u0000 circle", "star")) as Parsed.Ok).request
        assertEquals("Garden friends", request.title)
        assertEquals("Coral circle", request.stickers[0].label)
    }

    @Test
    fun theStickerListsMustMatchTheItemsAndHoldUniqueIds() {
        assertEquals(Reason.BadRequest, refused(parse(uris = emptyList(), ids = emptyList(), labels = emptyList())))
        assertEquals(Reason.BadRequest, refused(parse(ids = listOf("circle"))))
        assertEquals(Reason.BadRequest, refused(parse(labels = null)))
        assertEquals(Reason.BadRequest, refused(parse(ids = listOf("circle", "circle"))))
        assertEquals(Reason.BadRequest, refused(parse(ids = listOf("circle", null))))
    }

    @Test
    fun aUriKnitMayNotReadRefusesTheWholeRequest() {
        val own = listOf("content://com.example.packs/garden/circle.webp", "content://app.getknit.knit.fileprovider/x")
        assertEquals(Reason.BadRequest, refused(parse(uris = own)))
        assertEquals(Reason.BadRequest, refused(parse(uris = listOf("content://com.example.packs/a", null))))
    }

    @Test
    fun morePicturesThanAPackHoldsIsTooMany() {
        val n = StickerPackContract.MAX_STICKERS + 1
        val parsed =
            parse(
                ids = List(n) { "s$it" },
                labels = List(n) { "Sticker $it" },
                uris = List(n) { "content://com.example.packs/garden/$it.webp" },
            )
        assertEquals(Reason.TooMany, refused(parsed))
        val most = StickerPackContract.MAX_STICKERS
        assertTrue(
            parse(ids = List(most) { "s$it" }, labels = List(most) { "S $it" }, uris = List(most) { "content://com.example.packs/$it" })
                is Parsed.Ok,
        )
    }

    @Test
    fun aPackIsKeptUnderTheCallersPackageThatAndroidNamed() {
        assertEquals("com.example/garden", StickerPackContract.packKey("com.example", "garden"))
    }
}
