package app.getknit.knit.data

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import app.getknit.knit.data.blob.AttachmentHolderDao
import app.getknit.knit.data.blob.AttachmentHolderEntity
import app.getknit.knit.data.blob.BlobDao
import app.getknit.knit.data.blob.BlobEntity
import app.getknit.knit.data.blob.BlobVerdictDao
import app.getknit.knit.data.blob.BlobVerdictEntity
import app.getknit.knit.data.blob.PhotoRefusalDao
import app.getknit.knit.data.blob.PhotoRefusalEntity
import app.getknit.knit.data.blob.SavedFileDao
import app.getknit.knit.data.blob.SavedFileEntity
import app.getknit.knit.data.commons.CommonsDao
import app.getknit.knit.data.commons.CommonsEntity
import app.getknit.knit.data.commons.CommonsMemberEntity
import app.getknit.knit.data.commons.CommonsOutboxEntity
import app.getknit.knit.data.crypto.SqlCipherKey
import app.getknit.knit.data.draft.DraftDao
import app.getknit.knit.data.draft.DraftEntity
import app.getknit.knit.data.forward.ForwardDao
import app.getknit.knit.data.forward.ForwardEntity
import app.getknit.knit.data.group.GroupDao
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMemberClockEntity
import app.getknit.knit.data.meshcore.MeshcoreSetupDao
import app.getknit.knit.data.meshcore.MeshcoreSetupEntity
import app.getknit.knit.data.message.BlockedFrameEntity
import app.getknit.knit.data.message.DeletedDmEntity
import app.getknit.knit.data.message.EditSeenDao
import app.getknit.knit.data.message.EditSeenEntity
import app.getknit.knit.data.message.HeldResealEntity
import app.getknit.knit.data.message.MessageDao
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.MessageFtsEntity
import app.getknit.knit.data.message.PendingEditDao
import app.getknit.knit.data.message.PendingEditEntity
import app.getknit.knit.data.message.ResendPassEntity
import app.getknit.knit.data.message.ResendWaitEntity
import app.getknit.knit.data.message.ResentCopyEntity
import app.getknit.knit.data.peer.MetPeerDao
import app.getknit.knit.data.peer.MetPeerEntity
import app.getknit.knit.data.peer.PeerBadgeEntity
import app.getknit.knit.data.peer.PeerDao
import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.data.peer.PeerLocalPhotoDao
import app.getknit.knit.data.peer.PeerLocalPhotoEntity
import app.getknit.knit.data.peer.PeerNicknameDao
import app.getknit.knit.data.peer.PeerNicknameEntity
import app.getknit.knit.data.peer.PeerPqDao
import app.getknit.knit.data.peer.PeerPqKeysEntity
import app.getknit.knit.data.peer.PeerPqPinEntity
import app.getknit.knit.data.peer.PeerProfileEntity
import app.getknit.knit.data.pin.PinDao
import app.getknit.knit.data.pin.PinEntity
import app.getknit.knit.data.presencekey.LinkOwedResetDao
import app.getknit.knit.data.presencekey.LinkOwedResetEntity
import app.getknit.knit.data.presencekey.OwnPresenceKeyEntity
import app.getknit.knit.data.presencekey.PeerPresenceKeyEntity
import app.getknit.knit.data.presencekey.PresenceKeyDao
import app.getknit.knit.data.ratchet.GroupKeySendEntity
import app.getknit.knit.data.ratchet.GroupRatchetDao
import app.getknit.knit.data.ratchet.GroupRecvChainEntity
import app.getknit.knit.data.ratchet.GroupRootDao
import app.getknit.knit.data.ratchet.GroupRootEntity
import app.getknit.knit.data.ratchet.GroupSendChainEntity
import app.getknit.knit.data.ratchet.GroupSkippedKeyEntity
import app.getknit.knit.data.ratchet.HeldReceiptDao
import app.getknit.knit.data.ratchet.HeldReceiptEntity
import app.getknit.knit.data.ratchet.LoraDirectSeenDao
import app.getknit.knit.data.ratchet.LoraDirectSeenEntity
import app.getknit.knit.data.ratchet.RatchetDao
import app.getknit.knit.data.ratchet.RatchetLocalEpochEntity
import app.getknit.knit.data.ratchet.RatchetRecvEpochEntity
import app.getknit.knit.data.ratchet.RatchetSessionEntity
import app.getknit.knit.data.ratchet.RatchetSkippedKeyEntity
import app.getknit.knit.data.ratchet.SessionSetDroppedEntity
import app.getknit.knit.data.ratchet.SessionSetLocalEpochEntity
import app.getknit.knit.data.ratchet.SessionSetPeerEntity
import app.getknit.knit.data.ratchet.SessionSetRestoredEntity
import app.getknit.knit.data.ratchet.SessionSetSessionEntity
import app.getknit.knit.data.reaction.MeshcoreReactionDao
import app.getknit.knit.data.reaction.ReactionDao
import app.getknit.knit.data.reaction.ReactionEntity
import app.getknit.knit.data.receipt.MessageReceiptDao
import app.getknit.knit.data.receipt.MessageReceiptEntity
import app.getknit.knit.data.receipt.ReadMarkDao
import app.getknit.knit.data.receipt.ReadMarkEntity
import app.getknit.knit.data.scopeanchor.DmScopeAnchorDao
import app.getknit.knit.data.scopeanchor.DmScopeAnchorEntity
import app.getknit.knit.data.scopeconfig.ScopeConfigDao
import app.getknit.knit.data.scopeconfig.ScopeConfigEntity
import app.getknit.knit.data.scopeconfig.SpoolDeclaredEntity
import app.getknit.knit.data.spoolledger.SpoolAccountedDao
import app.getknit.knit.data.spoolledger.SpoolAccountedEntity
import app.getknit.knit.data.spoolledger.SpoolCopyDao
import app.getknit.knit.data.spoolledger.SpoolCopyEntity
import app.getknit.knit.data.spoolledger.SpoolCopyRefundEntity
import app.getknit.knit.data.spoolledger.SpoolRosterKeyDao
import app.getknit.knit.data.spoolledger.SpoolRosterKeyEntity
import app.getknit.knit.data.spoolledger.SpoolUploadDao
import app.getknit.knit.data.spoolledger.SpoolUploadEntity
import app.getknit.knit.data.sticker.StickerDao
import app.getknit.knit.data.sticker.StickerEntity
import app.getknit.knit.data.sticker.StickerPackDao
import app.getknit.knit.data.sticker.StickerPackEntity
import app.getknit.knit.data.sticker.StickerPackItemEntity
import net.zetetic.database.sqlcipher.SQLiteGlobal
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver

