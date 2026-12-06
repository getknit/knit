package app.getknit.knit.mesh

import app.getknit.knit.TextLimits
import app.getknit.knit.data.message.REPLY_SNIPPET_MAX
import app.getknit.knit.ellipsizeToUtf16
import app.getknit.knit.identity.NameKey
import java.text.BreakIterator

/**
 * A quoted reply in the MeshCore room (ADR 2026-11.gsqu's 2026-12-05 amendment): the parent's sender name in a `@[name]`
 * token, then the quoted start of the parent's text on lines that open with `>`, then the reply's own words on the lines
 * after. MeshCore One writes it with its "Reply with Quote" setting on (`@[Name]\n>first 10..\nwords`, `MentionUtilities
 * .buildReplyText`), mc-webui ≥ 2.2.0 on one line with the token (`@[Name] >quoted\nwords`); spaces after the token or the
 * `>` are read either way. Nothing in the form names a post: which one it answers is the sender's claim, read off a name
 * and a quoted start, and [place] puts it on a held post only when exactly one fits. Pure, so the whole rule is pinned on
 * the JVM ([MeshcoreQuotesTest]).
 */
object MeshcoreQuotes {
    /** How many of the room's newest rows a quote is matched against: an older target draws the quote as written. */
    const val PLACE_WINDOW = 200

    /**
     * The fewest grapheme clusters a cut quote must keep to place (security design pass, N1): a shorter start fits too much
     * of one author's words to name a post.
     */
    const val MIN_CUT_GRAPHEMES = 3

    private const val TOKEN_OPEN = "@["
    private const val TOKEN_CLOSE = ']'
    private const val QUOTE_MARK = '>'

    /** The marks a client ends a cut quote with, longest first: mc-webui's `...`, MeshCore One's `..`, and `…`. */
    private val CUT_MARKS = listOf("...", "..", "…")

    /**
     * A quoted reply read off a post: the [name] its token addressed (as written), the [quote] (its lines joined with `\n`,
     * one `>` off each, the cut mark off), whether the sender [cut] it, and the reply's own [words].
     */
    data class Parsed(
        val name: String,
        val quote: String,
        val cut: Boolean,
        val words: String,
    ) {
        /**
         * The token's name as the card stores and draws it (security design pass, B2): a stranger's display text, so
         * cleaned like any received name, and a bidi control can't turn the "(unverified)" mark after it around.
         */
        val shownName: String get() = TextLimits.cleanReceived(name, TextLimits.DISPLAY_NAME)

        /**
         * The quote as a card shows it when it names no held post: cleaned to one line like a received name, "…" after a
         * cut, and no longer than a quote's snippet.
         */
        val shownQuote: String get() {
            val clean = TextLimits.cleanReceived(quote, quote.length)
            return (if (cut) "$clean…" else clean).ellipsizeToUtf16(REPLY_SNIPPET_MAX)
        }
    }

    /** A post a quote may name: its row [id], the [name] it was heard under (null for one of [ours]), and its [text]. */
    data class Candidate(
        val id: String,
        val name: String?,
        val ours: Boolean,
        val text: String,
    )

    /**
     * [body] read as a quoted reply, or null when it is anything else (kept as a plain post). At the very start a token by
     * [MeshcoreMentions]' rule whose name has a [NameKey]; then spaces or tabs and at most one line break; then one or more
     * lines that open with `>`; then a line break and the words. Null too when the quote or the words are empty, or the
     * name or the quote holds nothing [TextLimits.cleanReceived] keeps: a quote-only post stays its text, so no row goes
     * bodiless.
     * Read in one pass with no backtracking.
     */
    fun parse(body: String): Parsed? {
        if (!body.startsWith(TOKEN_OPEN)) return null
        val close = body.indexOf(TOKEN_CLOSE, TOKEN_OPEN.length)
        if (close < 0) return null
        val name = body.substring(TOKEN_OPEN.length, close)
        if (MeshcoreMentions.replyPrefix(name) == null) return null
        var at = skipBlanks(body, close + 1)
        at = skipLineBreak(body, at)?.let { skipBlanks(body, it) } ?: at
        val (lines, wordsAt) = quoteLines(body, at) ?: return null
        val words = body.substring(wordsAt).trim()
        val joined = lines.joinToString("\n").trimEnd()
        val mark = CUT_MARKS.firstOrNull(joined::endsWith)
        val quote = (if (mark != null) joined.dropLast(mark.length) else joined).trimEnd()
        if (words.isEmpty()) return null
        return Parsed(name = name, quote = quote, cut = mark != null, words = words).takeIf {
            it.shownName.isNotEmpty() && TextLimits.cleanReceived(quote, quote.length).isNotEmpty()
        }
    }

