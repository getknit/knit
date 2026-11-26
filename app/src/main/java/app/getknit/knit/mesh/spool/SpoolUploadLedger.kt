package app.getknit.knit.mesh.spool

/**
 * The blobs this device uploaded into a DM or pair scope that the scope's **peer** wrote (ADR 2026-11.b9q8), kept
 * across a restart so a blob we pulled back is never read as that peer's presence.
 *
 * The §4.4 frame-set rule lets us push the peer's own frames into our pair scope (its profiles, its DMs to us), so a
 * scope whose peer never connects still fills with blobs that peer wrote, every one of them uploaded by us. Pulling one
 * back — after a restart forgot the accounted set, or after custody swept the frame we pushed from — says nothing
 * about the peer, yet its author is the scope's peer and its `sentAt` may be fresh enough to pass the presence rule. In
 * the 2026-11-25 field trial that kept a contact who had never touched a relay covered by one, and compact DMs to it
 * off the air, for 15 minutes after every restart.
 *
 * Only ids this device sealed itself are written, before the push goes out, so neither a spool nor a peer can write
 * one, and a wrong entry only costs one true presence signal: the safe direction, since the cover it would have set
 * holds DMs off the air. Keyed by scope, not spool: we push to every spool, and an id we pushed anywhere says nothing
 * about the peer wherever it is pulled.
 *
 * The seam is an interface because `mesh/spool/` is Android-free: the app's is a table in the encrypted database
 * (`data/spoolledger/`), not carried in a backup.
 */
interface SpoolUploadLedger {
    /** Every live entry: scope id hex → blob id hex → when the entry may be forgotten. */
    suspend fun load(now: Long): Map<String, Map<String, Long>>

    /** Records [blobIdHex] in [scopeHex] until [expiresAt], keeping at most [keep] entries for the scope. */
    suspend fun record(
        scopeHex: String,
        blobIdHex: String,
        expiresAt: Long,
        keep: Int,
    )

    /** Forgets one entry: a push the spool definitely refused. */
    suspend fun forget(
        scopeHex: String,
        blobIdHex: String,
    )

    /** Forgets every entry past its expiry, whatever the scope table says: safe with the relays off. */
    suspend fun expire(now: Long)

    /** Forgets every entry of [scopes]: scopes that left the table. */
    suspend fun forgetScopes(scopes: Set<String>)

    /** Remembers nothing: what every test that does not ask runs against. */
    object None : SpoolUploadLedger {
        override suspend fun load(now: Long): Map<String, Map<String, Long>> = emptyMap()

        override suspend fun record(
            scopeHex: String,
            blobIdHex: String,
            expiresAt: Long,
            keep: Int,
        ) = Unit

        override suspend fun forget(
            scopeHex: String,
            blobIdHex: String,
        ) = Unit

        override suspend fun expire(now: Long) = Unit

        override suspend fun forgetScopes(scopes: Set<String>) = Unit
    }
}