/**
 * The `@Database` version, as a top-level constant so the annotation and [KnitDatabase.SCHEMA_VERSION] read
 * one number (an annotation argument cannot name the class's own companion).
 */
internal const val KNIT_DB_SCHEMA_VERSION = 49

@Database(
    entities = [
        MessageEntity::class, PeerEntity::class, ReactionEntity::class, BlobEntity::class,
        GroupEntity::class, BlobVerdictEntity::class, ForwardEntity::class,
        RatchetSessionEntity::class, RatchetLocalEpochEntity::class,
        RatchetRecvEpochEntity::class, RatchetSkippedKeyEntity::class,
        GroupSendChainEntity::class, GroupRecvChainEntity::class,
        GroupSkippedKeyEntity::class, GroupKeySendEntity::class,
        GroupRootEntity::class, MessageReceiptEntity::class, DraftEntity::class,
        MessageFtsEntity::class, CommonsEntity::class, CommonsOutboxEntity::class,
        CommonsMemberEntity::class, MetPeerEntity::class, SavedFileEntity::class,
        PeerProfileEntity::class, GroupMemberClockEntity::class, PeerBadgeEntity::class,
        AttachmentHolderEntity::class, ScopeConfigEntity::class, SpoolDeclaredEntity::class,
        PinEntity::class, LoraDirectSeenEntity::class, PhotoRefusalEntity::class,
        OwnPresenceKeyEntity::class, PeerPresenceKeyEntity::class, LinkOwedResetEntity::class,
        DmScopeAnchorEntity::class, SpoolUploadEntity::class, SpoolAccountedEntity::class, ReadMarkEntity::class,
        MeshcoreSetupEntity::class, StickerEntity::class, PeerPqPinEntity::class, PeerPqKeysEntity::class,
        PendingEditEntity::class, EditSeenEntity::class, StickerPackEntity::class, StickerPackItemEntity::class,
        PeerNicknameEntity::class,
        PeerLocalPhotoEntity::class,
        SessionSetPeerEntity::class, SessionSetSessionEntity::class, SessionSetDroppedEntity::class,
        SessionSetLocalEpochEntity::class,
        SessionSetRestoredEntity::class, DeletedDmEntity::class, ResentCopyEntity::class, ResendWaitEntity::class,
        ResendPassEntity::class, SpoolCopyEntity::class, SpoolCopyRefundEntity::class,
        SpoolRosterKeyEntity::class, BlockedFrameEntity::class, HeldReceiptEntity::class, HeldResealEntity::class,
    ],
    // v1: frozen launch baseline. The pre-1.0 alpha schema churn (the old destructive v2…v22 bumps that
    //     rode the wire/crypto breaks) is collapsed; docs/WIRE_COMPAT.md keeps the historical break record.
    //     From v1 on, every @Database bump ships a tested KnitMigrations entry — a missing one throws at open
    //     time (caught by KnitDatabaseMigrationTest), never a silent wipe of a user's messages/custody/pins.
    // v2: the ratchet schemes, one never-released bump — DM epoch-ratchet state (4 ratchet_* tables),
    //     group sender-key state (4 group_* tables: send/recv chains, skipped keys, the seed outbox),
    //     and the peers prekey columns (docs/FORWARD_SECRECY_RATCHET.md +
    //     docs/GROUP_FORWARD_SECRECY.md); migrated by KnitMigrations.MIGRATION_1_2.
    // v3: the spool plane's group scopes — one `group_roots` table holding the shared group root the group
    //     scope id and seal keys derive from (docs/SPOOL_PROTOCOL.md §3.2); no wire break, local state only,
    //     migrated by KnitMigrations.MIGRATION_2_3.
    // v4: one `messages.receivedVia` column — the DeliveryPlane code of the receipt that flipped the tick, so
    //     the ✓✓ can say the message got there over the Internet; migrated by KnitMigrations.MIGRATION_3_4.
    // v5: two `messages` columns describing a voice-note attachment — `voiceDurationMs` and the Base64
    //     `voicePeaks` waveform. Purely local presentation state derived from the audio by VoiceAudio on both
    //     the sending and receiving side, so voice notes need no wire field at all; null on every existing
    //     row, which is honest (a pre-upgrade voice note simply re-derives them when next played);
    //     migrated by KnitMigrations.MIGRATION_4_5.
    // v6: one `message_receipts` table — who has acked each message (the message-details screen's
    //     "delivered to / waiting on" split for a group send). Local bookkeeping only: the acker was always
    //     on the wire as the receipt's authenticated senderId, the tick's "≥1 recipient" semantic is
    //     unchanged, and no digest folds over it; migrated by KnitMigrations.MIGRATION_5_6.
    // v7: one `messages.arrivedAt` column — OUR clock when an inbound message was first persisted, so the
    //     message-details screen can say when it got here and not only when its author says they sent it.
    //     Local observation, no wire change; null on every message we authored and on every pre-upgrade row
    //     (deliberately un-backfilled); migrated by KnitMigrations.MIGRATION_6_7.
    // v8: two `messages` columns describing an arbitrary-FILE attachment — `attachmentName` and
    //     `attachmentSize` (ADR 2026-09.qq2r). Unlike v5's voice pair these do come off the wire, sealed on
    //     MessageContent, because a filename is the one thing about a file that is not a function of bytes
    //     both ends already hold; null on every existing row, which is correct (every older attachment is an
    //     image or a voice note and describes itself); migrated by KnitMigrations.MIGRATION_7_8.
    // v9: one `peers.openToChat` column — the peer's declared "open to chat" availability as its latest profile
    //     carried it (`ProfileContent.openToChat`, and the sealed `ProfilePayload.openToChat`). Off the wire,
    //     under the presentation LWW watermark; 0 on every existing row, which is correct (nobody has asserted
    //     it, and the wire elides the flag while off); migrated by KnitMigrations.MIGRATION_8_9.
    // v10: the LoRa bridge's attribution columns, plus the index the chat window reads through — one bump,
    //     four parts. Six `messages` columns attribute a **bridged Meshtastic post** — `originNode`,
    //     `originName`, `originChannel`, `originHops`, `originSnrDeci`, `originViaMqtt` (the LongFast
    //     bridge). A denormalized snapshot in the replyTo* mould, and for a stronger reason than that one:
    //     the speaker has no Knit identity and no peer row, so there is nothing on this device to resolve
    //     the name against, now or ever. `peers.loraNode` is the board a peer's latest profile says they
    //     hold (off the wire, `ProfileContent.loraNode`, under the presentation LWW watermark) and
    //     `messages.originPeerId` the contact a heard post resolved to at ingest, frozen on the row so a
    //     board changing hands never re-attributes history. `peers.loraKey` is the Curve25519 key that same
    //     profile advertises for the board and `messages.originSigned` what the post's XEdDSA signature
    //     proved, frozen beside `originPeerId`. Local only (a heard post is never framed), null / 0
    //     (`ORIGIN_UNSIGNED`) on every existing row — no message before this could be a bridged post and no
    //     profile had claimed a board or carried a key. Finally, and moving no rows at all, `messages`
    //     trades its `conversationId` index for composites over (conversationId, sentAt, id) and
    //     (conversationId, kind, senderId): the old index found a thread's rows but left SQLite sorting all
    //     of them, and the first composite orders them too, which is what lets the chat screen read a
    //     bounded newest-first window instead of the whole conversation. Migrated by
    //     KnitMigrations.MIGRATION_9_10.
    // v11: one `drafts` table — the text left unsent in a thread's composer, keyed by conversation id, so
    //     leaving the chat screen no longer throws it away, with `updatedAt` recording our own clock when
    //     the row was last written (the chat list compares it against the thread's newest message to decide
    //     whether the row reads "Draft: …"). Purely local: a draft is never framed, never enters custody,
    //     and no digest folds over it. It sits in this database rather than the settings DataStore because
    //     it is message text the user wrote, and the reason `messages` is encrypted at rest is the same
    //     reason the sentence they were still writing should be; migrated by KnitMigrations.MIGRATION_10_11.
    //
    //     `updatedAt` briefly had a v12 bump of its own, minted while this branch was unreleased and folded
    //     back in before it reached main (`testing.md`: keep the version count down while a branch is
    //     unreleased, because a shipped migration can never be merged away afterwards). The lab devices that
    //     had already taken v12 were walked back down by a temporary Migration(12, 11), removed once the
    //     fleet was on this schema; no released build ever held v12 (2.5.0 shipped v10).
    // v12: one `messages_fts` virtual table — an FTS4 external-content index over `messages.body` (tokenizer
    //     unicode61), the engine behind app-wide message search. It holds no text of its own: each body's
    //     tokens keyed by `messages.rowid`, kept in step by Room's four `room_fts_content_sync_messages_fts_*`
    //     triggers and backfilled once by `'rebuild'` in the migration, so every message a device already
    //     holds is searchable on arrival. Every read of it is bounded and index-served (ADR 2026-09.z58t).
    //     Local only — nothing about it crosses the wire — and it lives in this database rather than anywhere
    //     else for the drafts' reason (v11): an index of message text is message text. Invariant: `messages`
    //     has a TEXT primary key, so `VACUUM` may renumber its rowids; never VACUUM, and if one is ever
    //     needed follow it with `INSERT INTO messages_fts(messages_fts) VALUES('rebuild')`. Migrated by
    //     KnitMigrations.MIGRATION_11_12.
    // v13: the commons — a spool's shared room (docs/SPOOL_PROTOCOL.md §7.4), three tables and no column
    //     elsewhere: `commons` (the joined rooms: the invite secret each scope derives from, bound to the
    //     one relay that runs it), `commons_outbox` (our own posts as the exact signed bytes, because the
    //     seal is deterministic over them and a post is never in mesh custody — a room only some nodes are
    //     in can never fold into a digest every node must compute alike), and `commons_members` (who this
    //     device has seen there — the roster a commons has instead of a pinned one). All three in this
    //     database for the group roots' reason (v3): the secret is the room. Migrated by
    //     KnitMigrations.MIGRATION_12_13.
    // v14: one `met_peers` table — the phones this one has been within radio range of (the lifetime union
    //     of `MeshController.neighbors`, one row per node id with its first and latest sighting), the
    //     "people this phone has met" line of the Your mesh screen. Not a column on `peers`: that table is
    //     written for multi-hop profiles too and evicts oldest-profile-first, so it can neither say "met" nor
    //     keep a met contact counted. Local only — never framed, never in custody, no digest folds over it —
    //     and in this database rather than the DataStore because it is a list of node ids. Empty on arrival;
    //     the count starts at zero for everyone. Migrated by KnitMigrations.MIGRATION_13_14.
    // v15: one `saved_files` table — the document a received file was saved to, keyed by its blob hash, so
    //     the next tap on the bubble opens that copy rather than asking where to save it again (ADR
    //     2026-09.7ad3). Local only, and never in a backup: the URI names this phone's storage and the read
    //     grant behind it belongs to this install. In this database rather than the DataStore because a
    //     document URI usually spells out the file's name. Empty on arrival — a file saved before this asks
    //     once more. Migrated by KnitMigrations.MIGRATION_14_15.
    // v16: one `peer_profiles` table — the newest signed `profile` frame each pinned peer was pinned from,
    //     verbatim, so a carrier can prove the key of anyone whose frames it serves after custody has lost
    //     their profile to the quota or the TTL and a restart has emptied `KeyExchange`'s cache (ADR
    //     2026-09.g64k). Not columns on `peers`: a `ByteArray` breaks that data class's equality and every
    //     peer flow reads `SELECT *`. Rows go with their pin; carried in a backup like `peers`. Empty on
    //     arrival — each fills as that peer's profile next arrives. Migrated by KnitMigrations.MIGRATION_15_16.
    // v17: one `messages.attachmentAnimated` column — the image attachment holds more than one frame, so the
    //     chat list, the message-details screen and a quote say "GIF" rather than "Photo". A picked GIF is
    //     stored as an animated WebP under the MIME a still sticker gets, so the flag is read off the frames by
    //     AnimatedImage on both ends, like v5's voice columns — no wire field. Backfilled only where the MIME
    //     alone says GIF; migrated by KnitMigrations.MIGRATION_16_17.
    // v18: one `groups.photoShownHash` column — the group photo that renders, once its bytes are local and
    //     screened, split from `photoHash`, which now holds the photo this device decided on and advertises
    //     from the moment it hears of it, so a member still pulling a new photo never re-asserts the old one at
    //     the new clock (ADR 2026-09.nxcq, #108). No wire change. Backfilled from `photoHash`, which until now
    //     was stored only once it rendered; migrated by KnitMigrations.MIGRATION_17_18.
    // v19: one `peers.lastSeenAt` column — when this phone last heard a signed frame from the peer (its own
    //     `sentAt`, capped at our clock), stamped in batches on the metrics tick, so a stranger quiet for a week
    //     stops adding an alias to a contact's label (ADR 2026-10.k8ge). Presentation only: never a presence
    //     tier, a route or an eviction key. Seeded from the profile version or the kept proof of key's publish
    //     stamp; migrated by KnitMigrations.MIGRATION_18_19.
    // v20: `messages.attachmentPlainHash` (indexed) and `messages.attachmentSourceHash` — local only: the plaintext
    //     name of a sealed attachment and the picker's bytes for one of ours, so a forward reuses the identity a file
    //     arrived under and a room copy of a picture held sealed is made locally instead of pulled (ADR
    //     2026-10.mptm). No wire change. Null on existing rows; migrated by KnitMigrations.MIGRATION_19_20.
    // v21: `ratchet_recv_epochs` and `ratchet_skipped_keys` gain `rootTag` at the end of their keys — the root a
    //     receive chain or skipped key was derived under, so a reset's restarted epoch numbering never lands a
    //     new-era frame on an old era's chain (#135, ADR 2026-10.gcrd). Local only, no wire change. Both tables are
    //     recreated empty (a tag cannot be computed in SQL, and a guessed one would keep a stale row live);
    //     migrated by KnitMigrations.MIGRATION_20_21.
    // v22: everything after 2.9.0, folded into one bump (KnitMigrations.MIGRATION_21_22). All local, no wire change:
    //   - one `group_member_clocks` table — each founding member's leave and rejoin clocks per group, which until
    //     now were read back off the `sentAt` of the `leave:` / `rejoin:` status lines. The retention sweep may drop
    //     a request thread's lines while the group lives on, and a frame custody re-served after that flipped the
    //     roster on Android alone (IOS-6, ADR 2026-09.v6fu). Carried in a backup like `groups`; filled from the
    //     lines that exist at upgrade.
    //   - `messages.replyCheck` and `messages.replyToFlagged`, indexed `(replyToId, replyCheck)`: whether an inbound
    //     reply's quote was judged against the original it names, and this phone's verdict on the quoted words (ADR
    //     2026-10.gpa3). Unchecked and unflagged on existing rows; the mesh start's `QuoteVerifier.settleBacklog`
    //     judges those whose original is held.
    //   - `messages.attachmentFetchApproved`: the user tapped "Tap to download" on a large attachment only Bluetooth
    //     could fetch, so its fetch may ride Bluetooth (ADR 2026-10.js2p), and an index on `messages.attachmentHash`.
    //     Unapproved on existing rows, which gates none of them: none declared a size over the limit except named
    //     files, and those fetch on as before once the user taps.
    //   - `messages.videoDurationMs` / `videoWidth` / `videoHeight` / `videoPoster` / `videoPosterFlagged`: a short
    //     video's duration, upright size and inline JPEG poster, the sender's labels until the bytes land, and this
    //     phone's verdict on the poster (ADR 2026-10.hmfe).
    //   - one `peer_badges` table — the supporter badges each peer's sealed profile last carried, verbatim, verified
    //     when shown (docs/SUPPORTER_BADGE.md, ADR 2026-10.r99s). A table rather than columns on `peers`, and written
    //     only by the sealed profile path, so a cleartext profile never reverts them. Rows go with their pin and ride
    //     a backup like `peers`. Empty on arrival.
    //   - one `attachment_holders` table — per (attachment hash, holder) proof, learnt over a short-range radio, that
    //     a DM photo's recipient holds its bytes: the recipient's own radio arrival, or the peer's answer to a holder
    //     query. A DM photo so proved never goes up to a spool (docs/SPOOL_PROTOCOL.md C-9.5-8, ADR 2026-10.vy27).
    //     Rows go with their blob and ride a backup like `blobs`. Empty on arrival.
    // v23: `messages.voiceTranscript` — a voice note's words, written out on this phone on the person's tap by the
    //     speech model (ADR 2026-10.am8d). Local only, no wire change; null on existing rows. Migrated by
    //     KnitMigrations.MIGRATION_22_23.
    // v24: two tables for the scope-config ctl (`CTL_SCOPE_CONFIG`, docs/SPOOL_PROTOCOL.md §5, ADR 2026-10.8kfx):
    //     `scope_configs`, each issuer's configs per conversation (keyed by conversation, issuer and version, so the
    //     winner is read across issuers, a version ahead of this phone's clock waits beside the one it will replace, and
    //     a group member's leave drops their rows alone), and `spool_declared`, the nodes that
    //     have sent one. Both empty on arrival and carried in a backup (no ack, so a restored phone could never ask
    //     again). Migrated by KnitMigrations.MIGRATION_23_24.
    // v25: `messages.styles` and `drafts.styles` — a message's and a draft's formatting as style ranges beside the plain
    //     body (ADR 2026-10.p95v), JSON triples; null on existing rows. Migrated by KnitMigrations.MIGRATION_24_25.
    // v26: one `pins` table — the messages pinned to the top of their chat on this phone (#42, ADR 2026-10.2r7e): keyed
    //     by message id, no foreign key to `messages`, a row only while the message is pinned (an unpin deletes it) and
    //     `pinnedAt` as its order. Local only: never framed, never in custody. Carried in a backup like `reactions`.
    //     Empty on arrival; migrated by KnitMigrations.MIGRATION_25_26.
    // v27: seven `messages` columns (ADR 2026-10.t2h6's 2026-10-29 amendment): a translation kept on its row
    //     (`translation`, `translationFrom`, `translationTo`, `translationFlagged`, `translationGuessed`), written only by
    //     `MessageDao.setTranslation`, and the languages its author declared on the frame (`bodyLang`, `authorReads`),
    //     written once on insert. Local only, not in `messages_fts`, carried in a backup with the row. Null or false on
    //     existing rows; migrated by KnitMigrations.MIGRATION_26_27.
    // v28: one `lora_direct_seen` table — the DMs whose row a compact LoRa copy wrote, or that a compact copy could still
    //     bring back, keyed by frame id with the authenticated sender, our arrival clock and whether the signed copy's
    //     ratchet step has run (ADR 2026-10.x9fa). Local only and never in a backup (ratchet state); swept 48 h on.
    //     Empty on arrival; migrated by KnitMigrations.MIGRATION_27_28.
    // v29: `ratchet_sessions.prevRootOwnInitAt` — set while the session's `prevRoot` is our own init, abandoned unconfirmed
    //     on a lost race: that init's own `establishedAt` (rule C, ADR 2026-10.4mjm). Ratchet state, never in a backup;
    //     null on existing rows (no row before this recorded it). Migrated by KnitMigrations.MIGRATION_28_29.
    // v30: `peers.advertisedAvatar` / `peers.advertisedKnown` — the photo a peer's newest profile advertises, beside the
    //     shown `avatarHash`, and whether it is known (ADR 2026-11.4ckq, #258) — indexed, null / false on existing rows
    //     (never backfilled from `avatarHash`, which would hide exactly the faces that stranded; the start-up pass reads
    //     it from each row's held profile frame); and one `photo_refusals` table — a blob refused as a profile photo
    //     over its ceiling, carried in a backup beside `blob_verdicts`. Migrated by KnitMigrations.MIGRATION_29_30.
    // v31: `messages.draftTranslatedFrom` — on our own message whose body the composer translated, the language the draft
    //     was in (ADR 2026-10.t2h6's 2026-11-02 amendment), so the reader's language reads what the person wrote, not
    //     the chat's language. Local only, written once on insert, carried in a backup with the row; null on existing
    //     rows. Migrated by KnitMigrations.MIGRATION_30_31.
    // v32: two presence-key tables (ADR 2026-11.xp6d, #285): `own_presence_keys`, this phone's previous, current and next
    //     key with each one's audience and the advertiser's mark, and `peer_presence_keys`, the keys contacts handed it;
    //     and `link_owed_resets`, a restore's session resets owed over a link to contacts no flooded reset covers.
    //     All local only, never in a backup; empty on arrival. Migrated by KnitMigrations.MIGRATION_31_32.
    // v33: `messages.sealedConfirmed`: on our own DM, whether every copy of it was sealed inside a session already
    //     confirmed with its recipient. Local only, carried in a backup with the row; false on existing rows. Its own
    //     version because lab phones already held v32; fold it into the next release's bump. Migrated by
    //     KnitMigrations.MIGRATION_32_33.
    // v34: `dm_scope_anchors` (ADR 2026-11.dgj2, #324): per DM peer a restore resets, the live DM scope's id and outer
    //     seal keys, so a restored phone's reset reaches a contact the relay is the only path to. Carried in a
    //     backup; empty on arrival, filled from confirmed sessions by `DmScopeAnchors`. Its own version because lab
    //     phones already held v33. Migrated by KnitMigrations.MIGRATION_33_34.
    // v35: read receipts (ADR 2026-11.z6jw): `message_receipts.readAt`, our clock when an acker's read of one of
    //     our messages was applied (null on existing rows: we never observed a read), and one `read_marks` table, the
    //     reader's durable outbox of reads owed to their authors. `read_marks` is local only and never in a backup.
    //     Migrated by KnitMigrations.MIGRATION_34_35.
    // v36: `peers.meshcoreKey` — the MeshCore board a peer's latest sealed profile claims (ADR 2026-11.gsqu, Stage 4),
    //     written only by the sealed profile writer. Carried in a backup with its row; null on existing rows (no profile
    //     before this carried one). Its own version because lab phones run Stage 4 before Stage 5's own bump; both fold
    //     into the next release's. Migrated by KnitMigrations.MIGRATION_35_36.
    // v37: one `meshcore_setup` table — what a MeshCore setup changed on a board, keyed by its address (ADR 2026-11.gsqu's
    //     Stage 5b-2 amendment), with a digest of the board's own key (the board the record is for): the prior
    //     advert name (possibly the user's real name), `manual_add_contacts`, `autoadd_config`, the slot, and whether
    //     an unbind left it a pending cleanup. The row is the consent the session touches a board's contacts under.
    //     This phone's alone: never in a backup. Empty on arrival. Its own version because lab phones run v36; fold
    //     v33–v37 into the next release's single bump. Migrated by KnitMigrations.MIGRATION_36_37.
    // v38: `messages.meshcoreTag` and its index (ADR 2026-11.gsqu's 2026-11-21 amendment): a MeshCore room post's MeshCore
    //     One reaction tag, written with the row. Local only, carried in a backup with the row; null on existing rows.
    //     Its own version because lab phones run v37; fold v33–v38 into the next release's single bump. Migrated by
    //     KnitMigrations.MIGRATION_37_38.
    // v39: `messages.attachmentSticker` and its `(attachmentSticker, sentAt)` index, the image attachment read off its
    //     bytes as a sticker, and one `stickers` table, the stickers saved to the composer's tray, each naming the blob
    //     it was saved from (ADR 2026-11.rk6d). The column is local only and carried in a backup with its row; the table
    //     is carried too, as pins are. False and empty on arrival, not backfilled. Its own version because lab phones
    //     run v38; fold v33–v39 into the next release's single bump. Migrated by KnitMigrations.MIGRATION_38_39.
    // v40: one `spool_uploads` table, the peer-written blobs this phone uploaded into a DM or pair scope, so pulling one
    //     back is never read as that peer's presence (ADR 2026-11.b9q8). Local only, never in a backup; empty on
    //     arrival. Its own version because lab phones run v39; fold v33–v40 into the next release's single bump. Migrated
    //     by KnitMigrations.MIGRATION_39_40.
    // v41: one `spool_accounted` table, the spool's §9.6 accounted set for DM and pair scopes kept across a restart, so a
    //     restart stops re-pulling and re-delivering the 24–48 h band (ADR 2026-11.p76f). Local only, never in a backup;
    //     empty on arrival. Its own version because lab phones run v40; fold v33–v41 into the next release's single bump.
    //     Migrated by KnitMigrations.MIGRATION_40_41.
    // v42: post-quantum DM roots and identities (ADR 2026-11.d97g, the pqxdh contract §4, §6, §8 and §9), the change's one
    //     bump. Two tables beside `peers`, never columns on it (its `SELECT *` feeds every directory emission and its
    //     upsert is a full replace): `peer_pq_pins`, each peer's pinned ML-DSA key hash and our clock at the first pin
    //     (the downgrade lock), with its own cap and never swept with `peers`; and `peer_pq_keys`, each peer's newest
    //     verified `pqkeys` frame, its KEM prekey and raw version, bounded to the keep set plus a byte-capped pool. Both
    //     carried in a backup with the peer data (contract §8). `peers.pqv`, the pinned profile's `pqkeys` version. And
    //     `ratchet_sessions` gains `rootIsPq`, `prevRootIsPq`, `initKpkid`, `initKct` and `lastUnreadableResetAt`, backfilled
    //     from `lastResetSentAt` (every reset before this was a real one, §9; iOS does the same in its v33). Empty or
    //     false on arrival otherwise. Migrated by KnitMigrations.MIGRATION_41_42.
    // v43: message edits (ADR 2026-12.awwd). `messages` gains the edit it shows (`editSeq`, `editSentAt`, `editedAt`,
    //     `editId`, and `editAcked` on our own rows) with an `editId` index for the receipt that names it; two new
    //     tables: `pending_edits`, an edit that landed before its original, and `edit_seen`, every edit frame opened, by
    //     id and author, for 48 h. Both transient, never in a backup. Zero, null and empty on arrival. Migrated by
    //     KnitMigrations.MIGRATION_42_43.
    // v44: two tables, `sticker_packs` and `sticker_pack_items`, the sticker packs other apps handed Knit through the
    //     import (`docs/STICKER_PACKS.md`, ADR 2026-12.xhy9), each sticker's bytes in its row and never in `blobs`.
    //     Local only and carried in a backup; empty on arrival. Migrated by KnitMigrations.MIGRATION_43_44.
    // v45: photo albums (ADR 2026-12.tpnz). `messages` gains `albumId`, `albumIndex` and `albumCount`, the album a picture
    //     was sent in as its `al` tag named it. Carried in a backup; null on arrival. Migrated by
    //     KnitMigrations.MIGRATION_44_45.
    // v46: one `peer_nicknames` table, the name the user calls a peer on this phone (ADR 2026-12.ak69). Beside `peers`,
    //     never a column on it (its rows are evicted and fully replaced by every profile). Local only, never on the wire;
    //     carried in a backup. Empty on arrival. Migrated by KnitMigrations.MIGRATION_45_46.
    // v47: one `peer_local_photos` table, the photo the user gives a peer on this phone (ADR 2026-12.zffz), its bytes in
    //     its row and never in `blobs` (whatever `blobs` holds is served to any asker). Local only, never on the wire;
    //     carried in a backup. Empty on arrival. Migrated by KnitMigrations.MIGRATION_46_47.
    // v48: the DM session set (ADR 2026-12.p57z, the session-set contract §2, §4, §7 and §10). Four tables, all
    //     ratchet state and never in a backup: `ratchet_set_peers` (one row per peer in the set, the rest of the core's
    //     `PeerSessions`: the standing, the owed declaration, the stamps, the heuristic's and the lock's records),
    //     `ratchet_set_sessions` (one row per held session, keyed by (peer, session id), the core's `Session` beside the
    //     session's own root, init, DH base and send chain), `ratchet_set_dropped` (the dropped list, in the order its
    //     entries joined) and `ratchet_set_local_epochs` (our epoch keypairs keyed by (peer, session id, epoch), with
    //     the mint order and the supersession stamp §2's retention reads). `ratchet_recv_epochs` and
    //     `ratchet_skipped_keys` are rebuilt with `ekFingerprint` in their keys (§4, revisions 4 and 34), the empty-blob
    //     "any key" sentinel on every existing row. Empty on arrival: a peer enters the set at runtime (§10), never in
    //     the migration. Also `messages.frameSentAt`, the latest copy's frame stamp (the session-set contract §6,
    //     revision 81), every existing row's taken from its `sentAt`; and `deleted_dms`, the DMs the user deleted, by
    //     (sender, id) (revision 80), carried in a backup with the messages and empty on arrival; and `resent_copies`,
    //     this phone's live re-sent DM copies toward set peers by an unkeyed tag (revisions 86 and 87), `resend_waits`,
    //     the hold's waits (revision 91), and `resend_passes`, its pending second passes (revision 95), all device-local
    //     and empty on arrival; and `spool_copies` / `spool_copy_refunds`, the spool plane's copy count per relay and
    //     its refund floor (§11, revisions 112 to 120), and `spool_roster_key`, the roster tier's tie key (revision
    //     119), device-local and empty on arrival; and `blocked_frames`, by (sender, id):
    //     what a block hides stays hidden (revision 180), carried in a backup and empty on arrival; and
    //     `held_receipts`, the DM ✓✓ this phone holds toward their authors (revision 177), device state left out of a
    //     backup and empty on arrival. Migrated by KnitMigrations.MIGRATION_47_48.
    // v49: one `held_reseals` table, our newest re-seal of each unacked DM kept byte for byte and sent again over a link
    //     to its recipient until the ✓✓ (#434, ADR 2026-10.dmgw's 2026-12-29 amendment). Device-local, never in a backup,
    //     never on the wire. Empty on arrival. Migrated by KnitMigrations.MIGRATION_48_49.
    version = KNIT_DB_SCHEMA_VERSION,
    // Export the schema JSON to app/schemas/ (location set by the androidx.room Gradle plugin's
    // room { schemaDirectory(...) } in app/build.gradle.kts). Keeps the schema diffable in review and feeds
    // the migration test's MigrationTestHelper. Room also errors at compile time if an entity changes without
    // a version bump.
    exportSchema = true,
)
abstract class KnitDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao

    abstract fun peerDao(): PeerDao

    abstract fun peerNicknameDao(): PeerNicknameDao

    abstract fun peerLocalPhotoDao(): PeerLocalPhotoDao

    abstract fun reactionDao(): ReactionDao

    abstract fun meshcoreReactionDao(): MeshcoreReactionDao

    abstract fun blobDao(): BlobDao

    abstract fun groupDao(): GroupDao

    abstract fun blobVerdictDao(): BlobVerdictDao

    abstract fun photoRefusalDao(): PhotoRefusalDao

    abstract fun forwardDao(): ForwardDao

    abstract fun ratchetDao(): RatchetDao

    abstract fun groupRatchetDao(): GroupRatchetDao

    abstract fun groupRootDao(): GroupRootDao

    abstract fun messageReceiptDao(): MessageReceiptDao

    abstract fun draftDao(): DraftDao

    abstract fun commonsDao(): CommonsDao

    abstract fun metPeerDao(): MetPeerDao

    abstract fun savedFileDao(): SavedFileDao

    abstract fun attachmentHolderDao(): AttachmentHolderDao

    abstract fun scopeConfigDao(): ScopeConfigDao

    abstract fun pinDao(): PinDao

    abstract fun loraDirectSeenDao(): LoraDirectSeenDao

    abstract fun heldReceiptDao(): HeldReceiptDao

    abstract fun presenceKeyDao(): PresenceKeyDao

    abstract fun linkOwedResetDao(): LinkOwedResetDao

    abstract fun dmScopeAnchorDao(): DmScopeAnchorDao

    abstract fun spoolUploadDao(): SpoolUploadDao

    abstract fun spoolAccountedDao(): SpoolAccountedDao

    abstract fun spoolCopyDao(): SpoolCopyDao

    abstract fun spoolRosterKeyDao(): SpoolRosterKeyDao

    abstract fun readMarkDao(): ReadMarkDao

    abstract fun meshcoreSetupDao(): MeshcoreSetupDao

    abstract fun stickerDao(): StickerDao

    abstract fun peerPqDao(): PeerPqDao

    abstract fun pendingEditDao(): PendingEditDao

    abstract fun editSeenDao(): EditSeenDao

    abstract fun stickerPackDao(): StickerPackDao

    companion object {
        /** The schema version the annotation above declares, for code that must compare against it. */
        const val SCHEMA_VERSION = KNIT_DB_SCHEMA_VERSION

        /** The live database's file name (`context.getDatabasePath(DB_NAME)`). */
        const val DB_NAME = "knit.db"

        /** SQLCipher's WAL pool ceiling: one writer and three readers, the framework SQLite's default. */
        private const val WAL_CONNECTION_POOL_SIZE = 4

        /**
         * Builds the encrypted database. [passphrase] is [app.getknit.knit.data.crypto.DatabaseKey]'s; the
         * driver is keyed with its raw-key form ([SqlCipherKey.raw], a copy the driver holds for the life of
         * the database), and a file still on the old passphrase key is moved onto it first
         * ([SqlCipherKey.upgrade]) — the caller keeps owning [passphrase]. The native `libsqlcipher.so` must be
         * loaded explicitly before the driver is constructed.
         *
         * [name] is the live [DB_NAME] for the app's one database; the backup export passes an absolute
         * path (which `getDatabasePath` hands back as is) to build the scratch copy it fills through the
         * same schema, identity hash and FTS triggers Room would create for the real one.
         */
        @Suppress("SpreadOperator") // vararg Room migrations API; a one-time DB-init copy
        fun build(
            context: Context,
            passphrase: ByteArray,
            name: String = DB_NAME,
        ): KnitDatabase {
            System.loadLibrary("sqlcipher")
            // SQLCipher's WAL pool defaults to ten connections, opened lazily while the pool holds its lock;
            // the framework's own default is four. A process-wide static, so set before the first open.
            SQLiteGlobal.setWALConnectionPoolSize(WAL_CONNECTION_POOL_SIZE)
            SqlCipherKey.upgrade(context.getDatabasePath(name), passphrase)
            return Room
                .databaseBuilder(context, KnitDatabase::class.java, name)
                // SQLCipher rides in as a SQLiteDriver, not the old SupportOpenHelperFactory: Room 3 deletes
                // `openHelperFactory` outright, and `setDriver` is the one seam left for a custom engine
                // (net.zetetic:sqlcipher-android 4.18.0 added SQLCipherDriver for exactly this). The hook and
                // error-handler args stay null, matching what SupportOpenHelperFactory(passphrase) passed.
                // It reports hasConnectionPool() = true, so Room opens ONE connection through it and lets
                // SQLCipher pool underneath — the invariant SessionTransactor's lock ordering rests on.
                .setDriver(SQLCipherDriver(SqlCipherKey.raw(passphrase), null, null))
                // Production migration posture: v1 is the frozen launch baseline, with NO destructive fallback.
                // Every schema change from here ships a tested KnitMigrations entry; a version bump with no
                // matching migration makes Room throw at open time (caught by KnitDatabaseMigrationTest) — a loud
                // failure in CI, never a silent wipe of a user's messages/custody/pins in production.
                .addMigrations(*KnitMigrations.ALL)
                .build()
        }
    }
}