    /**
     * The text a quote of [body] is matched against: MeshCore One's own rule, one leading `@[…]` token and the whitespace
     * after it dropped, so a reply's start is its words (a quote of a reply quotes past the name it addressed).
     */
    fun shownText(body: String): String {
        val text = body.trim()
        if (!text.startsWith(TOKEN_OPEN)) return text
        val close = text.indexOf(TOKEN_CLOSE, TOKEN_OPEN.length)
        if (close < 0) return text
        return text.substring(close + 1).trimStart()
    }

    /**
     * The words a card quotes of a room post whose text is [body]: [shownText], so a quote of a reply reads its words, not
     * the name it addressed (as MeshCore One's own preview does), or the whole post when that token is all it holds.
     */
    fun snippetText(body: String): String = shownText(body).ifEmpty { body.trim() }

    /**
     * The id of the one [candidates] post [quote] can name, or null when none or more than one fits (the reactions' rule:
     * a namesake's post makes it ambiguous, never takes it). A post fits when its author is the token's by [NameKey] — a
     * heard post by its [Candidate.name], one of ours only when the reply is [addressedToUs] — and its [shownText] is the
     * quote whole, or, for a cut quote of at least [MIN_CUT_GRAPHEMES], starts with it.
     */
    fun place(
        quote: Parsed,
        candidates: List<Candidate>,
        addressedToUs: Boolean,
    ): String? {
        val key = NameKey.of(quote.name)
        if (key.isEmpty()) return null
        if (quote.cut && graphemes(quote.quote) < MIN_CUT_GRAPHEMES) return null
        val keys = HashMap<String, String>()
        val fits =
            candidates.filter { candidate ->
                val byAuthor =
                    if (candidate.ours) {
                        addressedToUs
                    } else {
                        candidate.name != null && keys.getOrPut(candidate.name) { NameKey.of(candidate.name) } == key
                    }
                byAuthor && shownText(candidate.text).let { if (quote.cut) it.startsWith(quote.quote) else it == quote.quote }
            }
        return fits.singleOrNull()?.id
    }

    /**
     * The lines from [from] on that open with `>`, each with one `>` and the spaces after it off, and where the words start
     * past them; null when none opens there, or the last one ends the post with no words after it.
     */
    private fun quoteLines(
        body: String,
        from: Int,
    ): Pair<List<String>, Int>? {
        var at = from
        val lines = mutableListOf<String>()
        while (at < body.length && body[at] == QUOTE_MARK) {
            val end = body.indexOf('\n', at)
            if (end < 0) return null
            lines += body.substring(at + 1, end).removeSuffix("\r").trimStart(' ', '\t')
            at = end + 1
        }
        return if (lines.isEmpty()) null else lines to at
    }

    private fun skipBlanks(
        s: String,
        from: Int,
    ): Int {
        var at = from
        while (at < s.length && (s[at] == ' ' || s[at] == '\t')) at++
        return at
    }

    /** The index past one line break (`\n` or `\r\n`) at [at], or null when none is there. */
    private fun skipLineBreak(
        s: String,
        at: Int,
    ): Int? =
        when {
            s.startsWith("\r\n", at) -> at + 2
            at < s.length && s[at] == '\n' -> at + 1
            else -> null
        }

    private fun graphemes(s: String): Int {
        val clusters = BreakIterator.getCharacterInstance().apply { setText(s) }
        var count = 0
        while (clusters.next() != BreakIterator.DONE) count++
        return count
    }
}
