package app.getknit.knit.ui.chat

import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.draft.Draft
import app.getknit.knit.mesh.protocol.BodyStyle
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.translate.TranslateLang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The composer's reply, edit and mentions as they are saved and put back (ADR 2026-12.awwd), and the two moments the
 * field's words change hands without the person: a stored draft put back as the chat opens, and a send landing.
 */
@RunWith(AndroidJUnit4::class)
class ComposerSessionTest {
    private val bold = listOf(StyleSpan(0, 4, BodyStyle.BOLD))
    private val bob = Mention(nodeId = "bob", name = "Bob")
    private val reply = ReplyRef(messageId = "m0", authorId = "bob", author = "Bob", snippet = "lunch?", hasAttachment = true)

    private val sentRow =
        ChatRow(
            id = "m1",
            body = "see you at five, @Ada",
            mine = true,
            senderName = "You",
            senderNodeId = "me",
            avatarHash = null,
            sentAt = 1_700_000_000_000L,
            received = true,
            editable = true,
            styles = listOf(StyleSpan(0, 3, BodyStyle.ITALIC)),
            mentions = listOf(Mention(nodeId = "ada", name = "Ada")),
        )

    /**
     * Through the platform's own path for saved state: each value goes into an ArrayList in a Bundle, as Compose's
     * registry writes it, and the Bundle through a Parcel, as the system keeps it across process death. A value the
     * Parcel cannot write throws here, and one it reads back as another type fails the restore's casts.
     */
    private fun <T : Any> roundTrip(
        saver: Saver<T, Any>,
        value: T,
    ): T {
        val saved = with(saver) { SaverScope { true }.save(value) }
        val bundle = Bundle()
        @Suppress("UNCHECKED_CAST") // what SaveableStateRegistry's toBundle does with each key's values
        bundle.putParcelableArrayList("composer", arrayListOf(saved) as ArrayList<Parcelable?>)
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(bundle)
            parcel.setDataPosition(0)
            val back = checkNotNull(parcel.readBundle(javaClass.classLoader))

            // Read untyped: the list holds plain values (lists, strings, booleans, bytes), not Parcelables.
            @Suppress("DEPRECATION")
            val restored = (back.get("composer") as ArrayList<*>).single()
            return checkNotNull(saver.restore(checkNotNull(restored)))
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun anEditAndItsStashComeBackWholeThroughABundleAndAParcel() {
        val mark = DraftTranslationMark("medio borrador", bold, TranslateLang("es"), TranslateLang.EN, guessed = true)
        val edit =
            EditingMessage(
                messageId = "m1",
                original = "see you at five",
                stashText = "half a draft for @Bob",
                stashSpans = bold,
                stashMentions = listOf(bob, Mention(nodeId = "ada", name = "Ada (Lovelace)")),
                stashReply = reply,
                stashTranslation = mark,
            )

        val back = roundTrip(ComposerSession.Saver, ComposerSession(replyingTo = null, editing = edit))

        assertEquals(edit, back.editing)
        assertNull(back.replyingTo)
    }

    @Test
    fun aReplyAndAnEditWithNothingStashedComeBackToo() {
        val bare = EditingMessage("m1", "see you at five", "", emptyList(), emptyList(), null)

        assertEquals(reply, roundTrip(ComposerSession.Saver, ComposerSession(replyingTo = reply)).replyingTo)
        assertEquals(bare, roundTrip(ComposerSession.Saver, ComposerSession(editing = bare)).editing)
        val none = roundTrip(ComposerSession.Saver, ComposerSession())
        assertNull(none.replyingTo)
        assertNull(none.editing)
    }

    @Test
    fun theMentionsComeBackInTheirOrder() {
        val mentions: SnapshotStateList<Mention> = mutableStateListOf(bob, Mention(nodeId = "ada", name = "Ada"))

        assertEquals(mentions.toList(), roundTrip(MentionListSaver, mentions).toList())
    }

    @Test
    fun aStoredDraftNeverLandsInAnEditRestoredAfterProcessDeath() {
        // The person emptied the edit's field before the process died: Save would have made the draft the sent
        // message's words. The edit hands the draft back from its stash as it ends.
        val edit = EditingMessage("m1", "see you at five", "half a draft", bold, emptyList(), null)
        val session = ComposerSession(editing = edit)
        val field = TextFieldState("")

        session.putBackStoredDraft(field, Draft("half a draft", bold))

        assertEquals("", field.text.toString())
        session.endEdit(field, mutableListOf())
        assertEquals("half a draft", field.text.toString())
    }

    @Test
    fun aStoredDraftComesBackIntoAnEmptyFieldThatHoldsTheDraft() {
        val field = TextFieldState("")

        ComposerSession().putBackStoredDraft(field, Draft("half a draft", bold))

        assertEquals("half a draft", field.text.toString())
        assertEquals(bold, field.bodySpans())
        // A field already holding words (a share's prefill) keeps them.
        val shared = TextFieldState("shared text")
        ComposerSession().putBackStoredDraft(shared, Draft("half a draft"))
        assertEquals("shared text", shared.text.toString())
    }

    @Test
    fun aSendLandingDuringAnEditClearsTheStashAndLeavesTheEditsWords() {
        // Send, then Edit while the send is still on its way: the sent words are in the stash, not the field. Clearing
        // the field took the edit's words, and Cancel then put the sent words back as a draft to send twice.
        val session = ComposerSession()
        val field = TextFieldState()
        val mentions = mutableListOf<Mention>()
        field.setTextAndBodySpans("on my way, @Bob", bold)
        mentions += bob
        session.replyingTo = reply
        session.startEdit(sentRow, field, mentions, DraftTranslationMark("de camino", emptyList(), TranslateLang("es"), null))

        session.onDraftSent(field, mentions)

        assertEquals(sentRow.body, field.text.toString())
        assertEquals(sentRow.mentions, mentions.toList())
        assertEquals(EditingMessage("m1", sentRow.body, "", emptyList(), emptyList(), null), session.editing)
        val ended = session.endEdit(field, mentions)
        assertEquals("", field.text.toString())
        assertEquals(emptyList<Mention>(), mentions.toList())
        assertNull(session.replyingTo)
        assertEquals(DraftTranslationMark.NONE, ended?.stashTranslation)
    }

    @Test
    fun aSendLandingWithNoEditClearsTheFieldItsMentionsAndTheReply() {
        val session = ComposerSession(replyingTo = reply)
        val field = TextFieldState("on my way, @Bob")
        val mentions = mutableListOf(bob)

        session.onDraftSent(field, mentions)

        assertEquals("", field.text.toString())
        assertEquals(emptyList<Mention>(), mentions.toList())
        assertNull(session.replyingTo)
    }
}
