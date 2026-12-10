package app.getknit.knit.data.sticker

import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.sticker.StickerPackContract.Reason
import app.getknit.knit.data.sticker.StickerPackContract.Result
import app.getknit.knit.data.sticker.StickerPackImporter.Before
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The import's two steps (ADR 2026-12.xhy9): what [StickerPackImporter.before] decides with nothing read, and what
 * [StickerPackImporter.import] keeps — the door's bytes, all or nothing, under the caller Android named, pinned to the
 * certificate it signs with now and replaced only by a caller whose signing lineage holds that pin.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StickerPackImporterTest {
    private val caller = StickerPackCaller("com.example", certSha256 = "aa", label = "Example Stickers", lineage = setOf("aa"))
    private val key = "com.example/garden"

    /**
     * An in-memory store with the repository's rules: the veto sees the row the write replaces, a full store keeps
     * nothing, an update keeps `addedAt`. [beforeWrite] lands another write between the reads and this one's check.
     */
    private class FakeStore : StickerPackStore {
        val packs = HashMap<String, StickerPackEntity>()
        val items = HashMap<String, List<StickerPackItemEntity>>()
        var full = false
        var beforeWrite: (() -> Unit)? = null

        override suspend fun held(packKey: String) = packs[packKey]

        override suspend fun replace(
            pack: StickerPackEntity,
            items: List<StickerPackItemEntity>,
            veto: (held: StickerPackEntity?) -> StickerPackImporter.Outcome?,
        ): Replaced {
            beforeWrite?.let {
                beforeWrite = null
                it()
            }
            val held = packs[pack.packKey]
            veto(held)?.let { return Replaced.Vetoed(it) }
            if (full) return Replaced.Full
            packs[pack.packKey] = if (held == null) pack else pack.copy(addedAt = held.addedAt)
            this.items[pack.packKey] = items
            return Replaced.Stored(held)
        }
    }

    private val store = FakeStore()

    /** Each URI's bytes: its own name's, unless [reads] says otherwise. */
    private val reads = HashMap<String, StickerSourceRead>()
    private val asked = mutableListOf<String>()
    private val reader =
        StickerSourceReader { uri, _ ->
            asked += uri
            reads[uri] ?: StickerSourceRead.Bytes(uri.toByteArray())
        }

    /** The door: keeps a "sticker" as its bytes with a mark, turns down anything with "photo" in it. */
    private val door = { raw: ByteArray ->
        String(
            raw,
        ).takeUnless { "photo" in it }?.let { AttachmentStore.StickerBytes("image/webp", "kept:$it".toByteArray(), animated = false) }
    }

    private fun importer(clock: Long = 1_000) =
        StickerPackImporter(store, reader, door, clock = { clock }, work = UnconfinedTestDispatcher())

    private fun request(
        version: Int = 1,
        uris: List<String> = listOf("content://p/circle", "content://p/star"),
    ) = StickerPackContract.Request(
        packId = "garden",
        version = version,
        title = "Garden friends",
        publisher = "Example Studio",
        stickers = uris.mapIndexed { i, uri -> StickerPackContract.RequestedSticker("s$i", "Sticker $i", uri) },
    )

    @Test
    fun aNewPackIsAskedAboutWithNothingReadThenKeptAsTheDoorsBytesInOrder() =
        runTest {
            assertEquals(Before.Ask(update = false), importer().before(request(), caller))
            assertTrue("nothing is read before consent", asked.isEmpty())

            val outcome = importer().import(request(), caller)

            assertEquals(Result.Added, outcome.result)
            assertNull(outcome.refusal)
            val pack = store.packs.getValue(key)
            assertEquals("com.example", pack.callerPackage)
            assertEquals("aa", pack.callerCertSha256)
            assertEquals("Example Stickers", pack.callerLabel)
            assertEquals(1_000L, pack.addedAt)
            val kept = store.items.getValue(key)
            assertEquals(listOf("s0", "s1"), kept.map { it.stickerId })
            assertEquals(listOf(0, 1), kept.map { it.ord })
            assertArrayEquals("kept:content://p/circle".toByteArray(), kept[0].bytes)
        }

    @Test
    fun oneStickerThatIsNotAStickerRefusesThePackAndKeepsNothing() =
        runTest {
            val outcome = importer().import(request(uris = listOf("content://p/circle", "content://p/photo")), caller)

            assertEquals(Result.Refused, outcome.result)
            assertEquals(Reason.InvalidSticker, outcome.refusal?.reason)
            assertEquals(1, outcome.refusal?.index)
            assertTrue(store.packs.isEmpty())
        }

    @Test
    fun aStickerPastTheBoundOrUnreadableNamesItsIndex() =
        runTest {
            reads["content://p/star"] = StickerSourceRead.TooLarge
            val large = importer().import(request(), caller)
            assertEquals(Reason.TooLarge, large.refusal?.reason)
            assertEquals(1, large.refusal?.index)

            reads["content://p/circle"] = StickerSourceRead.Unreadable
            val unreadable = importer().import(request(), caller)
            assertEquals(Reason.Unreadable, unreadable.refusal?.reason)
            assertEquals(0, unreadable.refusal?.index)
            assertTrue(store.packs.isEmpty())
        }

    @Test
    fun aLaterVersionUpdatesInPlaceAndAnEqualOrEarlierOneIsUnchanged() =
        runTest {
            importer(clock = 1_000).import(request(version = 1), caller)

            assertEquals(Before.Done(StickerPackImporter.Outcome(Result.Unchanged)), importer().before(request(version = 1), caller))
            assertEquals(Before.Done(StickerPackImporter.Outcome(Result.Unchanged)), importer().before(request(version = 0), caller))
            assertEquals(Before.Ask(update = true), importer().before(request(version = 2), caller))

            val updated = importer(clock = 2_000).import(request(version = 2, uris = listOf("content://p/moon")), caller)
            assertEquals(Result.Updated, updated.result)
            val pack = store.packs.getValue(key)
            assertEquals(2, pack.version)
            assertEquals("an update keeps when the pack was first added", 1_000L, pack.addedAt)
            assertEquals(2_000L, pack.updatedAt)
            assertEquals(listOf("s0"), store.items.getValue(key).map { it.stickerId })
        }

    @Test
    fun anUpdateSignedByAnotherCertificateIsRefusedBeforeAndAfterConsent() =
        runTest {
            importer().import(request(version = 1), caller)
            val impostor = caller.copy(certSha256 = "bb", lineage = setOf("bb"))

            assertEquals(Before.Done(StickerPackImporter.Outcome.refused(Reason.SignerChanged)), importer().before(request(2), impostor))
            assertEquals(Reason.SignerChanged, importer().import(request(version = 2), impostor).refusal?.reason)
            assertEquals("aa", store.packs.getValue(key).callerCertSha256)
            assertEquals(1, store.packs.getValue(key).version)
        }

    @Test
    fun anotherAppsPackWithTheSameIdIsAPackOfItsOwn() =
        runTest {
            importer().import(request(), caller)
            val other = StickerPackCaller("org.other", certSha256 = "cc", label = "Other", lineage = setOf("cc"))

            assertEquals(Before.Ask(update = false), importer().before(request(), other))
            assertEquals(Result.Added, importer().import(request(), other).result)
            assertEquals(setOf(key, "org.other/garden"), store.packs.keys)
        }

    @Test
    fun aStickerTheDoorMakesLargerThanTheBoundIsTooLarge() =
        runTest {
            val big =
                StickerPackImporter(
                    store,
                    reader,
                    door = { AttachmentStore.StickerBytes("image/webp", ByteArray(StickerPackContract.MAX_STICKER_BYTES + 1), false) },
                    work = UnconfinedTestDispatcher(),
                )
            val outcome = big.import(request(), caller)
            assertEquals(Reason.TooLarge, outcome.refusal?.reason)
            assertEquals(0, outcome.refusal?.index)
            assertTrue(store.packs.isEmpty())
        }

    @Test
    fun aDoorThatThrowsOnAStickerRefusesThatStickerAndKeepsTheProcessUp() =
        runTest {
            // A codec that throws on another app's bytes, an OutOfMemoryError included, must not reach the import's
            // coroutine: nothing there catches it, and the process it would take down is the mesh's.
            for (thrown in listOf(OutOfMemoryError("a hostile canvas"), IllegalStateException("a codec gave up"))) {
                val throwing =
                    StickerPackImporter(
                        store,
                        reader,
                        door = { raw -> if ("star" in String(raw)) throw thrown else door(raw) },
                        work = UnconfinedTestDispatcher(),
                    )
                val outcome = throwing.import(request(), caller)
                assertEquals(thrown.toString(), Result.Refused, outcome.result)
                assertEquals(Reason.InvalidSticker, outcome.refusal?.reason)
                assertEquals(1, outcome.refusal?.index)
                assertTrue(store.packs.isEmpty())
            }
        }

    @Test
    fun aPackThatChangedHandsWhileItsStickersWereReadIsCheckedAgainInTheWrite() =
        runTest {
            // Asked about at version 2 with nothing held; version 3 lands after this import's reads, before its write.
            assertEquals(Before.Ask(update = false), importer().before(request(version = 2), caller))
            store.beforeWrite = { store.packs[key] = pack(version = 3, cert = "aa") }
            assertEquals(Result.Unchanged, importer().import(request(version = 2), caller).result)
            assertEquals(3, store.packs.getValue(key).version)

            // And one re-signed in the meantime is refused, not overwritten.
            store.beforeWrite = { store.packs[key] = pack(version = 1, cert = "zz") }
            assertEquals(Reason.SignerChanged, importer().import(request(version = 4), caller).refusal?.reason)
            assertEquals("zz", store.packs.getValue(key).callerCertSha256)
        }

    private fun pack(
        version: Int,
        cert: String,
    ) = StickerPackEntity(key, "com.example", cert, "Example Stickers", "garden", version, "Garden friends", "Example Studio", 1, 1)

    @Test
    fun aRotatedKeyUpdatesItsPackAndMovesThePinWhileAKeyRotatedAwayFromCannot() =
        runTest {
            importer().import(request(version = 1), caller)
            // The app rotated from "aa" to "bb": its lineage holds the pin, and the update takes its current key.
            val rotated = caller.copy(certSha256 = "bb", lineage = setOf("aa", "bb"))
            assertEquals(Before.Ask(update = true), importer().before(request(version = 2), rotated))
            assertEquals(Result.Updated, importer().import(request(version = 2), rotated).result)
            assertEquals("bb", store.packs.getValue(key).callerCertSha256)

            // An app signed with the retired "aa" alone (the real one uninstalled, its old key in other hands) is not it.
            val retired = caller.copy(certSha256 = "aa", lineage = setOf("aa"))
            assertEquals(Before.Done(StickerPackImporter.Outcome.refused(Reason.SignerChanged)), importer().before(request(3), retired))
            assertEquals(Reason.SignerChanged, importer().import(request(version = 3), retired).refusal?.reason)
            assertEquals(2, store.packs.getValue(key).version)
        }

    @Test
    fun readsThatOutrunTheDeadlineRefuseAtTheStickerBeingReadAndKeepNothing() =
        runTest {
            // Each read answers in time; the provider stalls on the second one past the pack's own deadline.
            val stalling =
                StickerPackImporter(
                    store,
                    reader = { uri, _ -> if (uri.endsWith("star")) awaitCancellation() else StickerSourceRead.Bytes(uri.toByteArray()) },
                    door = door,
                    work = UnconfinedTestDispatcher(testScheduler),
                    deadlineMs = 5_000,
                )

            val outcome = stalling.import(request(), caller)

            assertEquals(Reason.Unreadable, outcome.refusal?.reason)
            assertEquals(1, outcome.refusal?.index)
            assertEquals(5_000L, testScheduler.currentTime)
            assertTrue(store.packs.isEmpty())
        }

    @Test
    fun aFullStoreRefusesWithStorageFull() =
        runTest {
            store.full = true
            assertEquals(Reason.StorageFull, importer().import(request(), caller).refusal?.reason)
            assertTrue(store.packs.isEmpty())
        }
}
