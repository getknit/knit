package app.getknit.knit.data

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * The registry of tested schema migrations applied in [KnitDatabase.build].
 *
 * **v1 is the frozen launch baseline.** There is no destructive fallback: from v1 onward every `@Database`
 * version bump MUST add a [Migration] here — a missing one makes Room throw at open time (caught by
 * `KnitDatabaseMigrationTest`) instead of silently wiping user data. So this is the single place production
 * migrations live: keep it in lockstep with `@Database(version = …)` and the checked-in
 * `app/schemas/**/<version>.json`, using the driver-based `migrate(SQLiteConnection)` override (matching
 * the `KnitDatabaseMigrationTest` harness), and fill in a migration-test case per bump.
 */
object KnitMigrations {
    /**
     * v2 — the ratchet schemes (docs/FORWARD_SECRECY_RATCHET.md + docs/GROUP_FORWARD_SECRECY.md, one
     * never-released bump): four `ratchet_*` DM-session tables, four `group_*` sender-key tables
     * (send/recv chains, skipped keys, the seed outbox), and the peer's published-prekey columns.
     * Additive only; the SQL must stay byte-equivalent to what Room generates for
     * `app/schemas/**/2.json` (validated by `runMigrationsAndValidate`).
     */
    val MIGRATION_1_2 =
        object : Migration(1, 2) {
            @Suppress("LongMethod") // a flat list of CREATE TABLE/INDEX statements; splitting would obscure the schema
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ratchet_sessions` (" +
                        "`peerId` TEXT NOT NULL, `confirmed` INTEGER NOT NULL, `weAreInitiator` INTEGER NOT NULL, " +
                        "`root` BLOB NOT NULL, `prevRoot` BLOB, `prevRootWeAreInitiator` INTEGER NOT NULL, " +
                        "`prevRootExpiresAt` INTEGER NOT NULL, `establishedAt` INTEGER NOT NULL, `initEphPub` BLOB, " +
                        "`initPkid` INTEGER NOT NULL, `peerInitEphPub` BLOB, `peerBasePub` BLOB, " +
                        "`peerBaseEpoch` INTEGER NOT NULL, `sendEpoch` INTEGER NOT NULL, `sendEpochPub` BLOB, " +
                        "`sendChainKey` BLOB, `sendCount` INTEGER NOT NULL, `sendEpochStartedAt` INTEGER NOT NULL, " +
                        "`sendEpochBaseEpoch` INTEGER NOT NULL, `sendEpochExport` BLOB, `highestPeAcked` INTEGER NOT NULL, " +
                        "`lastResetSentAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`peerId`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ratchet_local_epochs` (" +
                        "`peerId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, `priv` BLOB NOT NULL, `pub` BLOB NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`peerId`, `epoch`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ratchet_local_epochs_createdAt` ON `ratchet_local_epochs` (`createdAt`)",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ratchet_recv_epochs` (" +
                        "`peerId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, `chainKey` BLOB NOT NULL, `next` INTEGER NOT NULL, " +
                        "`lastUsedAt` INTEGER NOT NULL, PRIMARY KEY(`peerId`, `epoch`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ratchet_recv_epochs_lastUsedAt` ON `ratchet_recv_epochs` (`lastUsedAt`)",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ratchet_skipped_keys` (" +
                        "`peerId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, `idx` INTEGER NOT NULL, `msgKey` BLOB NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`peerId`, `epoch`, `idx`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ratchet_skipped_keys_createdAt` ON `ratchet_skipped_keys` (`createdAt`)",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `group_send_chains` (" +
                        "`groupId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, `seed` BLOB NOT NULL, " +
                        "`chainKey` BLOB NOT NULL, `count` INTEGER NOT NULL, `mintedAt` INTEGER NOT NULL, " +
                        "`export` BLOB NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`groupId`, `epoch`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_group_send_chains_mintedAt` ON `group_send_chains` (`mintedAt`)",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `group_recv_chains` (" +
                        "`groupId` TEXT NOT NULL, `senderId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, " +
                        "`mintedAt` INTEGER NOT NULL, `chainKey` BLOB NOT NULL, `next` INTEGER NOT NULL, " +
                        "`lastUsedAt` INTEGER NOT NULL, PRIMARY KEY(`groupId`, `senderId`, `epoch`, `mintedAt`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_group_recv_chains_lastUsedAt` ON `group_recv_chains` (`lastUsedAt`)",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `group_skipped_keys` (" +
                        "`groupId` TEXT NOT NULL, `senderId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, " +
                        "`mintedAt` INTEGER NOT NULL, `idx` INTEGER NOT NULL, `msgKey` BLOB NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`groupId`, `senderId`, `epoch`, `mintedAt`, `idx`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_group_skipped_keys_createdAt` ON `group_skipped_keys` (`createdAt`)",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `group_key_sends` (" +
                        "`groupId` TEXT NOT NULL, `memberId` TEXT NOT NULL, `sentEpoch` INTEGER NOT NULL, " +
                        "`sentAt` INTEGER NOT NULL, `ackedEpoch` INTEGER NOT NULL, `ackedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`groupId`, `memberId`))",
                )
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `prekeyId` INTEGER")
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `prekeyPub` TEXT")
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `prekeySig` TEXT")
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `prekeyProfileAt` INTEGER")
            }
        }

    /**
     * v3 — the spool plane's group scopes (docs/SPOOL_PROTOCOL.md §3.2): one `group_roots` table holding
     * the shared group root the group scope id and seal keys derive from, the retiring lineage's drain
     * window, and the two idempotent stamps (mint grace, re-mint due). Purely local state — the wire
     * change that accompanies it (`GroupKeyPayload.gr`) is additive and breaks nothing. Additive only;
     * the SQL must stay byte-equivalent to what Room generates for `app/schemas/**/3.json`.
     */
    val MIGRATION_2_3 =
        object : Migration(2, 3) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `group_roots` (" +
                        "`groupId` TEXT NOT NULL, `root` BLOB, `version` INTEGER NOT NULL, `minter` TEXT NOT NULL, " +
                        "`prevRoot` BLOB, `prevVersion` INTEGER NOT NULL, `prevExpiresAt` INTEGER NOT NULL, " +
                        "`firstEligibleAt` INTEGER NOT NULL, `remintDueAt` INTEGER NOT NULL, PRIMARY KEY(`groupId`))",
                )
            }
        }

    /**
     * v4 — the delivery tick's plane: one `messages.receivedVia` column holding the `DeliveryPlane` code the
     * receipt that flipped `received` arrived on (the globe beside the ✓✓ marks the Internet plane). Purely
     * local presentation state — no wire change, and an upgraded device's already-acked messages default to
     * 0 = `DeliveryPlane.Unknown`, which is honest: the plane wasn't recorded when they were acked, and the
     * UI shows nothing for it. Additive only; the SQL must stay byte-equivalent to what Room generates for
     * `app/schemas/**/4.json`.
     */
    val MIGRATION_3_4 =
        object : Migration(3, 4) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `receivedVia` INTEGER NOT NULL DEFAULT 0")
            }
        }

    /**
     * v5 — voice notes: two `messages` columns describing a voice-note attachment, `voiceDurationMs` and the
     * Base64 `voicePeaks` waveform. Purely local presentation state — both are derived from the audio bytes
     * themselves by [app.getknit.knit.data.VoiceAudio], on the sender at ingest and on the recipient once the
     * blob lands, so nothing about a voice note travels on the wire that an image didn't already. Existing
     * rows get null, which is correct rather than merely tolerable: a message that predates this column has
     * no voice attachment, and the derivation re-runs for any that somehow does. Additive only; the SQL must
     * stay byte-equivalent to what Room generates for `app/schemas/**/5.json`.
     */
    val MIGRATION_4_5 =
        object : Migration(4, 5) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `voiceDurationMs` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `voicePeaks` TEXT DEFAULT NULL")
            }
        }

    /**
     * v6 — per-recipient delivery: one `message_receipts` table recording which node's receipt flipped
     * a message's tick, so the message-details screen can name the members a group send has reached and
     * the ones it hasn't. Purely local bookkeeping — the acker was always on the wire as the receipt's
     * authenticated `senderId`, the tick's "≥1 recipient received it" semantic is unchanged, and no
     * content digest folds over this table. Existing messages get no rows, which is what the UI's
     * "already ✓✓ but no rows = predates the feature, show no roster" fallback expects: we never observed
     * who acked them and must not invent it. Additive only; the SQL must stay byte-equivalent to what Room
     * generates for `app/schemas/**/6.json`.
     */
    val MIGRATION_5_6 =
        object : Migration(5, 6) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `message_receipts` (" +
                        "`messageId` TEXT NOT NULL, `ackerNodeId` TEXT NOT NULL, `notedAt` INTEGER NOT NULL, " +
                        "`via` INTEGER NOT NULL, PRIMARY KEY(`messageId`, `ackerNodeId`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_receipts_messageId` ON `message_receipts` (`messageId`)",
                )
            }
        }

    /**
     * v7 — local arrival time: one `messages.arrivedAt` column holding **our** clock at the moment an inbound
     * message was first persisted, so the message-details screen can answer "when did this get here" and not
     * only "when does its author say they sent it". The gap between it and the frame-global `sentAt` is the
     * store-and-forward latency, which nothing else records. Purely local observation — no wire field, no ctl
     * value, no capability bit, and no content digest folds over it, so a node that never learns the value
     * simply shows nothing. Existing rows get null and are deliberately **not** backfilled, the same argument
     * MIGRATION_5_6 makes for un-acked receipts: we never observed when those messages landed, and inventing
     * a plausible number is worse than saying nothing. Null is also the honest value for every message we
     * authored — only the inbound path stamps it. Additive only; the SQL must stay byte-equivalent to what
     * Room generates for `app/schemas/**/7.json`.
     */
    val MIGRATION_6_7 =
        object : Migration(6, 7) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `arrivedAt` INTEGER DEFAULT NULL")
            }
        }

    /**
     * v8 — arbitrary-file attachments (ADR 2026-09.qq2r): `messages.attachmentName` and
     * `messages.attachmentSize`, the two facts a file bubble needs that an image bubble reads off the pixels.
     * Both are null for every existing row, which is the right answer — every attachment that predates this
     * version is an image or a voice note, and both describe themselves. Unlike the voice columns
     * MIGRATION_4_5 added, these two do arrive off the wire (sealed on `MessageContent`), so a row written by
     * an older build simply has nothing to put in them. Additive only; the SQL must stay byte-equivalent to
     * what Room generates for `app/schemas/**/8.json`.
     */
    val MIGRATION_7_8 =
        object : Migration(7, 8) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentName` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentSize` INTEGER DEFAULT NULL")
            }
        }

    /**
     * v9 — the "open to chat" profile flag: one `peers.openToChat` column, the peer's declared availability as
     * its latest profile carried it. `NOT NULL DEFAULT 0` because a flag nobody has asserted is off, which is
     * also what the wire says (the field is elided while false), so every existing row reads correctly without
     * a backfill. Additive only; the SQL must stay byte-equivalent to what Room generates for
     * `app/schemas/**/9.json`.
     */
    val MIGRATION_8_9 =
        object : Migration(8, 9) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `openToChat` INTEGER NOT NULL DEFAULT 0")
            }
        }

    /**
     * v10 — the LoRa bridge's attribution columns and the index the chat window reads through, in one bump.
     * Six `messages` columns name who said a bridged Meshtastic post on the foreign mesh and how it reached
     * this pocket's board. `peers.loraNode` and `messages.originPeerId` hold the board a peer's latest
     * profile claims and the contact a heard post resolved to at ingest — frozen on the row, so a board
     * changing hands never re-attributes history. `peers.loraKey` and `messages.originSigned` hold the
     * Curve25519 key that claim advertises and what the post's XEdDSA signature proved when it landed. And
     * `messages` trades its `conversationId` index for two composites led by that same column.
     *
     * Null (and `0` for the flags) is the one honest value on every existing row: no message written before
     * this version can be a bridged post, no profile before it claimed a board or carried a key, and no post
     * had been matched or checked — so there is nothing to backfill and no ambiguity about what a null means.
     * The re-index moves no rows. `(conversationId, sentAt, id)` orders a thread in place, so the chat
     * screen's newest-first window needs no sort and stops at its LIMIT; `(conversationId, kind, senderId)`
     * covers the sender queries that screen now runs *live* for @-mention candidates, which unindexed would
     * walk a whole thread on every write. Dropping the single-column index costs nothing: it is a strict
     * prefix of both, so every `conversationId`-only lookup is still served.
     *
     * Additive but for that index swap; the SQL must stay byte-equivalent to what Room generates for
     * `app/schemas/**/10.json`.
     */
    val MIGRATION_9_10 =
        object : Migration(9, 10) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `originNode` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `originName` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `originChannel` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `originHops` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `originSnrDeci` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `originViaMqtt` INTEGER NOT NULL DEFAULT 0")

                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `loraNode` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `originPeerId` TEXT DEFAULT NULL")

                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `loraKey` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `originSigned` INTEGER NOT NULL DEFAULT 0")

                connection.execSQL("DROP INDEX IF EXISTS `index_messages_conversationId`")
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_messages_conversationId_sentAt_id` " +
                        "ON `messages` (`conversationId`, `sentAt`, `id`)",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_messages_conversationId_kind_senderId` " +
                        "ON `messages` (`conversationId`, `kind`, `senderId`)",
                )
            }
        }

    /**
     * v10 → v11: one `drafts` table, holding the text left unsent in each thread's composer so that leaving
     * the chat screen keeps it. Keyed by the same conversation id the messages are, one row per thread, and
     * no row where nothing was left behind — so an upgrade creates an empty table and every existing thread
     * is correct on arrival, with nothing to backfill.
     *
     * Nothing else moves: no message, peer or custody row is touched, and no other table gains a column.
     * The SQL must stay byte-equivalent to what Room generates for `app/schemas/**/11.json`.
     */
    val MIGRATION_10_11 =
        object : Migration(10, 11) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `drafts` " +
                        "(`conversationId` TEXT NOT NULL, `text` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`conversationId`))",
                )
            }
        }

    /**
     * v11 → v12: one `messages_fts` virtual table — the FTS4 external-content index over `messages.body`
     * that app-wide search reads (`MessageDao.searchBodies`). Three parts, in this order. The virtual table
     * itself, which stores no text: an external-content FTS table keeps only tokens, keyed by the content
     * table's rowid. The four content-sync triggers Room generates for it, verbatim, so that every later
     * INSERT, UPDATE and DELETE on `messages` keeps the index in step — Room drops any
     * `room_fts_content_sync_*` trigger before a migration and re-creates its own after, so in production
     * these are idempotent, but under the migration-test harness (whose open delegate does neither) they
     * are what makes the migrated file behave like a fresh one. Then the `'rebuild'` command, which reads
     * every existing row of `messages` into the index so the messages a device already holds are
     * searchable on arrival; it is proportional to the text held and runs inside Room's migration
     * transaction, so a crash mid-way leaves the file at v11 and the upgrade runs again.
     *
     * No row of `messages` or any other table moves. The SQL must stay byte-equivalent to what Room
     * generates for `app/schemas/**/12.json` (`createSql` and `contentSyncTriggers`).
     */
    val MIGRATION_11_12 =
        object : Migration(11, 12) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `messages_fts` USING FTS4(`body` TEXT NOT NULL, " +
                        "tokenize=unicode61, content=`messages`)",
                )
                connection.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_messages_fts_BEFORE_UPDATE BEFORE UPDATE ON " +
                        "`messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END",
                )
                connection.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_messages_fts_BEFORE_DELETE BEFORE DELETE ON " +
                        "`messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END",
                )
                connection.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_messages_fts_AFTER_UPDATE AFTER UPDATE ON " +
                        "`messages` BEGIN INSERT INTO `messages_fts`(`docid`, `body`) VALUES (NEW.`rowid`, NEW.`body`); END",
                )
                connection.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_messages_fts_AFTER_INSERT AFTER INSERT ON " +
                        "`messages` BEGIN INSERT INTO `messages_fts`(`docid`, `body`) VALUES (NEW.`rowid`, NEW.`body`); END",
                )
                connection.execSQL("INSERT INTO `messages_fts`(`messages_fts`) VALUES('rebuild')")
            }
        }

    /**
     * v12 → v13: the commons' three tables — `commons`, `commons_outbox` (indexed by conversation, since
     * the heal loop reads one room's posts at a time and a leave purges one room's), `commons_members` —
     * all empty on arrival: a room exists only once the user pastes an invite, so there is nothing to
     * backfill and every existing thread is untouched. No column moves anywhere else. The SQL must stay
     * byte-equivalent to what Room generates for `app/schemas/**/13.json`.
     */
    val MIGRATION_12_13 =
        object : Migration(12, 13) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `commons` " +
                        "(`conversationId` TEXT NOT NULL, `spoolUrl` TEXT NOT NULL, `secret` BLOB NOT NULL, " +
                        "`name` TEXT, `joinedAt` INTEGER NOT NULL, PRIMARY KEY(`conversationId`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `commons_outbox` " +
                        "(`frameId` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `sig` BLOB NOT NULL, " +
                        "`signed` BLOB NOT NULL, `sentAt` INTEGER NOT NULL, PRIMARY KEY(`frameId`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_commons_outbox_conversationId` ON `commons_outbox` (`conversationId`)",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `commons_members` " +
                        "(`conversationId` TEXT NOT NULL, `nodeId` TEXT NOT NULL, `seenAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`conversationId`, `nodeId`))",
                )
            }
        }

    /**
     * v13 → v14: the `met_peers` table (the phones this one has been in radio range of — see
     * `MetPeerEntity`) and its `lastMetAt` index, empty on arrival: "met" is a live radio signal, so there
     * is nothing in the older tables to backfill it from (`peers` holds multi-hop profiles too). No column
     * moves anywhere else. The SQL must stay byte-equivalent to what Room generates for
     * `app/schemas/**/14.json`.
     */
    val MIGRATION_13_14 =
        object : Migration(13, 14) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `met_peers` " +
                        "(`nodeId` TEXT NOT NULL, `firstMetAt` INTEGER NOT NULL, `lastMetAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`nodeId`))",
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_met_peers_lastMetAt` ON `met_peers` (`lastMetAt`)")
            }
        }

    /**
     * v14 → v15: the `saved_files` table (ADR 2026-09.7ad3), empty — a file saved before this build is asked
     * for once more, which is the honest answer since no grant to its copy was ever kept.
     */
    val MIGRATION_14_15 =
        object : Migration(14, 15) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `saved_files` " +
                        "(`hash` TEXT NOT NULL, `uri` TEXT NOT NULL, `savedAt` INTEGER NOT NULL, PRIMARY KEY(`hash`))",
                )
            }
        }

    /**
     * v15 → v16: the `peer_profiles` table (ADR 2026-09.g64k), empty — a peer's proof of key is kept from the next
     * profile of theirs this phone pins.
     */
    val MIGRATION_15_16 =
        object : Migration(15, 16) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `peer_profiles` " +
                        "(`nodeId` TEXT NOT NULL, `signed` BLOB NOT NULL, `sig` BLOB NOT NULL, `sentAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`nodeId`))",
                )
            }
        }

    /**
     * v16 → v17: one `messages.attachmentAnimated` flag — the attachment holds more than one frame, so the
     * previews say "GIF" rather than "Photo". Local only, derived from the bytes on both ends (`AnimatedImage`),
     * like MIGRATION_4_5's voice columns. The backfill is what SQL can see without the bytes: an attachment
     * still carried as `image/gif` is one a GIF sender never re-encoded. A GIF this app stored as animated
     * WebP before the column existed keeps reading "Photo" — its bytes sit sealed in `blobs` under keys no
     * migration should be decrypting on the open path. Additive only; the SQL must stay byte-equivalent to
     * what Room generates for `app/schemas/**/17.json`.
     */
    val MIGRATION_16_17 =
        object : Migration(16, 17) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentAnimated` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("UPDATE `messages` SET `attachmentAnimated` = 1 WHERE `attachmentMime` = 'image/gif'")
            }
        }

    /**
     * v17 → v18: one `groups.photoShownHash` column — the group photo that renders, split from `photoHash`, which
     * now holds the photo this device decided on and advertises from the moment it hears of it (ADR
     * 2026-09.nxcq, #108). Backfilled from `photoHash`: until now a hash was stored only once its bytes were
     * local and screened, so every existing photo is one that renders. Additive only; the SQL must stay
     * byte-equivalent to what Room generates for `app/schemas/**/18.json`.
     */
    val MIGRATION_17_18 =
        object : Migration(17, 18) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `groups` ADD COLUMN `photoShownHash` TEXT")
                connection.execSQL("UPDATE `groups` SET `photoShownHash` = `photoHash`")
            }
        }

    /**
     * v18 → v19: one `peers.lastSeenAt` column — when this phone last heard from the peer, so a stranger quiet for
     * a week stops adding an alias to a contact's label (ADR 2026-10.k8ge). Seeded from the newest stamp the row
     * already implies: its profile version, or the publish stamp of the signed profile kept as its proof of key
     * (`peer_profiles.sentAt`, refreshed every 12 h while the peer is live), whichever is later. A seed that runs
     * early only makes a stranger yield sooner, and a stranger that yields is still labelled apart; a contact
     * never reads this column. Additive only; the SQL must stay byte-equivalent to what Room generates for
     * `app/schemas/**/19.json`.
     */
    val MIGRATION_18_19 =
        object : Migration(18, 19) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `lastSeenAt` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL(
                    "UPDATE `peers` SET `lastSeenAt` = MAX(`updatedAt`, " +
                        "COALESCE((SELECT `sentAt` FROM `peer_profiles` WHERE `peer_profiles`.`nodeId` = `peers`.`nodeId`), 0))",
                )
            }
        }

    /**
     * v19 → v20: `messages.attachmentPlainHash` (indexed) and `messages.attachmentSourceHash` — the plaintext name
     * of a sealed attachment and the picker's own bytes for one of ours, so a forward reuses the identity a file
     * arrived under and a room copy of a picture held sealed is made locally (ADR 2026-10.mptm). Null on every
     * existing row: filling the plaintext name means decrypting the blob, which no migration should do on the open
     * path, so an older attachment learns it when it is next saved. Additive only; the SQL must stay
     * byte-equivalent to what Room generates for `app/schemas/**/20.json`.
     */
    val MIGRATION_19_20 =
        object : Migration(19, 20) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentPlainHash` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentSourceHash` TEXT DEFAULT NULL")
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_messages_attachmentPlainHash` ON `messages` (`attachmentPlainHash`)",
                )
            }
        }

    /**
     * v20 → v21: `ratchet_recv_epochs` and `ratchet_skipped_keys` gain `rootTag`, last in their keys — the root a
     * receive chain or skipped key was derived under, so an old era's chain drained under a kept `prevRoot` never
     * decides a new-era frame that reuses its epoch number after a reset (#135, ADR 2026-10.gcrd).
     *
     * The first table rebuild in this file, and it keeps no rows. A tag is an HKDF of the session root, which SQL
     * cannot compute, and an existing row's root is not knowable anyway: a chain opened under `prevRoot` or a race
     * loser's root is stored like one of the active root's, and those are exactly the stale rows #135 is about —
     * stamping them with the active root's tag would keep them live for up to two days. Both tables are transient
     * by design (never in a backup, swept 48 h after last use). Sessions and our epoch privs stay, so every frame
     * still opens by deriving its epoch afresh; what goes is the memory of indices already consumed, so a re-served
     * frame with no message row (a receipt, say) opens once more — what every replacement's purge has always done.
     * The SQL must stay byte-equivalent to what Room generates for `app/schemas/**/21.json`.
     */
    val MIGRATION_20_21 =
        object : Migration(20, 21) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("DROP TABLE IF EXISTS `ratchet_recv_epochs`")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ratchet_recv_epochs` (`peerId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, " +
                        "`rootTag` INTEGER NOT NULL, `chainKey` BLOB NOT NULL, `next` INTEGER NOT NULL, " +
                        "`lastUsedAt` INTEGER NOT NULL, PRIMARY KEY(`peerId`, `epoch`, `rootTag`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ratchet_recv_epochs_lastUsedAt` ON `ratchet_recv_epochs` (`lastUsedAt`)",
                )
                connection.execSQL("DROP TABLE IF EXISTS `ratchet_skipped_keys`")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ratchet_skipped_keys` (`peerId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, " +
                        "`idx` INTEGER NOT NULL, `rootTag` INTEGER NOT NULL, `msgKey` BLOB NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`peerId`, `epoch`, `idx`, `rootTag`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ratchet_skipped_keys_createdAt` ON `ratchet_skipped_keys` (`createdAt`)",
                )
            }
        }

    /**
     * v21 → v22: everything the schema gained after 2.9.0, in one bump (a shipped migration can never be merged
     * away, so the unreleased churn is folded before it ships). All local, no wire change:
     *
     * - one `group_member_clocks` table — each founding member's leave and rejoin clocks per group, moved off the
     *   `sentAt` of the `leave:<group>:<member>` and `rejoin:<group>:<member>` status lines, which the retention sweep
     *   may drop while the group lives on (IOS-6, ADR 2026-09.v6fu). Filled from the lines a device holds at upgrade,
     *   for groups it still holds; the member is read off the line's id, the id the clocks were always keyed by. A
     *   line already swept is a clock already lost, and stays 0 — the reading it had.
     * - `messages.replyCheck` and `messages.replyToFlagged`, indexed `(replyToId, replyCheck)` — whether an inbound
     *   reply's quote was judged against the original it names, and this phone's verdict on the quoted words (ADR
     *   2026-10.gpa3). No backfill: a verified quote is rebuilt from its original with localized labels SQL cannot
     *   produce, so every existing reply starts unchecked and `QuoteVerifier.settleBacklog` judges those whose
     *   original is held on the next mesh start.
     * - `messages.attachmentFetchApproved` — the user's "Tap to download" on a large attachment only Bluetooth could
     *   fetch (ADR 2026-10.js2p), unapproved on every existing row — and an index on `messages.attachmentHash` for
     *   the delivery's per-hash read of every row naming an attachment.
     * - a short video's duration, upright size, inline poster and the poster's verdict on the message row (ADR
     *   2026-10.hmfe), null (and unflagged) on every existing row: nothing before this build sent a video.
     * - one `peer_badges` table — the supporter badges each peer's sealed profile last carried, verified when shown
     *   (docs/SUPPORTER_BADGE.md, ADR 2026-10.r99s). Empty: each fills as that peer's next sealed profile lands.
     * - one `attachment_holders` table — per (attachment hash, holder) proof, learnt over a short-range radio, that a
     *   DM photo's recipient holds its bytes, so the photo never goes up to a spool (docs/SPOOL_PROTOCOL.md C-9.5-8,
     *   ADR 2026-10.vy27). Empty: a photo already in custody proves itself on its next round, or uploads as before.
     *
     * The SQL must stay byte-equivalent to what Room generates for `app/schemas/**/22.json`.
     */
    val MIGRATION_21_22 =
        object : Migration(21, 22) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `group_member_clocks` (`groupId` TEXT NOT NULL, `memberId` TEXT NOT NULL, " +
                        "`leftAt` INTEGER NOT NULL, `rejoinedAt` INTEGER NOT NULL, PRIMARY KEY(`groupId`, `memberId`))",
                )
                connection.execSQL(
                    "INSERT INTO `group_member_clocks` (`groupId`, `memberId`, `leftAt`, `rejoinedAt`) " +
                        "SELECT groupId, memberId, MAX(leftAt), MAX(rejoinedAt) FROM (" +
                        "SELECT g.groupId AS groupId, substr(m.id, length('leave:' || g.groupId || ':') + 1) AS memberId, " +
                        "m.sentAt AS leftAt, 0 AS rejoinedAt FROM messages m JOIN groups g ON m.conversationId = g.groupId " +
                        "WHERE substr(m.id, 1, length('leave:' || g.groupId || ':')) = 'leave:' || g.groupId || ':' " +
                        "UNION ALL " +
                        "SELECT g.groupId, substr(m.id, length('rejoin:' || g.groupId || ':') + 1), 0, m.sentAt " +
                        "FROM messages m JOIN groups g ON m.conversationId = g.groupId " +
                        "WHERE substr(m.id, 1, length('rejoin:' || g.groupId || ':')) = 'rejoin:' || g.groupId || ':'" +
                        ") WHERE memberId != '' GROUP BY groupId, memberId",
                )
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `replyCheck` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `replyToFlagged` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_messages_replyToId_replyCheck` ON `messages` (`replyToId`, `replyCheck`)",
                )
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentFetchApproved` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_attachmentHash` ON `messages` (`attachmentHash`)")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `videoDurationMs` INTEGER")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `videoWidth` INTEGER")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `videoHeight` INTEGER")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `videoPoster` TEXT")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `videoPosterFlagged` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `peer_badges` " +
                        "(`nodeId` TEXT NOT NULL, `position` INTEGER NOT NULL, `wrapper` BLOB NOT NULL, `r` BLOB NOT NULL, " +
                        "PRIMARY KEY(`nodeId`, `position`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `attachment_holders` " +
                        "(`hash` TEXT NOT NULL, `holderId` TEXT NOT NULL, `plane` INTEGER NOT NULL, `provedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`hash`, `holderId`))",
                )
            }
        }

    /**
     * v23 — `messages.voiceTranscript`: a voice note's words, written out on this phone when the person taps
     * Transcribe (ADR 2026-10.am8d). Local only, derived from the held bytes like `voicePeaks`; null on every existing
     * row. The SQL must stay byte-equivalent to what Room generates for `app/schemas/**/23.json`.
     */
    val MIGRATION_22_23 =
        object : Migration(22, 23) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `voiceTranscript` TEXT DEFAULT NULL")
            }
        }

    /**
     * v24 — two empty tables for the scope-config ctl (`CTL_SCOPE_CONFIG`, docs/SPOOL_PROTOCOL.md §5, ADR
     * 2026-10.8kfx): `scope_configs`, each issuer's configs per conversation by version (its newest readable one and
     * those still waiting for this phone's clock), and `spool_declared`, the nodes that
     * have sent one. Nothing before this build received a config, so there is nothing to fill. The SQL must stay
     * byte-equivalent to what Room generates for `app/schemas/**/24.json`.
     */
    val MIGRATION_23_24 =
        object : Migration(23, 24) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `scope_configs` (`conversationId` TEXT NOT NULL, `issuer` TEXT NOT NULL, " +
                        "`groupId` TEXT, `spools` TEXT NOT NULL, `maxFrames` INTEGER NOT NULL, `ttlMs` INTEGER NOT NULL, " +
                        "`maxBlob` INTEGER NOT NULL, `version` INTEGER NOT NULL, `receivedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`conversationId`, `issuer`, `version`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `spool_declared` (`nodeId` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`nodeId`))",
                )
            }
        }

    /**
     * v25 — `messages.styles` and `drafts.styles`: a message's and a draft's formatting as style ranges beside the
     * plain body (ADR 2026-10.p95v), `StyleStore`'s JSON triples. Null on every existing row, which is an unformatted
     * message. The SQL must stay byte-equivalent to what Room generates for `app/schemas/**/25.json`.
     */
    val MIGRATION_24_25 =
        object : Migration(24, 25) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `styles` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `drafts` ADD COLUMN `styles` TEXT DEFAULT NULL")
            }
        }

    /**
     * v26 — one empty `pins` table: the messages pinned to the top of their chat on this phone (#42, ADR 2026-10.2r7e),
     * keyed by message id with no foreign key, a row only while its message is pinned. Nothing before this build pinned
     * anything, so there is nothing to fill. The SQL must stay byte-equivalent to what Room generates for
     * `app/schemas/**/26.json`.
     */
    val MIGRATION_25_26 =
        object : Migration(25, 26) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pins` (`messageId` TEXT NOT NULL, `pinnedAt` INTEGER NOT NULL, PRIMARY KEY(`messageId`))",
                )
            }
        }

    /**
     * v27 — a message's translation kept on its row, and the languages its author declared on the frame (ADR
     * 2026-10.t2h6's 2026-10-29 amendment): seven columns on `messages`, null or false on every existing row, since
     * nothing was translated or declared before. The SQL must stay byte-equivalent to what Room generates for
     * `app/schemas/**/27.json`.
     */
    val MIGRATION_26_27 =
        object : Migration(26, 27) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `translation` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `translationFrom` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `translationTo` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `translationFlagged` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `translationGuessed` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `bodyLang` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `authorReads` TEXT DEFAULT NULL")
            }
        }

    /**
     * v28 — one empty `lora_direct_seen` table (ADR 2026-10.x9fa): the DMs a compact LoRa copy delivered, so the signed
     * copy still runs its ratchet step without rewriting the row, and a deleted one stays deleted. No build before this
     * took a compact copy, so there is nothing to fill. The SQL must stay byte-equivalent to what Room generates for
     * `app/schemas/**/28.json`.
     */
    val MIGRATION_27_28 =
        object : Migration(27, 28) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `lora_direct_seen` (`frameId` TEXT NOT NULL, `peerId` TEXT NOT NULL, " +
                        "`arrivedAt` INTEGER NOT NULL, `ratchetDone` INTEGER NOT NULL, PRIMARY KEY(`frameId`))",
                )
            }
        }

    /**
     * v29 — `ratchet_sessions.prevRootOwnInitAt`: while a session's `prevRoot` is our own init, abandoned unconfirmed on a
     * lost race, that init's own `establishedAt` (rule C, ADR 2026-10.4mjm). Null on every existing row: no build before
     * this recorded it, so a session that lost its race before the upgrade never reclaims — as before. The SQL must stay
     * byte-equivalent to what Room generates for `app/schemas/**/29.json`.
     */
    val MIGRATION_28_29 =
        object : Migration(28, 29) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `ratchet_sessions` ADD COLUMN `prevRootOwnInitAt` INTEGER DEFAULT NULL")
            }
        }

    /**
     * v29 → v30 (ADR 2026-11.4ckq, #258): the photo a peer advertises beside the one it shows, and whether it is known,
     * indexed for the landing blob's lookup; and the photos refused over their ceiling. Existing rows read unknown — a
     * backfill from `avatarHash` would mark every stranded face as settled — and the start-up pass fills each from the
     * row's held profile frame (`InboundPipeline.backfillAdvertisedAvatars`). The table starts empty.
     */
    val MIGRATION_29_30 =
        object : Migration(29, 30) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `advertisedAvatar` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `advertisedKnown` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_peers_advertisedAvatar` ON `peers` (`advertisedAvatar`)")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `photo_refusals` (`hash` TEXT NOT NULL, `holder` TEXT NOT NULL, `size` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`hash`, `holder`))",
                )
            }
        }

    /**
     * v30 → v31 (ADR 2026-10.t2h6's 2026-11-02 amendment): the language a sent message's draft was in when the composer
     * translated it. Null on existing rows: no build before this recorded it, so those are read by their body, as before.
     */
    val MIGRATION_30_31 =
        object : Migration(30, 31) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `draftTranslatedFrom` TEXT DEFAULT NULL")
            }
        }

    /**
     * v31 → v32 (ADR 2026-11.xp6d, #285): two empty presence-key tables, `own_presence_keys` and `peer_presence_keys`, and
     * `link_owed_resets`. No build before this held a presence key, so there is nothing to fill. All are local only, never
     * in a backup. The
     * SQL must stay byte-equivalent to what Room generates for `app/schemas/**/32.json`.
     */
    val MIGRATION_31_32 =
        object : Migration(31, 32) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `own_presence_keys` (`generation` INTEGER NOT NULL, `key` BLOB NOT NULL, " +
                        "`mintedAt` INTEGER NOT NULL, `activatedAt` INTEGER, `audience` TEXT NOT NULL, `markSlot` INTEGER, " +
                        "`markRestart` INTEGER, PRIMARY KEY(`generation`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `peer_presence_keys` (`nodeId` TEXT NOT NULL, `generation` INTEGER NOT NULL, " +
                        "`key` BLOB NOT NULL, `receivedAt` INTEGER NOT NULL, `rootTag` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`nodeId`, `generation`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `link_owed_resets` (`nodeId` TEXT NOT NULL, `wire` BLOB, `rootTag` INTEGER, " +
                        "`owedSince` INTEGER NOT NULL, PRIMARY KEY(`nodeId`))",
                )
            }
        }

    /**
     * v32 → v33 (#301): `messages.sealedConfirmed`, whether every copy of one of our own DMs was sealed inside a session
     * already confirmed with its recipient. False on every existing row, since no build before this recorded it, which
     * leaves those DMs as they were. Local only, carried in a backup with its row. Its own version rather than folded
     * into v32, because lab phones already hold v32: fold it into the next release's single bump. The SQL must stay
     * byte-equivalent to what Room generates for `app/schemas/**/33.json`.
     */
    val MIGRATION_32_33 =
        object : Migration(32, 33) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `sealedConfirmed` INTEGER NOT NULL DEFAULT 0")
            }
        }

    /**
     * v33 → v34: `dm_scope_anchors` (ADR 2026-11.dgj2, #324), per DM peer a restore resets, the live DM scope's id and
     * outer seal keys. Empty on arrival: `DmScopeAnchors` fills it from confirmed sessions on the next mesh start.
     */
    val MIGRATION_33_34 =
        object : Migration(33, 34) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `dm_scope_anchors` (`peerId` TEXT NOT NULL, `scopeId` BLOB NOT NULL, " +
                        "`sealKey` BLOB NOT NULL, `nonceKey` BLOB NOT NULL, `armedUntil` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`peerId`))",
                )
            }
        }

    /**
     * v34 → v35: read receipts (ADR 2026-11.z6jw). `message_receipts.readAt`, null on every existing row (no read
     * was ever observed, and inventing one is the thing ADR 036 forbids), and the reader's `read_marks` outbox, empty on
     * arrival. The SQL must stay byte-equivalent to what Room generates for `app/schemas/**/35.json`.
     */
    val MIGRATION_34_35 =
        object : Migration(34, 35) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `message_receipts` ADD COLUMN `readAt` INTEGER")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `read_marks` (`messageId` TEXT NOT NULL, `authorId` TEXT NOT NULL, " +
                        "`conversationId` TEXT NOT NULL, `readAt` INTEGER NOT NULL, `toldAt` INTEGER, `toldRoot` INTEGER, " +
                        "PRIMARY KEY(`messageId`))",
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_read_marks_authorId` ON `read_marks` (`authorId`)")
            }
        }

    /**
     * v35 → v36 (ADR 2026-11.gsqu, Stage 4): `peers.meshcoreKey`, the MeshCore board a peer's latest sealed profile claims.
     * Null on every existing row: no profile before this carried one, and the next sealed profile from a peer that claims
     * one fills it. Carried in a backup with its row. Its own version rather than folded into Stage 5's, because a lab phone
     * that ran this step would refuse to open a v36 whose identity hash changed (the 83cb47ce6 precedent): both steps fold
     * into the next release's single bump, as v22–v27 did on 2026-10-18. The SQL must stay byte-equivalent to what Room
     * generates for `app/schemas/**/36.json`.
     */
    val MIGRATION_35_36 =
        object : Migration(35, 36) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `meshcoreKey` TEXT DEFAULT NULL")
            }
        }

    /**
     * v36 → v37 (ADR 2026-11.gsqu's Stage 5b-2 amendment): the empty `meshcore_setup` table, a MeshCore setup's record per
     * board address. No build before this persisted one (5a-2 held it in memory), so there is nothing to fill. Its own
     * version, as v33 to v36 were: fold them all into the next release's single bump. The SQL must stay byte-equivalent
     * to what Room generates for `app/schemas/**/37.json`.
     */
    val MIGRATION_36_37 =
        object : Migration(36, 37) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `meshcore_setup` (`address` TEXT NOT NULL, `boardDigest` TEXT NOT NULL, " +
                        "`slot` INTEGER NOT NULL, " +
                        "`slotWritten` INTEGER NOT NULL, `priorName` BLOB, `priorManualAdd` INTEGER, `priorAutoadd` INTEGER, " +
                        "`pendingCleanup` INTEGER NOT NULL, PRIMARY KEY(`address`))",
                )
            }
        }

    /**
     * v37 → v38 (ADR 2026-11.gsqu's 2026-11-21 amendment): `messages.meshcoreTag`, a MeshCore room post's MeshCore One
     * reaction tag, and its index. Null on every existing row: the stamp a heard post's tag needs was never kept, so a
     * reaction to an older post finds nothing and is dropped. Its own version, as v33 to v37 were: fold them all into the
     * next release's single bump. The SQL must stay byte-equivalent to what Room generates for `app/schemas/**/38.json`.
     */
    val MIGRATION_37_38 =
        object : Migration(37, 38) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `meshcoreTag` TEXT DEFAULT NULL")
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_meshcoreTag` ON `messages` (`meshcoreTag`)")
            }
        }

    /**
     * v38 → v39 (ADR 2026-11.rk6d): `messages.attachmentSticker` and its `(attachmentSticker, sentAt)` index — the image
     * attachment has a sticker's shape, read off its bytes — and one empty `stickers` table, the stickers saved to the
     * composer's tray. Both local only. False on every existing row and not backfilled: the flag is read off the bytes,
     * which SQL cannot, so a sticker received before this build keeps looking like a photo. Its own version, as v33 to
     * v38 were: fold them all into the next release's single bump. The SQL must stay byte-equivalent to what Room
     * generates for `app/schemas/**/39.json`.
     */
    val MIGRATION_38_39 =
        object : Migration(38, 39) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentSticker` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_messages_attachmentSticker_sentAt` ON `messages` (`attachmentSticker`, `sentAt`)",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `stickers` (`plainHash` TEXT NOT NULL, `blobHash` TEXT NOT NULL, `blobKey` TEXT, " +
                        "`mime` TEXT NOT NULL, `animated` INTEGER NOT NULL, `savedAt` INTEGER NOT NULL, PRIMARY KEY(`plainHash`))",
                )
            }
        }

    val MIGRATION_39_40 =
        object : Migration(39, 40) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `spool_uploads` (`scopeHex` TEXT NOT NULL, `blobIdHex` TEXT NOT NULL, " +
                        "`expiresAt` INTEGER NOT NULL, PRIMARY KEY(`scopeHex`, `blobIdHex`))",
                )
            }
        }

    val MIGRATION_40_41 =
        object : Migration(40, 41) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `spool_accounted` (`spoolKey` TEXT NOT NULL, `scopeHex` TEXT NOT NULL, " +
                        "`blobIdHex` TEXT NOT NULL, `accountedAt` INTEGER NOT NULL, `expiresAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`spoolKey`, `scopeHex`, `blobIdHex`))",
                )
            }
        }

    /**
     * v41 → v42 (ADR 2026-11.d97g): the post-quantum pins and frames, the pinned profile's `pqv`, and the session row's
     * post-quantum fields for the engine. Every existing session's `lastUnreadableResetAt` takes its `lastResetSentAt`:
     * before this every reset was a real one, so a 6 h undecryptable floor already running carries over (contract §9,
     * revision 3). The SQL must stay byte-equivalent to what Room generates for `app/schemas/**/42.json`.
     */
    val MIGRATION_41_42 =
        object : Migration(41, 42) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `peer_pq_pins` (`nodeId` TEXT NOT NULL, `idkHash` BLOB NOT NULL, " +
                        "`pinnedAt` INTEGER NOT NULL, `versionFloor` INTEGER NOT NULL, PRIMARY KEY(`nodeId`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `peer_pq_keys` (`nodeId` TEXT NOT NULL, `version` INTEGER NOT NULL, " +
                        "`kemId` INTEGER NOT NULL, `kemPub` BLOB NOT NULL, `signed` BLOB NOT NULL, `sig` BLOB NOT NULL, " +
                        "`storedAt` INTEGER NOT NULL, PRIMARY KEY(`nodeId`))",
                )
                connection.execSQL("ALTER TABLE `peers` ADD COLUMN `pqv` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `ratchet_sessions` ADD COLUMN `rootIsPq` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `ratchet_sessions` ADD COLUMN `prevRootIsPq` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `ratchet_sessions` ADD COLUMN `initKpkid` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `ratchet_sessions` ADD COLUMN `initKct` BLOB DEFAULT NULL")
                connection.execSQL("ALTER TABLE `ratchet_sessions` ADD COLUMN `lastUnreadableResetAt` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("UPDATE `ratchet_sessions` SET `lastUnreadableResetAt` = `lastResetSentAt`")
            }
        }

    /**
     * v42 → v43 (ADR 2026-12.awwd): message edits. `messages` gains the edit a row shows and its `editId` index; two
     * new tables hold an edit that landed before its original (`pending_edits`) and every edit frame opened, by id and
     * author (`edit_seen`). Zero, null and empty on arrival: nothing before this build was ever edited. The SQL must
     * stay byte-equivalent to what Room generates for `app/schemas/**/43.json`.
     */
    val MIGRATION_42_43 =
        object : Migration(42, 43) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `editSeq` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `editSentAt` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `editedAt` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `editId` TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `editAcked` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `editSent` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_editId` ON `messages` (`editId`)")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_edits` (`messageId` TEXT NOT NULL, `senderId` TEXT NOT NULL, " +
                        "`conversationId` TEXT NOT NULL, `editId` TEXT NOT NULL, `editSeq` INTEGER NOT NULL, " +
                        "`editSentAt` INTEGER NOT NULL, `editedAt` INTEGER NOT NULL, `body` TEXT NOT NULL, `styles` TEXT, " +
                        "`mentions` TEXT NOT NULL, `bodyLang` TEXT, `authorReads` TEXT, `moderation` INTEGER NOT NULL, " +
                        "`accepted` INTEGER NOT NULL, `receivedAt` INTEGER NOT NULL, PRIMARY KEY(`messageId`, `senderId`))",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_pending_edits_senderId_receivedAt` ON `pending_edits` (`senderId`, `receivedAt`)",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_pending_edits_receivedAt` ON `pending_edits` (`receivedAt`)",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `edit_seen` (`editId` TEXT NOT NULL, `senderId` TEXT NOT NULL, " +
                        "`seenAt` INTEGER NOT NULL, PRIMARY KEY(`editId`, `senderId`))",
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_edit_seen_seenAt` ON `edit_seen` (`seenAt`)")
            }
        }

    /**
     * v43 → v44: the sticker packs other apps handed Knit (`docs/STICKER_PACKS.md`, ADR 2026-12.xhy9), one row per
     * pack and one per sticker, its bytes beside it. Empty on arrival. The SQL must stay byte-equivalent to what Room
     * generates for `app/schemas/**/44.json`.
     */
    val MIGRATION_43_44 =
        object : Migration(43, 44) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sticker_packs` (`packKey` TEXT NOT NULL, `callerPackage` TEXT NOT NULL, " +
                        "`callerCertSha256` TEXT NOT NULL, `callerLabel` TEXT NOT NULL, `packId` TEXT NOT NULL, " +
                        "`version` INTEGER NOT NULL, `title` TEXT NOT NULL, `publisher` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`packKey`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sticker_pack_items` (`packKey` TEXT NOT NULL, `stickerId` TEXT NOT NULL, " +
                        "`ord` INTEGER NOT NULL, `label` TEXT NOT NULL, `mime` TEXT NOT NULL, `animated` INTEGER NOT NULL, " +
                        "`bytes` BLOB NOT NULL, PRIMARY KEY(`packKey`, `stickerId`))",
                )
            }
        }

    /**
     * v44 → v45 (ADR 2026-12.tpnz): photo albums. `messages` gains the album a picture was sent in: its id, its place and
     * how many it holds. Null on arrival: nothing before this build was sent in one. The SQL must stay byte-equivalent to
     * what Room generates for `app/schemas/**/45.json`.
     */
    val MIGRATION_44_45 =
        object : Migration(44, 45) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `albumId` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `albumIndex` INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `albumCount` INTEGER DEFAULT NULL")
            }
        }

    /**
     * v45 → v46 (ADR 2026-12.ak69): one `peer_nicknames` table, the user's own names for peers. Empty on arrival. The SQL
     * must stay byte-equivalent to what Room generates for `app/schemas/**/46.json`.
     */
    val MIGRATION_45_46 =
        object : Migration(45, 46) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `peer_nicknames` (`nodeId` TEXT NOT NULL, `nickname` TEXT NOT NULL, " +
                        "`setAt` INTEGER NOT NULL, PRIMARY KEY(`nodeId`))",
                )
            }
        }

    /**
     * v46 → v47 (ADR 2026-12.zffz): one `peer_local_photos` table, the user's own photos for peers. Empty on arrival. The
     * SQL must stay byte-equivalent to what Room generates for `app/schemas/**/47.json`.
     */
    val MIGRATION_46_47 =
        object : Migration(46, 47) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `peer_local_photos` (`nodeId` TEXT NOT NULL, `hash` TEXT NOT NULL, " +
                        "`bytes` BLOB NOT NULL, `setAt` INTEGER NOT NULL, PRIMARY KEY(`nodeId`))",
                )
            }
        }

    /**
     * v47 → v48 (ADR 2026-12.p57z, the session-set contract §10 "The schema"): the session set's four tables, empty, and
     * the epoch-key fingerprint as part of each receive row's key (§4, revisions 4 and 34), the empty-blob sentinel on
     * every existing row, which matches any key as today's root-keyed lookup does. No peer enters the set here: §10's
     * entry is a runtime step that commits with the event that makes §1 hold (revision 24), and stamps the fingerprint
     * of the one row it can name. Two more from "re-sends travel": `messages.frameSentAt` (revision 81), taken from each
     * row's `sentAt`, the empty `deleted_dms` (revision 80), and the empty `resent_copies` (revisions 86 and 87) and
     * `resend_waits` (revision 91) and `resend_passes` (revision 95), the empty `blocked_frames` (revision 180) and the empty
     * `held_receipts` (revision 177). The SQL
     * must stay byte-equivalent to what Room generates for `app/schemas/**/48.json`.
     */
    val MIGRATION_47_48 =
        object : Migration(47, 48) {
            override suspend fun migrate(connection: SQLiteConnection) {
                SESSION_SET_TABLES.forEach(connection::execSQL)
                // The fingerprint joins each key (revision 34), so both tables are rebuilt: SQLite can't change a
                // primary key in place. Every row keeps its bytes and takes the "any key" sentinel X''.
                rebuild(
                    connection,
                    table = "ratchet_recv_epochs",
                    columns = "`peerId`, `epoch`, `rootTag`, `chainKey`, `next`, `lastUsedAt`",
                    create =
                        "CREATE TABLE IF NOT EXISTS `ratchet_recv_epochs_v48` (`peerId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, " +
                            "`rootTag` INTEGER NOT NULL, `chainKey` BLOB NOT NULL, `next` INTEGER NOT NULL, " +
                            "`lastUsedAt` INTEGER NOT NULL, `ekFingerprint` BLOB NOT NULL, " +
                            "PRIMARY KEY(`peerId`, `epoch`, `rootTag`, `ekFingerprint`))",
                    index = "CREATE INDEX IF NOT EXISTS `index_ratchet_recv_epochs_lastUsedAt` ON `ratchet_recv_epochs` (`lastUsedAt`)",
                )
                rebuild(
                    connection,
                    table = "ratchet_skipped_keys",
                    columns = "`peerId`, `epoch`, `idx`, `rootTag`, `msgKey`, `createdAt`",
                    create =
                        "CREATE TABLE IF NOT EXISTS `ratchet_skipped_keys_v48` (`peerId` TEXT NOT NULL, `epoch` INTEGER NOT NULL, " +
                            "`idx` INTEGER NOT NULL, `rootTag` INTEGER NOT NULL, `msgKey` BLOB NOT NULL, " +
                            "`createdAt` INTEGER NOT NULL, `ekFingerprint` BLOB NOT NULL, " +
                            "PRIMARY KEY(`peerId`, `epoch`, `idx`, `rootTag`, `ekFingerprint`))",
                    index = "CREATE INDEX IF NOT EXISTS `index_ratchet_skipped_keys_createdAt` ON `ratchet_skipped_keys` (`createdAt`)",
                )
                // The latest copy's frame stamp (revision 81): a row written before it had one copy, its own.
                connection.execSQL("ALTER TABLE `messages` ADD COLUMN `frameSentAt` INTEGER DEFAULT NULL")
                connection.execSQL("UPDATE `messages` SET `frameSentAt` = `sentAt`")
                // The deleted record (revision 80), empty: no delete before it was kept.
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `deleted_dms` (`peerId` TEXT NOT NULL, `messageId` TEXT NOT NULL, " +
                        "`deletedAt` INTEGER NOT NULL, PRIMARY KEY(`peerId`, `messageId`))",
                )
                // The quota hold's ledger (revisions 86 and 87), empty: no copy before it was counted.
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `resent_copies` (`tag` TEXT NOT NULL, `stampedAt` INTEGER NOT NULL, PRIMARY KEY(`tag`))",
                )
                // The hold's waits (revision 91), empty: nothing was held before.
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `resend_waits` (`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`peerId` TEXT NOT NULL, `kind` INTEGER NOT NULL, `ids` TEXT NOT NULL, `heldAt` INTEGER NOT NULL)",
                )
                // The hold's pending second passes (revision 95), empty: none was kept before.
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `resend_passes` (`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`peerId` TEXT NOT NULL, `dueAt` INTEGER NOT NULL, `ids` TEXT NOT NULL, `unsealed` TEXT NOT NULL)",
                )
                // The spool plane's copy count and its refund floor (§11, revisions 112 to 120), empty: nothing was counted.
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `spool_copies` (`spoolKey` TEXT NOT NULL, `countKey` TEXT NOT NULL, " +
                        "`peerId` TEXT NOT NULL, `places` TEXT NOT NULL, `taken` TEXT NOT NULL, `pushes` INTEGER NOT NULL, " +
                        "`bonus` TEXT, `expiresAt` INTEGER NOT NULL, PRIMARY KEY(`spoolKey`, `countKey`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `spool_copy_refunds` (`peerId` TEXT NOT NULL, `refundedAt` INTEGER NOT NULL, " +
                        "`owedTag` INTEGER, PRIMARY KEY(`peerId`))",
                )
                // The roster tier's tie key (revision 119), empty: drawn at first use.
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `spool_roster_key` (`id` INTEGER NOT NULL, `key` BLOB NOT NULL, PRIMARY KEY(`id`))",
                )
                // `blocked_frames` (revision 180), empty: nothing was recorded before it.
                BLOCK_RECORD_TABLE.forEach(connection::execSQL)
                // The held ✓✓ (revision 177), empty on arrival.
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `held_receipts` (`peerId` TEXT NOT NULL, `messageId` TEXT NOT NULL, " +
                        "`firstDelivery` INTEGER NOT NULL, `onFault` INTEGER NOT NULL, `heldAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`peerId`, `messageId`))",
                )
            }
        }

    /**
     * v48 → v49 (#434, ADR 2026-10.dmgw's 2026-12-29 amendment): one empty `held_reseals` table, our newest re-seal of each
     * unacked DM kept for the link. Nothing was held before it. The SQL must stay byte-equivalent to what Room generates
     * for `app/schemas/**/49.json`.
     */
    val MIGRATION_48_49 =
        object : Migration(48, 49) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `held_reseals` (`peerId` TEXT NOT NULL, `messageId` TEXT NOT NULL, " +
                        "`rootTag` INTEGER, `envelopeSentAt` INTEGER NOT NULL, `sealSeq` INTEGER NOT NULL, " +
                        "`heldAt` INTEGER NOT NULL, `lastSentAt` INTEGER, `attempts` INTEGER NOT NULL, `sig` BLOB NOT NULL, " +
                        "`signed` BLOB NOT NULL, PRIMARY KEY(`peerId`, `messageId`))",
                )
            }
        }

    /** Create the `_v48` table, copy [columns] with the sentinel fingerprint, drop the old table, rename, re-index. */
    private fun rebuild(
        connection: SQLiteConnection,
        table: String,
        columns: String,
        create: String,
        index: String,
    ) {
        connection.execSQL(create)
        connection.execSQL("INSERT INTO `${table}_v48` ($columns, `ekFingerprint`) SELECT $columns, X'' FROM `$table`")
        connection.execSQL("DROP TABLE `$table`")
        connection.execSQL("ALTER TABLE `${table}_v48` RENAME TO `$table`")
        connection.execSQL(index)
    }

    /** v48's `blocked_frames` (the session-set contract §4, revision 180): its table and its eviction index. */
    private val BLOCK_RECORD_TABLE =
        listOf(
            "CREATE TABLE IF NOT EXISTS `blocked_frames` (`peerId` TEXT NOT NULL, `frameId` TEXT NOT NULL, " +
                "`bucket` TEXT NOT NULL, `kind` INTEGER NOT NULL, `seq` INTEGER NOT NULL, PRIMARY KEY(`peerId`, `frameId`))",
            "CREATE INDEX IF NOT EXISTS `index_blocked_frames_bucket_kind_seq` ON `blocked_frames` (`bucket`, `kind`, `seq`)",
        )

    private val SESSION_SET_TABLES =
        listOf(
            "CREATE TABLE IF NOT EXISTS `ratchet_set_peers` (`peerId` TEXT NOT NULL, `enteredAt` INTEGER NOT NULL, " +
                "`lossDeclaredAt` INTEGER, `declared` BLOB, `declaredSentAt` INTEGER, `stateLost` INTEGER NOT NULL, " +
                "`owedDeclaration` TEXT, `resealAt` INTEGER, `resealDeferred` INTEGER NOT NULL, `retryAt` INTEGER, " +
                "`undecryptable` TEXT NOT NULL, `lockRefusals` TEXT NOT NULL, `lockRefusedIds` TEXT NOT NULL, " +
                "`lockResealedIds` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `resealGeneration` INTEGER NOT NULL, " +
                "`openSeq` INTEGER, `pendingRefund` INTEGER NOT NULL DEFAULT 0, `pendingRefundTag` INTEGER, " +
                "`pendingRefundAt` INTEGER, " +
                "`reAnswersOwed` TEXT NOT NULL DEFAULT '[]', `stampLast` INTEGER, `stampLastClock` INTEGER, " +
                "`declFrameSession` BLOB, `declFrameId` TEXT, " +
                "PRIMARY KEY(`peerId`))",
            "CREATE TABLE IF NOT EXISTS `ratchet_set_sessions` (`peerId` TEXT NOT NULL, `sessionId` BLOB NOT NULL, " +
                "`position` INTEGER NOT NULL, `alias` BLOB, `kind` TEXT NOT NULL, `ours` INTEGER NOT NULL, `state` TEXT NOT NULL, " +
                "`flagged` INTEGER NOT NULL, `initAt` INTEGER, `arrivedAt` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, " +
                "`lastActivityAt` INTEGER NOT NULL, `agingSince` INTEGER, `prekeySpk` INTEGER, `prekeyKem` INTEGER, " +
                "`rootTag` INTEGER, `migrated` INTEGER NOT NULL, `expiresAt` INTEGER, `lastPeerSentAt` INTEGER, " +
                "`heardLoss` INTEGER NOT NULL, `lastOpenSeq` INTEGER, `root` BLOB NOT NULL, `confirmed` INTEGER NOT NULL, " +
                "`initEphPub` BLOB, `initPkid` INTEGER NOT NULL, `initKpkid` INTEGER, `initKct` BLOB, `peerInitEphPub` BLOB, " +
                "`peerBasePub` BLOB, `peerBaseEpoch` INTEGER NOT NULL, `sendEpoch` INTEGER NOT NULL, `sendEpochPub` BLOB, " +
                "`sendChainKey` BLOB, " +
                "`sendCount` INTEGER NOT NULL, `sendEpochStartedAt` INTEGER NOT NULL, `sendEpochBaseEpoch` INTEGER NOT NULL, " +
                "`sendEpochExport` BLOB, `highestPeAcked` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`peerId`, `sessionId`))",
            "CREATE TABLE IF NOT EXISTS `ratchet_set_dropped` (`peerId` TEXT NOT NULL, `sessionId` BLOB NOT NULL, " +
                "`seq` INTEGER NOT NULL, `reason` TEXT NOT NULL, `droppedAt` INTEGER NOT NULL, `alias` BLOB, " +
                "PRIMARY KEY(`peerId`, `sessionId`))",
            "CREATE TABLE IF NOT EXISTS `ratchet_set_local_epochs` (`peerId` TEXT NOT NULL, `sessionId` BLOB NOT NULL, " +
                "`epoch` INTEGER NOT NULL, `priv` BLOB NOT NULL, `pub` BLOB NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "`mintSeq` INTEGER NOT NULL, `supersededAt` INTEGER, PRIMARY KEY(`peerId`, `sessionId`, `epoch`))",
            "CREATE TABLE IF NOT EXISTS `ratchet_set_restored` (`peerId` TEXT NOT NULL, `restoredAt` INTEGER NOT NULL, " +
                "`answered` BLOB, `lostKey` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`peerId`))",
        )

    /** All migrations, applied by Room in order. */
    val ALL: Array<Migration> =
        arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29,
            MIGRATION_29_30,
            MIGRATION_30_31,
            MIGRATION_31_32,
            MIGRATION_32_33,
            MIGRATION_33_34,
            MIGRATION_34_35,
            MIGRATION_35_36,
            MIGRATION_36_37,
            MIGRATION_37_38,
            MIGRATION_38_39,
            MIGRATION_39_40,
            MIGRATION_40_41,
            MIGRATION_41_42,
            MIGRATION_42_43,
            MIGRATION_43_44,
            MIGRATION_44_45,
            MIGRATION_45_46,
            MIGRATION_46_47,
            MIGRATION_47_48,
            MIGRATION_48_49,
        )
}
