package app.getknit.knit.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import app.getknit.knit.data.draft.Draft
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.StyleSpans
import app.getknit.knit.translate.TranslateLang

/*
 * What the composer's words are for, saved beside them. [rememberComposerState] keeps the field's words across a
 * rotation, a dark-mode, language or font-size change, a screen opened over the chat and process death; the reply they
 * answer, the sent message they edit and the mentions they bind must come back with them. An edit that came back as
 * bare words was the worst of it: the field reported them as the draft, saved over the draft the edit had put aside, and
 * Send posted them as a new message. Everything here is saved as strings, booleans and packed style ranges in lists,
 * which a Bundle takes.
 */

/**
 * What the draft's translation left on the composer (ADR 2026-10.t2h6's amendment): the words Undo puts back with their
 * formatting, and the languages the line above the field names and a send declares. An edit puts it aside with the
 * draft, so the edit neither shows, undoes into nor declares the draft's translation.
 */
internal data class DraftTranslationMark(
    val original: String? = null,
    val originalSpans: List<StyleSpan> = emptyList(),
    val from: TranslateLang? = null,
    val to: TranslateLang? = null,
    val guessed: Boolean = false,
) {
    companion object {
        val NONE = DraftTranslationMark()
    }
}

/**
 * A message of ours whose words the composer holds for editing (ADR 2026-12.awwd), and what the composer held before
 * the edit began, put back when it ends — saved or cancelled — so an edit never costs the draft.
 */
internal data class EditingMessage(
    val messageId: String,
    // The words being replaced, for the banner.
    val original: String,
    val stashText: String,
    val stashSpans: List<StyleSpan>,
    val stashMentions: List<Mention>,
    val stashReply: ReplyRef?,
    val stashTranslation: DraftTranslationMark = DraftTranslationMark.NONE,
)

/**
 * The reply and the edit the composer is in the middle of, saved across the field's recreation by [Saver]. Read through
 * [holdsDraft] before anything treats the field's words as the draft or as typing.
 */
@Stable
internal class ComposerSession(
    replyingTo: ReplyRef? = null,
    editing: EditingMessage? = null,
) {
    /** The message being replied to, drawn as a quote above the field until the reply is sent or cancelled. */
    var replyingTo by mutableStateOf(replyingTo)

    /** A sent message of ours whose words the field holds for editing, with the draft it displaced. */
    var editing by mutableStateOf(editing)

    /** Whether the field holds the draft: an edit's words are neither a draft to keep nor typing to announce. */
    val holdsDraft: Boolean get() = editing == null

    /**
     * Puts [row]'s words, formatting and mentions in [field] for editing, and the draft, its mentions, its reply and its
     * [translation] aside. A second Edit while one runs starts over from the draft the first displaced.
     */
    fun startEdit(
        row: ChatRow,
        field: TextFieldState,
        mentions: MutableList<Mention>,
        translation: DraftTranslationMark,
    ) {
        val held = editing
        editing =
            EditingMessage(
                messageId = row.id,
                original = row.body,
                stashText = held?.stashText ?: field.text.toString(),
                stashSpans = held?.stashSpans ?: field.bodySpans(),
                stashMentions = held?.stashMentions ?: mentions.toList(),
                stashReply = held?.stashReply ?: replyingTo,
                stashTranslation = held?.stashTranslation ?: translation,
            )
        replyingTo = null
        field.setTextAndBodySpans(row.body, row.styles)
        mentions.clear()
        mentions.addAll(row.mentions)
    }

    /**
     * Ends the edit, saved or cancelled: [field] and [mentions] get back the draft and mentions it held before, and the
     * reply comes back. Returns the edit ended, whose [EditingMessage.stashTranslation] the caller puts back, or null
     * when none was running.
     */
    fun endEdit(
        field: TextFieldState,
        mentions: MutableList<Mention>,
    ): EditingMessage? {
        val held = editing ?: return null
        field.setTextAndBodySpans(held.stashText, held.stashSpans)
        mentions.clear()
        mentions.addAll(held.stashMentions)
        replyingTo = held.stashReply
        editing = null
        return held
    }

    /**
     * Puts the [stored] draft back in [field], as the chat opens, where the field holds the draft and is empty. Never
     * into an edit restored after process death: that field is the edit's, emptied or not, and Save would make the draft
     * the sent message's words. The edit hands the draft back itself as it ends, from its stash.
     */
    fun putBackStoredDraft(
        field: TextFieldState,
        stored: Draft,
    ) {
        if (holdsDraft && stored.text.isNotEmpty() && field.text.isEmpty()) field.setTextAndBodySpans(stored.text, stored.spans)
    }

    /**
     * The draft was sent: [field], [mentions] and the reply are cleared. During an edit, begun while that send was still
     * on its way, the draft is in the edit's stash, not the field: the stash is cleared and the edit's words stay, so
     * ending the edit cannot put back words already sent.
     */
    fun onDraftSent(
        field: TextFieldState,
        mentions: MutableList<Mention>,
    ) {
        val held = editing
        if (held != null) {
            editing =
                held.copy(
                    stashText = "",
                    stashSpans = emptyList(),
                    stashMentions = emptyList(),
                    stashReply = null,
                    stashTranslation = DraftTranslationMark.NONE,
                )
            return
        }
        field.clearText()
        mentions.clear()
        replyingTo = null
    }

    companion object {
        val Saver: Saver<ComposerSession, Any> =
            Saver(
                save = { listOf(it.replyingTo?.let(::packReply), it.editing?.let(::packEdit)) },
                restore = { saved ->
                    val (reply, edit) = saved as List<*>
                    ComposerSession(unpackReply(reply), edit?.let(::unpackEdit))
                },
            )
    }
}

