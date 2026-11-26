package app.getknit.knit.mesh.spool

import java.security.MessageDigest

/**
 * §9.6's accounted set, kept across a process restart (C-9.6-4 permits it; ADR 2026-11.p76f). Without it every
 * restart re-pulled, re-delivered and re-flooded onto the radios each DM or pair blob in the 24–48 h band: hundreds a
 * restart on the lab phones, and the re-pulls that once read as a peer's presence.
 *
 * Kept per (spool, scope), as the spec has it, so one spool cannot hide another's blobs. The spool is named by
 * [spoolKey], a hash of its canonical URL without the `?k=` token: the URL itself, and the token, never reach the disk.
 * Only the blob id is kept; its digest contribution is recomputed on load, so a row can never fold a value the spool
 * does not. Ids reach the ledger only through the in-memory set's own writers: a blob that opened, passed `canCarry`
 * and was delivered, or our own direct push. A spool cannot plant one.
 *
 * Two kinds of scope are never written:
 * - a commons. Every one of its blobs is accounted, and a leave deletes the room's posts, so a row that outlived a leave
 *   would make a rejoin read converged with its history gone. Its TTL is hours, and a restart re-pulls it as before.
 * - a frame whose open failed in a way later state may cure (`InboundPipeline.mayOpenLater`): a group frame ahead of
 *   its seed, a DM behind a floored reset. Custody refused it as dead on arrival, so the restart re-pull is the only
 *   second chance it has. It stays accounted in memory, as before.
 *
 * The seam is an interface because `mesh/spool/` is Android-free: the app's is a table in the encrypted database
 * (`data/spoolledger/`), never in a backup.
 */
interface SpoolAccountedLedger {
    /** Every live row: spool key → scope id hex → blob id hex, oldest accounted first. */
    suspend fun load(now: Long): Map<String, Map<String, List<String>>>

    /** Applies [ops] for [spoolKey], in order, in one transaction. */
    suspend fun apply(
        spoolKey: String,
        ops: List<Op>,
    )

    /** Deletes every row past its expiry, whatever the scope table says: a removed relay's, a scope gone while down. */
    suspend fun expire(now: Long)

    /** One change to the ledger, queued by a worker and written after the delivery it records. */
    sealed interface Op {
        /** [blobIdHex] is accounted in [scopeHex] until [expiresAt] (our clock plus the scope's TTL). */
        data class Put(
            val scopeHex: String,
            val blobIdHex: String,
            val accountedAt: Long,
            val expiresAt: Long,
        ) : Op

        /** [blobIdHex] left [scopeHex]'s set: the listing no longer names it, or the bound evicted it. */
        data class Delete(
            val scopeHex: String,
            val blobIdHex: String,
        ) : Op

        /** [scopes] left a table this worker had adopted them in. */
        data class ForgetScopes(
            val scopes: Set<String>,
        ) : Op
    }

    /** Remembers nothing: what every test that does not ask runs against. */
    object None : SpoolAccountedLedger {
        override suspend fun load(now: Long): Map<String, Map<String, List<String>>> = emptyMap()

        override suspend fun apply(
            spoolKey: String,
            ops: List<Op>,
        ) = Unit

        override suspend fun expire(now: Long) = Unit
    }

    companion object {
        private const val KEY_BYTES = 16

        /** The ledger's name for the spool at [url]: a hash of its canonical form, without any `?k=` token. */
        fun spoolKey(url: String): String =
            hex(
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(("knit-spool-accounted:" + SpoolUrl.redact(SpoolUrl.canonical(url))).toByteArray())
                    .copyOf(KEY_BYTES),
            )
    }
}
