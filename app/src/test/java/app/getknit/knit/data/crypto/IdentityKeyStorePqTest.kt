package app.getknit.knit.data.crypto

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.crypto.cryptoCbor
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.pq.deterministicPqSigner
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import com.google.crypto.tink.PublicKeyVerify
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * [IdentityKeyStore]'s post-quantum keys (ADR 2026-11.d97g; the pqxdh contract §3, the Android order's item 4): the
 * ML-KEM-1024 prekeys rotate with the X25519 prekey in their own id space, the newest five kept; nothing is minted while
 * post-quantum is off; the published own `pqkeys` frame is kept in the same file; and the ML-DSA-87 key is derived from
 * Tink's Ed25519 bytes, which this pins are RFC 8032's seed. The trap the order names: the old `mint` rebuilt `Stored`
 * from three arguments and dropped every newer field on each X25519 rotation.
 */
@RunWith(AndroidJUnit4::class)
class IdentityKeyStorePqTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val cipher = FakeKeystoreCipher()
    private val file = File(context.filesDir, IdentityKeyStore.FILE_NAME)
    private val secret =
        KeystoreSecret(context, IdentityKeyStore.KEYSTORE_ALIAS, IdentityKeyStore.FILE_NAME, cipher = cipher, sleep = {})

    private var pq = true

    private fun store() = IdentityKeyStore(secret, sleep = {}, pqOn = { pq })

    @After
    fun tearDown() {
        file.delete()
    }

    private fun published(
        version: Long,
        kpkid: Int,
    ) = PublishedPqKeys(version, kpkid, sig = ByteArray(64) { 1 }, signed = ByteArray(9000) { (it % 251).toByte() })

    @Test
    fun withPostQuantumOffNothingIsMinted() {
        pq = false
        val store = store()

        assertTrue(store.rotatePrekeyIfDue(NOW))
        store.rotatePrekey(NOW + 1)
        assertNull(store.currentPqPrekey(NOW + 2))
        assertFalse(store.pqPublishOwed())
        assertNull(store.pqPrekeySeedFor(1))
        assertEquals(2, store.currentPrekey(NOW + 2).id)

        pq = true
        assertNull("nothing was stored while off", store().pqPrekeySeedFor(1))
    }

    @Test
    fun theFirstCallAfterTheSwitchTurnsOnMintsTheKemPrekeyAloneAndAPublicationIsOwed() {
        pq = false
        val store = store()
        assertTrue(store.rotatePrekeyIfDue(NOW))

        pq = true
        assertFalse("a KEM-only mint has nothing for the profile", store.rotatePrekeyIfDue(NOW + 1))
        assertEquals(1, store.currentPrekey(NOW + 1).id)
        val kem = checkNotNull(store.currentPqPrekey(NOW + 1))
        assertEquals(1, kem.id)
        assertTrue(store.pqPublishOwed())

        val seed = checkNotNull(store.pqPrekeySeedFor(1))
        assertEquals(PqCrypto.MLKEM_SEED_BYTES, seed.size)
        assertArrayEquals(PqCrypto.mlKemPublicKey(seed), kem.pub)
        assertTrue(PqCrypto.acceptsEncapsulationKey(kem.pub))
        assertTrue("signed by the identity over pqspk's bytes", verifies(store, RatchetCrypto.pqspkSigningBytes(1, kem.pub), kem.sig))
        assertFalse(verifies(store, RatchetCrypto.spkSigningBytes(1, kem.pub), kem.sig))
    }

    @Test
    fun currentPqPrekeyMintsTheFirstOnDemandWhenOn() {
        val store = store()
        assertEquals(1, checkNotNull(store.currentPqPrekey(NOW)).id)
        assertEquals(1, checkNotNull(store().currentPqPrekey(NOW + 1)).id)
    }

    @Test
    fun theKemPrekeyRotatesWithTheX25519OneAndTheNewestFiveAreKept() {
        val store = store()
        assertTrue(store.rotatePrekeyIfDue(NOW))
        assertEquals(1, checkNotNull(store.currentPqPrekey(NOW)).id)
        assertFalse("neither is due", store.rotatePrekeyIfDue(NOW + 1))

        var at = NOW
        repeat(6) {
            at += ROTATE
            assertTrue(store.rotatePrekeyIfDue(at))
        }

        assertEquals(7, store.currentPrekey(at).id)
        assertEquals(7, checkNotNull(store.currentPqPrekey(at)).id)
        val reloaded = store()
        listOf(1, 2).forEach {
            assertNull("kpkid $it pruned", reloaded.pqPrekeySeedFor(it))
            assertNull("pkid $it pruned", reloaded.prekeyPrivFor(it))
        }
        (3..7).forEach {
            assertNotNull("kpkid $it kept", reloaded.pqPrekeySeedFor(it))
            assertNotNull("pkid $it kept", reloaded.prekeyPrivFor(it))
        }
    }

    @Test
    fun anX25519RotationKeepsEveryPostQuantumFieldInMemoryAndOnReload() {
        pq = false
        val store = store()
        store.rotatePrekeyIfDue(NOW)
        pq = true
        store.rotatePrekeyIfDue(NOW + 2 * DAY)
        val kemSeed = checkNotNull(store.pqPrekeySeedFor(1))
        store.recordPublishedPqKeys(published(version = NOW, kpkid = 1))

        // The KEM prekey is six days old, so this rotation mints the X25519 prekey alone: the path that used to rebuild
        // Stored from three fields.
        assertTrue(store.rotatePrekeyIfDue(NOW + ROTATE))
        assertEquals(2, store.currentPrekey(NOW + ROTATE).id)
        assertEquals(1, checkNotNull(store.currentPqPrekey(NOW + ROTATE)).id)

        listOf(store, store()).forEach { each ->
            assertArrayEquals(kemSeed, each.pqPrekeySeedFor(1))
            assertSamePublication(published(NOW, 1), checkNotNull(each.lastPublishedPqKeys()))
        }
    }

    @Test
    fun aRestoreRotationMintsBothAndKeepsTheRest() {
        val store = store()
        store.rotatePrekeyIfDue(NOW)
        store.recordPublishedPqKeys(published(version = NOW, kpkid = 1))
        assertFalse(store.pqPublishOwed())

        store.rotatePrekey(NOW + 1)

        assertEquals(2, store.currentPrekey(NOW + 1).id)
        assertEquals(2, checkNotNull(store.currentPqPrekey(NOW + 1)).id)
        assertNotNull("the snapshot's KEM prekey still opens late inits", store.pqPrekeySeedFor(1))
        assertTrue("the restored identity owes a frame for the fresh kpkid", store.pqPublishOwed())
        val reloaded = store()
        assertSamePublication(published(NOW, 1), checkNotNull(reloaded.lastPublishedPqKeys()))
        assertTrue(reloaded.pqPublishOwed())
        assertEquals(NOW + 1, reloaded.nextPqKeysVersion(NOW - 5_000))
        assertEquals(NOW + 9_000, reloaded.nextPqKeysVersion(NOW + 9_000))
    }

    @Test
    fun aPublicationIsRecordedAndItsVersionOnlyClimbs() {
        val store = store()
        assertNull(store.lastPublishedPqKeys())
        assertEquals(NOW, store.nextPqKeysVersion(NOW))
        val kem = checkNotNull(store.currentPqPrekey(NOW))
        assertTrue(store.pqPublishOwed())

        store.recordPublishedPqKeys(published(version = NOW, kpkid = kem.id))

        assertFalse(store.pqPublishOwed())
        assertThrows(IllegalArgumentException::class.java) { store.recordPublishedPqKeys(published(version = NOW, kpkid = kem.id)) }
    }

    /**
     * The one spool wrapper (the pqxdh contract §5, revision 5): persisted in the identity file, so a restart reads the
     * same id back, and dropped by the next publish, so the spool's next round wraps the new frame. Nothing to wrap
     * before a publication.
     */
    @Test
    fun theSpoolWrapperIsPersistedAndANewPublishDropsIt() {
        val store = store()
        val kem = checkNotNull(store.currentPqPrekey(NOW))
        val wrapper = PqSpoolWrapper(signed = ByteArray(9000) { 3 }, sig = ByteArray(64) { 4 }, sentAt = NOW + 5)
        assertThrows(IllegalArgumentException::class.java) { store.recordPqSpoolWrapper(wrapper) }
        store.recordPublishedPqKeys(published(version = NOW, kpkid = kem.id))
        assertNull(store.pqSpoolWrapper())

        store.recordPqSpoolWrapper(wrapper)

        val reread = checkNotNull(store().pqSpoolWrapper())
        assertArrayEquals(wrapper.signed, reread.signed)
        assertArrayEquals(wrapper.sig, reread.sig)
        assertEquals(NOW + 5, reread.sentAt)
        store.recordPublishedPqKeys(published(version = NOW + 10, kpkid = kem.id))
        assertNull("a publish drops the old frame's wrapper", store().pqSpoolWrapper())
    }

    /**
     * The flood-owed flag (the pqxdh contract §4, revision 9) lives in the identity file: every read here is a fresh store
     * over the file, so a restart before the first link-up still floods. Only the recorded version's mark clears it, a
     * newer publish owes again, and a record from before the flag reads as flooded.
     */
    @Test
    fun theFloodOwedFlagIsPersistedClearedOnlyByItsOwnVersionAndOwedAgainByANewerPublish() {
        val kem = checkNotNull(store().currentPqPrekey(NOW))
        store().recordPublishedPqKeys(published(version = NOW, kpkid = kem.id))
        assertTrue("recorded, not yet flooded", store().pqFloodOwed())

        store().markPqKeysFlooded(NOW - 1)
        assertTrue("another version's mark clears nothing", store().pqFloodOwed())

        store().markPqKeysFlooded(NOW)
        assertFalse(store().pqFloodOwed())

        store().recordPublishedPqKeys(published(version = NOW + 10, kpkid = kem.id))
        assertTrue("a newer publish owes its flood", store().pqFloodOwed())
    }

    @Test
    @OptIn(ExperimentalSerializationApi::class)
    fun aPublicationRecordedBeforeTheFlagReadsAsFlooded() {
        val kem = checkNotNull(store().currentPqPrekey(NOW))
        store().recordPublishedPqKeys(published(version = NOW, kpkid = kem.id))
        // Rewrite the file as a build before the flag wrote it: its identity keys and publication record (stripped of
        // the prekeys), with no `floodOwed` key.
        val plain = (secret.read() as Unwrapped.Present).bytes
        val old = cryptoCbor.decodeFromByteArray<BeforeTheFlag>(plain)
        secret.store(cryptoCbor.encodeToByteArray(old))

        val reread = store()
        assertEquals(NOW, reread.lastPublishedPqKeys()?.version)
        assertFalse(reread.pqFloodOwed())
    }

    /** The identity file as a build before the flood flag wrote it (unknown keys are ignored on the way in). */
    @Serializable
    private class BeforeTheFlag(
        val hybridPriv: ByteArray,
        val sigPriv: ByteArray,
        val pqPublished: PublishedBeforeTheFlag? = null,
    )

    @Serializable
    private class PublishedBeforeTheFlag(
        val version: Long,
        val kpkid: Int,
        val sig: ByteArray,
        val signed: ByteArray,
    )

    /** Crypto review N3: a published identity stays on in the store; a restore mints and owes whatever the switch says. */
    @Test
    fun aRestoredPublishedIdentityMintsAndOwesAPublishWithTheSwitchOff() {
        val store = store()
        val kem = checkNotNull(store.currentPqPrekey(NOW))
        store.recordPublishedPqKeys(published(version = NOW, kpkid = kem.id))

        pq = false
        val restored = store()
        assertFalse(restored.pqPublishOwed())
        restored.rotatePrekey(NOW + 1)

        assertEquals(2, checkNotNull(restored.currentPqPrekey(NOW + 1)).id)
        assertTrue(restored.pqPublishOwed())
        assertTrue("and it keeps rotating", restored.rotatePrekeyIfDue(NOW + ROTATE + 1))
        assertEquals(3, checkNotNull(restored.currentPqPrekey(NOW + ROTATE + 1)).id)
    }

    /**
     * Crypto review N2: an X25519 rotation never takes a younger KEM prekey with it, so the five kept KEM privates span at
     * least four full cadences however the two came out of phase.
     */
    @Test
    fun anX25519RotationLeavesAYoungerKemPrekeyAlone() {
        pq = false
        val store = store()
        store.rotatePrekeyIfDue(NOW)
        pq = true
        assertFalse("a late switch-on mints the KEM prekey alone", store.rotatePrekeyIfDue(NOW + 6 * DAY))

        assertTrue(store.rotatePrekeyIfDue(NOW + ROTATE))
        assertEquals(2, store.currentPrekey(NOW + ROTATE).id)
        assertEquals("two days old: not due", 1, checkNotNull(store.currentPqPrekey(NOW + ROTATE)).id)

        assertFalse("its own cadence, the X25519 one not due", store.rotatePrekeyIfDue(NOW + 6 * DAY + ROTATE))
        assertEquals(2, store.currentPrekey(NOW + 6 * DAY + ROTATE).id)
        assertEquals(2, checkNotNull(store.currentPqPrekey(NOW + 6 * DAY + ROTATE)).id)
    }

    @Test
    fun aKemRotationThatCannotBeStoredKeepsBothPrekeysAndGoesAgain() {
        val store = store()
        store.rotatePrekeyIfDue(NOW)
        val wrap = file.readBytes()
        cipher.sealScript += { it + 1 }

        assertFalse(store.rotatePrekeyIfDue(NOW + ROTATE))
        assertEquals(1, store.currentPrekey(NOW + ROTATE).id)
        assertEquals(1, checkNotNull(store.currentPqPrekey(NOW + ROTATE)).id)
        assertArrayEquals(wrap, file.readBytes())

        assertTrue(store.rotatePrekeyIfDue(NOW + ROTATE))
        assertEquals(2, checkNotNull(store().currentPqPrekey(NOW + ROTATE)).id)
    }

    @Test
    fun aFileWithPostQuantumFieldsStillCertifiesItsNodeId() {
        val store = store()
        store.rotatePrekeyIfDue(NOW)
        store.recordPublishedPqKeys(published(version = NOW, kpkid = 1))
        val plain = (secret.read() as Unwrapped.Present).bytes

        assertEquals(NodeId.fromPublicKeyBundle(store.keys().publicBundle.encoded), IdentityKeyStore.nodeIdOf(plain))
    }

    @Test
    fun tinkHandsTheRfc8032SeedAndTheMlDsaKeyIsDerivedFromIt() {
        val store = store()
        val seed = store.ed25519Seed()

        assertEquals(32, seed.size)
        assertArrayEquals(
            "BouncyCastle's RFC 8032 public key of Tink's bytes is the bundle's signing key, so they are the seed",
            store.keys().publicBundle.sigPublicKey(),
            Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded,
        )

        val pub = store.pqIdentityPublicKey()
        assertArrayEquals(PqCrypto.mlDsaPublicKey(PqCrypto.identitySeed(seed)), pub)
        assertArrayEquals("derived, never stored: a reload derives the same key", pub, store().pqIdentityPublicKey())
        val message = "knit/pq/v1/pqkeys".toByteArray()
        assertTrue(PqCrypto.mlDsaVerify(pub, message, store.pqSign(message)))
        assertTrue(PqCrypto.mlDsaVerify(pub, message, store.pqSign(message, deterministicPqSigner)))
    }

    private fun verifies(
        store: IdentityKeyStore,
        bytes: ByteArray,
        sig: ByteArray,
    ): Boolean {
        val verify: PublicKeyVerify = store.keys().publicBundle.verifier()
        return runCatching { verify.verify(sig, bytes) }.isSuccess
    }

    private fun assertSamePublication(
        expected: PublishedPqKeys,
        actual: PublishedPqKeys,
    ) {
        assertEquals(expected.version, actual.version)
        assertEquals(expected.kpkid, actual.kpkid)
        assertArrayEquals(expected.sig, actual.sig)
        assertArrayEquals(expected.signed, actual.signed)
    }

    private companion object {
        const val NOW = 1_800_000_000_000L

        /** Past the seven-day cadence of `SPK_ROTATE_MS`. */
        const val ROTATE = 8 * 24 * 60 * 60_000L

        const val DAY = 24 * 60 * 60_000L
    }
}
