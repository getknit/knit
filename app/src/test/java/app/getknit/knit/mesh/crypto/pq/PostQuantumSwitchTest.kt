package app.getknit.knit.mesh.crypto.pq

import app.getknit.knit.mesh.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PostQuantumSwitch] (ADR 2026-11.d97g, the pqxdh contract §2): on by default or override, never off once committed. */
class PostQuantumSwitchTest {
    @Test
    fun theBuildDefaultAndTheOverrideDecideUntilAnythingIsPublishedOrPinned() {
        val off = PostQuantumSwitch(buildDefault = false)
        assertFalse(off.isOn())
        off.override = true
        assertTrue(off.isOn())
        val on = PostQuantumSwitch(buildDefault = true)
        assertTrue(on.isOn())
        on.override = false
        assertFalse(on.isOn())
        on.override = null
        assertTrue(on.isOn())
    }

    @Test
    fun aBuildThatWithholdsTheBitOrTheRatchetBitsHasPostQuantumOff() {
        assertFalse(PostQuantumSwitch(buildDefault = true, withheldCapabilities = Protocol.CAP_PQ).isOn())
        assertFalse(PostQuantumSwitch(buildDefault = true, withheldCapabilities = Protocol.CAP_RATCHET).isOn())
        assertFalse(PostQuantumSwitch(buildDefault = true, withheldCapabilities = Protocol.CAP_CRYPTO_V3).isOn())
        assertTrue(PostQuantumSwitch(buildDefault = true, withheldCapabilities = Protocol.CAP_BLIND_ADVERT).isOn())
    }

    @Test
    fun itCannotBeTurnedOffOnceThisIdentityPublishedOrPinnedAndSaysSoOnce() {
        var published = false
        val logged = mutableListOf<String>()
        val switch = PostQuantumSwitch(buildDefault = true, published = { published }, log = { logged += it })
        published = true
        switch.override = false
        assertTrue("published: stays on", switch.isOn())
        assertFalse("the switch alone asks for off", switch.wanted())
        assertTrue(switch.isOn())
        assertEquals("one line, not one per read", 1, logged.size)

        val pinned = PostQuantumSwitch(buildDefault = false)
        assertFalse(pinned.isOn())
        pinned.notePinned()
        assertTrue("pinned a peer: stays on", pinned.isOn())
    }
}