/** The composer's [ComposerSession], saved with the field ([rememberComposerState]). */
@Composable
internal fun rememberComposerSession(): ComposerSession = rememberSaveable(saver = ComposerSession.Saver) { ComposerSession() }

/**
 * The mentions the person picked for the field's words, saved with them: the send, or an edit's save, binds only these,
 * so a rotation that dropped them would send the words with no mention behind their "@name".
 */
@Composable
internal fun rememberComposerMentions(): SnapshotStateList<Mention> = rememberSaveable(saver = MentionListSaver) { mutableStateListOf() }

internal object MentionListSaver : Saver<SnapshotStateList<Mention>, Any> {
    override fun SaverScope.save(value: SnapshotStateList<Mention>): Any = packMentions(value)

    override fun restore(value: Any): SnapshotStateList<Mention> = mutableStateListOf<Mention>().apply { addAll(unpackMentions(value)) }
}

private fun packMentions(mentions: List<Mention>): List<String> = mentions.flatMap { listOf(it.nodeId, it.name) }

private fun unpackMentions(packed: Any?): List<Mention> =
    (packed as List<*>).chunked(2) { (nodeId, name) -> Mention(nodeId = nodeId as String, name = name as String) }

private fun packReply(reply: ReplyRef): List<Any> =
    listOf(reply.messageId, reply.authorId, reply.author, reply.snippet, reply.hasAttachment)

// Each packed value is read back in the order it was packed, one field after the next.
private fun unpackReply(packed: Any?): ReplyRef? {
    val fields = (packed as? List<*> ?: return null).iterator()
    return ReplyRef(
        messageId = fields.next() as String,
        authorId = fields.next() as String,
        author = fields.next() as String,
        snippet = fields.next() as String,
        hasAttachment = fields.next() as Boolean,
    )
}

private fun packEdit(edit: EditingMessage): List<Any?> =
    listOf(
        edit.messageId,
        edit.original,
        edit.stashText,
        StyleSpans.pack(edit.stashSpans),
        packMentions(edit.stashMentions),
        edit.stashReply?.let(::packReply),
        packMark(edit.stashTranslation),
    )

private fun unpackEdit(packed: Any): EditingMessage {
    val fields = (packed as List<*>).iterator()
    return EditingMessage(
        messageId = fields.next() as String,
        original = fields.next() as String,
        stashText = fields.next() as String,
        stashSpans = StyleSpans.unpack(fields.next() as ByteArray?),
        stashMentions = unpackMentions(fields.next()),
        stashReply = unpackReply(fields.next()),
        stashTranslation = unpackMark(fields.next()),
    )
}

private fun packMark(mark: DraftTranslationMark): List<Any?> =
    listOf(mark.original, StyleSpans.pack(mark.originalSpans), mark.from?.code, mark.to?.code, mark.guessed)

private fun unpackMark(packed: Any?): DraftTranslationMark {
    val fields = (packed as List<*>).iterator()
    return DraftTranslationMark(
        original = fields.next() as String?,
        originalSpans = StyleSpans.unpack(fields.next() as ByteArray?),
        from = (fields.next() as String?)?.let(::TranslateLang),
        to = (fields.next() as String?)?.let(::TranslateLang),
        guessed = fields.next() as Boolean,
    )
}
