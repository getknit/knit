package app.getknit.knit.data.message

import app.getknit.knit.data.RoomDbTest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The edit writes of [MessageDao] over the real SQL (ADR 2026-12.awwd): [MessageDao.applyEdit]'s guard is
 * [EditRules.wins]'s order exactly and the author's alone, an edit takes the stored translation with it and reaches
 * the search index, and our own edits are numbered without gaps.
 */
class MessageEditDaoTest : RoomDbTest() {
    private val dao get() = db.messageDao()

    private fun row(
        id: String = "m1",
        senderId: String = "peer",
        conversationId: String = "peer",
        body: String = "see you at five",
    ) = MessageEntity(id = id, senderId = senderId, conversationId = conversationId, body = body, sentAt = 1_000)

    private suspend fun edit(
        seq: Int,
        sentAt: Long,
        editId: String,
        body: String,
        senderId: String = "peer",
        moderation: Int = MessageEntity.MODERATION_NONE,
    ): Int =
        dao.applyEdit(
            id = "m1",
            senderId = senderId,
            body = body,
            styles = null,
            mentions = "[]",
            bodyLang = null,
            authorReads = null,
            moderation = moderation,
            editSeq = seq,
            editSentAt = sentAt,
            editedAt = sentAt,
            editId = editId,
        )

    @Test
    fun theSqlGuardKeepsTheSameEditAsEditRulesWinsWhateverTheOrder() =
        runTest {
            val edits =
                listOf(
                    Triple(1, 5_000L, "b"),
                    Triple(2, 4_000L, "a"),
                    Triple(2, 4_000L, "c"),
                    Triple(2, 3_999L, "z"),
                )
            // Every order of the four lands on the one EditRules names: (2, 4000, "c").
            for (order in listOf(edits, edits.reversed(), listOf(edits[2], edits[0], edits[3], edits[1]))) {
                dao.deleteById("m1")
                dao.upsert(row())
                for ((seq, at, id) in order) edit(seq, at, id, body = "edit $id")
                val kept = checkNotNull(dao.findById("m1"))
                assertEquals("order $order", "c", kept.editId)
                assertEquals("edit c", kept.body)
                assertEquals(2, kept.editSeq)
                assertEquals(4_000L, kept.editSentAt)
            }
        }

    @Test
    fun aRedeliveredEditChangesNothingAndSomebodyElsesChangesNoRow() =
        runTest {
            dao.upsert(row())
            assertEquals(1, edit(1, 5_000, "e1", "see you at six"))
            assertEquals("the same edit again", 0, edit(1, 5_000, "e1", "see you at six"))
            assertEquals("not the author", 0, edit(9, 9_000, "f1", "forged", senderId = "mallory"))
            assertEquals("see you at six", dao.findById("m1")?.body)
        }

    @Test
    fun anEditTakesTheTranslationOfTheOldWordsAndCarriesItsVerdict() =
        runTest {
            dao.upsert(row())
            dao.setTranslation("m1", "nos vemos a las cinco", "en", "es", flagged = false, guessed = true)
            edit(1, 5_000, "e1", "see you at six", moderation = MessageEntity.MODERATION_TEXT_FLAGGED)
            val kept = checkNotNull(dao.findById("m1"))
            assertNull(kept.translation)
            assertNull(kept.translationFrom)
            assertNull(kept.translationTo)
            assertFalse(kept.translationGuessed)
            assertEquals(MessageEntity.MODERATION_TEXT_FLAGGED, kept.moderation)
        }

    @Test
    fun searchFindsTheNewWordsAndNotTheOld() =
        runTest {
            dao.upsert(row(body = "meet at the bakery"))
            edit(1, 5_000, "e1", "meet at the library")

            suspend fun found(word: String) = dao.searchBodies("$word*", listOf("peer"), emptyList(), hideFlagged = false, limit = 10)
            assertEquals(listOf("m1"), found("library").map { it.id })
            assertTrue(found("bakery").isEmpty())
        }

    @Test
    fun ourOwnEditsAreNumberedOneAfterAnotherAndARacingSecondIsANoOp() =
        runTest {
            dao.upsert(row(senderId = "me", conversationId = "peer"))

            suspend fun own(
                seq: Int,
                id: String,
            ) = dao.applyOwnEdit("m1", "me", "edit $id", null, "[]", null, null, null, seq, 2_000L + seq, id)
            assertEquals(1, own(1, "e1"))
            assertEquals("numbered like the first", 0, own(1, "e1b"))
            assertEquals(1, own(2, "e2"))
            val kept = checkNotNull(dao.findById("m1"))
            assertEquals("e2", kept.editId)
            assertFalse(kept.editAcked)

            assertEquals("an older edit's receipt names no row", 0, dao.markEditAcked("e1", "me"))
            assertEquals(1, dao.markEditAcked("e2", "me"))
            assertTrue(checkNotNull(dao.findOwnByEditId("e2", "me")).editAcked)
        }
}
