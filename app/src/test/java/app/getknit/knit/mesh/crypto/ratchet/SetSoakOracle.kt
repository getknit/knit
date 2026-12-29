package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.mesh.SeenSet

/**
 * Property 5's delivery judgement for one DM that never opened at its recipient, as the session-set contract has it since
 * revision 172 (knit-pair `00fccde`; revisions 16 and 20 before it), apart from the soak ([SetSoakRun]) so its acceptance
 * cases run alone ([SetSoakOracleTest]).
 *
 * Only the DM's copies that would have opened count, for every cause: re-seals sealed under a session the recipient held
 * (revision 16). The caller passes those alone. Of them:
 * - one that reached the recipient's open was delivered;
 * - a second pass dropped as seen was delivered: nothing comes after it;
 * - a run's re-seal dropped as seen was delivered too, unless its own batch's second pass, itself one that would have
 *   opened, was sealed at least the seen window ([SEEN_WINDOW_MS]) after it: then the drop isn't the delivery, since the
 *   pass exists for exactly that drop. An early or missing pass leaves the re-seal delivered, whatever became of the pass;
 * - one lost on the way was not.
 *
 * Not delivered, the DM is the scheduler's failure and excused, counted apart by cause: [Delivery.LOST_ON_THE_WAY] when
 * none reached the router, [Delivery.SEEN_BEFORE_ITS_SECOND_PASS] when one was dropped as seen ahead of its pass.
 */
internal object SetSoakOracle {
    /** The routers' seen window: a second pass sealed this long after its re-seal meets no router that saw the re-seal. */
    const val SEEN_WINDOW_MS = SeenSet.DEFAULT_TTL_MS

    enum class PassKind {
        /** A run's re-seal, a held re-send's retry, or any other re-send. */
        RESEAL,

        /** A run's second pass (`ResetReseal.SECOND_PASS_MS` after it). */
        SECOND_PASS,
    }

    enum class Fate { OFFERED, ABSORBED, LOST }

    /** One would-open re-seal: its pass, the run it belongs to (null for none), when it was sealed, and what became of it. */
    class ResealFate(
        val pass: PassKind,
        val run: Int?,
        val sealedAt: Long,
        val fate: Fate,
    )

    enum class Delivery { DELIVERED, LOST_ON_THE_WAY, SEEN_BEFORE_ITS_SECOND_PASS, NO_RESEAL }

    /** Property 1's reading of a refused copy whose recipient held its session from the seal on (revision 5). */
    enum class PastEpoch {
        /** Not past its epoch: an ordinary property 1 failure. */
        NOT_PAST,

        /** Past an epoch the recipient lost in a wipe: property 5's, not property 1's. */
        LOST_IN_A_WIPE,

        /** Past an epoch the recipient's retention (§2's cap or age) took with no wipe: a property 1 failure of its own. */
        BY_RETENTION,
    }

    /**
     * Property 1 for a refused copy: [epochGone] when the engine answered EPOCH_GONE, [heldBeforeWipe] when the recipient
     * held the copy's session before its last wipe (so any epoch of it the copy names may have gone with that wipe). Only
     * a wipe's loss moves to property 5 (revision 5); retention's stays property 1's.
     */
    fun pastEpoch(
        epochGone: Boolean,
        heldBeforeWipe: Boolean,
    ): PastEpoch =
        when {
            !epochGone -> PastEpoch.NOT_PAST
            heldBeforeWipe -> PastEpoch.LOST_IN_A_WIPE
            else -> PastEpoch.BY_RETENTION
        }

    /** The judgement for a DM's would-open re-seals [reseals]. */
    fun judge(reseals: List<ResealFate>): Delivery {
        if (reseals.isEmpty()) return Delivery.NO_RESEAL
        val passes = reseals.filter { it.pass == PassKind.SECOND_PASS }
        val passFollowed = { r: ResealFate ->
            r.pass == PassKind.RESEAL && r.run != null && passes.any { it.run == r.run && it.sealedAt - r.sealedAt >= SEEN_WINDOW_MS }
        }
        val delivered = reseals.any { it.fate == Fate.OFFERED || (it.fate == Fate.ABSORBED && !passFollowed(it)) }
        return when {
            delivered -> Delivery.DELIVERED
            reseals.any { it.fate == Fate.ABSORBED } -> Delivery.SEEN_BEFORE_ITS_SECOND_PASS
            else -> Delivery.LOST_ON_THE_WAY
        }
    }
}
