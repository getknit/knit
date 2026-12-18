@file:Suppress("MatchingDeclarationName") // intentional grab-bag of mention helpers, not one declaration

package app.getknit.knit.ui.chat

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import app.getknit.knit.data.message.MessagePlace
import app.getknit.knit.identity.NameKey
import app.getknit.knit.mesh.protocol.BodyStyle
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.StyleSpan

/** The "@token" the cursor currently sits inside (see [activeMentionQuery]). */
data class MentionQuery(
    val start: Int, // index of the '@'
    val end: Int, // exclusive end == cursor position
    val query: String, // text between '@' and the cursor, e.g. "Joy" for "@Joy|"
)

/**
 * Finds the active mention token for [cursor] in [text], or null if the cursor is not inside one. A
 * token starts at an '@' that is at string start or immediately preceded by whitespace and runs to the
 * cursor; it is broken by any whitespace between the '@' and the cursor. This handles deleting the '@'
 * (no token), multiple '@'s (the nearest before the cursor wins), and '@' mid-word (e.g. an email),
 * which never triggers because the preceding char isn't whitespace.
 */
fun activeMentionQuery(
    text: CharSequence,
    cursor: Int,
): MentionQuery? {
    if (cursor < 0 || cursor > text.length) return null
    var i = cursor - 1
    while (i >= 0) {
        val c = text[i]
        if (c == '@') {
            val prevOk = i == 0 || text[i - 1].isWhitespace()
            if (!prevOk) return null
            return MentionQuery(start = i, end = cursor, query = text.substring(i + 1, cursor))
        }
        if (c.isWhitespace()) return null // token broken before reaching an '@'
        i--
    }
    return null
}

/**
 * Filters mention [candidates] by [query] (the text after '@'). Matching is case-insensitive and
 * whitespace-stripped on both sides, so "@Joy" matches "Joyful Ferret"; a candidate's alias matches too,
 * so "@really" narrows two Alices to the one with that alias (ADR 058) — space-stripped as well, since an
 * alias grown past one token carries spaces and a query never can; the user's nickname for a candidate matches too
 * (ADR 2026-12.ak69); a blank query returns all.
 */
fun filterCandidates(
    candidates: List<MentionCandidate>,
    query: String,
): List<MentionCandidate> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return candidates
    return candidates.filter {
        it.displayName
            .replace(" ", "")
            .lowercase()
            .contains(q) ||
            it.alias
                .replace(" ", "")
                .lowercase()
                .contains(q) ||
            it.nickname
                ?.replace(" ", "")
                ?.lowercase()
                ?.contains(q) == true
    }
}

/** The `@everyone` token's name: ASCII, lowercase, frozen in the sender's body, never localised (ADR 2026-10.6h2g). */
const val EVERYONE_NAME = "everyone"

/** Whether the `@everyone` row answers [query]: a blank one, or one `everyone` starts with (trimmed, case-insensitive). */
fun matchesEveryone(query: String): Boolean {
    val q = query.trim().lowercase()
    return q.isEmpty() || EVERYONE_NAME.startsWith(q)
}

/**
 * What picking `@everyone` mentions: one [Mention] named [EVERYONE_NAME] for each of [members] but [me] and the
 * [blocked], in ascending node id, each id once. Null when nobody is left, so the picker offers no row. Reads
 * the roster only — the picker's other candidates also take senders.
 */
fun everyoneMentions(
    members: Collection<String>,
    me: String?,
    blocked: Set<String>,
): List<Mention>? =
    members
        .filter { it != me && it !in blocked }
        .distinct()
        .sorted()
        .map { Mention(nodeId = it, name = EVERYONE_NAME) }
        .ifEmpty { null }

/** The [pending] mentions whose "@name" is still in [text]: edit a token away and its entries drop with it. */
fun mentionsStillIn(
    text: String,
    pending: List<Mention>,
): List<Mention> = pending.filter { text.contains("@${it.name}") }

/**
 * Returns [body] with each "@<name>" occurrence styled by [spanStyle], at the spans [mentionSpans] finds.
 * Every occurrence of a matched name is highlighted; text without a literal '@' is never styled.
 */
fun highlightMentions(
    body: String,
    mentions: List<Mention>,
    spanStyle: SpanStyle,
): AnnotatedString =
    buildAnnotatedString {
        append(body)
        for (span in mentionSpans(body, mentions)) addStyle(spanStyle, span.start, span.end)
    }

/** The longest received mention name the bubble reads against labels; a stock label is at most 344 units (ADR 2026-11.p6dk). */
const val MAX_VOUCHED_NAME = 512

/** How many distinct ids one row's mentions are judged for by name; the rest draw plain (ADR 2026-11.p6dk). */
const val MAX_VOUCHED_IDS = 16

/** How many of a thread's newest counted rows the name rule runs in: its mention window (ADR 2026-11.p6dk). */
const val MENTION_WINDOW = 200

/** One stored row as the mention window counts it: [mentions] is how many entries it carries. */
data class WindowRow(
    val id: String,
    val senderId: String,
    val sentAt: Long,
    val mentions: Int,
)

/**
 * The edge of a thread's mention window over every one of its stored [rows]: the place of the oldest of its newest [size]
 * counted rows, or null while it holds fewer, when every row is inside. A counted row is one whose sender is neither [me]
 * nor in [blocked] and which carries a mention, so our own rows and plain chatter never push a highlight out, and
 * blocking a flooder brings the honest highlights back. Newest is the display
 * order, [MessagePlace]: `sentAt` as stored (a received one is clamped to five minutes past our clock), then the id.
 * `MessageDao.observeMentionWindowEdge` asks the table the same question.
 */
fun mentionWindowEdge(
    rows: Iterable<WindowRow>,
    me: String?,
    blocked: Set<String> = emptySet(),
    size: Int = MENTION_WINDOW,
): MessagePlace? =
    rows
        .filter { it.senderId != me && it.senderId !in blocked && it.mentions > 0 }
        .map { MessagePlace(it.sentAt, it.id) }
        .sortedDescending()
        .getOrNull(size - 1)

/** Whether a row at [place] is inside the window whose edge is [edge] ([mentionWindowEdge]); null is no edge yet. */
fun inMentionWindow(
    place: MessagePlace,
    edge: MessagePlace?,
): Boolean = edge == null || place >= edge

/**
 * The entries of a received row's [mentions] its bubble may draw as mentions (ADR 2026-11.p6dk); the rest draw as plain
 * text. The sender lists them and writes their names; this reads each name against the reader's own labels. Each entry
 * is judged on its own, by the first rule that applies:
 * 1. our own message ([senderId] is [me]) keeps every entry, since our composer wrote them;
 * 2. so does the MeshCore room ([meshcoreRoom]), whose one entry our receive code binds to us;
 * 3. an `@everyone` entry ([EVERYONE_NAME], exactly) in a group thread is kept when its id is in [roster] or ours, and
 *    dropped otherwise, whatever that id's label; null [roster] means the thread is not a group, and the entry goes on;
 * 4. any other entry is first bounded, so a crafted list or a flood of them cannot make a thread slow to draw: in a row
 *    outside its thread's mention window (not [inWindow], [mentionWindowEdge]) it is dropped; a name longer than
 *    [MAX_VOUCHED_NAME] is dropped; and so is an entry whose id is not among the first [MAX_VOUCHED_IDS] distinct ids to
 *    get this far. Then it is kept when its name, by [NameKey], is one of [mentionTexts] for its id: the reader's label
 *    for that person, or that label grown by more of the id's own alias tokens.
 *
 * Pure. Notifications, "mentions me" and translation's protected spans still read every entry.
 */
fun vouchedMentions(
    mentions: List<Mention>,
    senderId: String,
    me: String?,
    meshcoreRoom: Boolean,
    roster: Collection<String>?,
    inWindow: Boolean,
    mentionTexts: (String) -> List<String>,
): List<Mention> {
    if (mentions.isEmpty() || senderId == me || meshcoreRoom) return mentions
    // Each judged id's accepted keys and each name's key, worked out once: a list may name one person many times.
    val accepted = LinkedHashMap<String, Set<String>>()
    val keys = HashMap<String, String>()

    fun named(m: Mention): Boolean {
        if (!inWindow || m.name.length > MAX_VOUCHED_NAME) return false
        val texts =
            accepted[m.nodeId] ?: run {
                if (accepted.size >= MAX_VOUCHED_IDS) return false
                mentionTexts(m.nodeId).mapTo(HashSet(), NameKey::of).also { accepted[m.nodeId] = it }
            }
        return keys.getOrPut(m.name) { NameKey.of(m.name) } in texts
    }
    return mentions.filter { m ->
        if (m.name == EVERYONE_NAME && roster != null) m.nodeId == me || m.nodeId in roster else named(m)
    }
}

/**
 * Where each "@<name>" of [mentions] sits in [text], sorted by start. Names are matched longest-first (with
 * a per-char mask) so a short name ("@Jay") never grabs the prefix of a longer one ("@Jaylene") and spans
 * never overlap. One rule for the bubble's highlight and the composer's chips, so the two always agree.
 */
fun mentionSpans(
    text: CharSequence,
    mentions: List<Mention>,
): List<TextRange> {
    if (mentions.isEmpty() || text.isEmpty()) return emptyList()
    val taken = BooleanArray(text.length)
    val spans = mutableListOf<TextRange>()
    val tokens =
        mentions
            .map { "@${it.name}" }
            .distinct()
            .sortedByDescending { it.length }
    for (token in tokens) {
        if (token.length == 1) continue // an empty name would match every position
        var from = text.indexOf(token)
        while (from >= 0) {
            val to = from + token.length
            if ((from until to).none { taken[it] }) {
                spans += TextRange(from, to)
                for (k in from until to) taken[k] = true
            }
            from = text.indexOf(token, from + 1)
        }
    }
    return spans.sortedBy { it.start }
}

/** One replacement in the text before an edit: its [start, end) became [text]. */
data class MentionEdit(
    val start: Int,
    val end: Int,
    val text: CharSequence,
)

/**
 * Widens [edits] (offsets in the text before them) so none cuts into one of [chips]: an edit that removes
 * or replaces any part of a chip takes the whole chip — one backspace at "@Walter|" deletes "@Walter" — and
 * an insertion strictly inside one moves to its end. Edits the widening makes touch are merged. Null when
 * every edit already leaves every chip whole or wholly gone, so the caller can keep the edit as it came.
 */
fun keepChipsWhole(
    chips: List<TextRange>,
    edits: List<MentionEdit>,
): List<MentionEdit>? {
    var widened = false
    val moved =
        edits.map { edit ->
            var start = edit.start
            var end = edit.end
            for (chip in chips) {
                if (start == end) {
                    if (chip.start < start && start < chip.end) {
                        start = chip.end
                        end = chip.end
                    }
                } else if (start < chip.end && chip.start < end) {
                    start = minOf(start, chip.start)
                    end = maxOf(end, chip.end)
                }
            }
            if (start != edit.start || end != edit.end) widened = true
            MentionEdit(start, end, edit.text)
        }
    if (!widened) return null
    val merged = mutableListOf<MentionEdit>()
    for (edit in moved.sortedBy { it.start }) {
        val prev = merged.lastOrNull()
        if (prev != null && edit.start <= prev.end) {
            merged[merged.lastIndex] = MentionEdit(prev.start, maxOf(prev.end, edit.end), "${prev.text}${edit.text}")
        } else {
            merged += edit
        }
    }
    return merged
}

/**
 * Moves [selection] out of the inside of any of [chips], keeping its direction. A cursor that stepped in from
 * a chip's edge ([from], the cursor before a selection-only move) crosses to the other edge, so the arrow
 * keys step over a chip; any other cursor goes to the nearer edge (the end on a tie). A range grows to take
 * every chip it cuts, so a cut or a paste over it never leaves half a name behind.
 */
fun snapOutOfChips(
    chips: List<TextRange>,
    selection: TextRange,
    from: TextRange?,
): TextRange {
    fun inside(offset: Int) = chips.firstOrNull { it.start < offset && offset < it.end }
    if (selection.collapsed) {
        val chip = inside(selection.start) ?: return selection
        val edge =
            when {
                from?.collapsed == true && from.start == chip.end -> chip.start
                from?.collapsed == true && from.start == chip.start -> chip.end
                selection.start - chip.start < chip.end - selection.start -> chip.start
                else -> chip.end
            }
        return TextRange(edge)
    }
    val min = inside(selection.min)?.start ?: selection.min
    val max = inside(selection.max)?.end ?: selection.max
    return if (selection.reversed) TextRange(max, min) else TextRange(min, max)
}

/**
 * The composer's mention chips: each autocompleted "@name" ([mentions], read on every edit) is one unit. A
 * backspace, a forward delete or a replacement that reaches into one takes it whole, typing never lands
 * inside it, and the cursor steps over it. The text stays the plain "@name" the send filters its mentions
 * against and the bubble highlights, so nothing about what goes out changes.
 */
class MentionChips(
    private val mentions: () -> List<Mention>,
) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val current = mentions()
        if (current.isEmpty()) return
        val before = mentionSpans(originalText, current)
        if (before.isNotEmpty() && changes.changeCount > 0) {
            val edits =
                (0 until changes.changeCount).map { i ->
                    val was = changes.getOriginalRange(i)
                    val now = changes.getRange(i)
                    MentionEdit(was.min, was.max, asCharSequence().subSequence(now.min, now.max).toString())
                }
            keepChipsWhole(before, edits)?.let { widened ->
                revertAllChanges()
                for ((start, end, text) in widened.asReversed()) replace(start, end, text)
                val last = widened.last()
                val shift = widened.dropLast(1).sumOf { it.text.length - (it.end - it.start) }
                placeCursorBeforeCharAt(last.start + shift + last.text.length)
            }
        }
        // A selection-only move (a tap, an arrow key, a handle drag) is the one whose old cursor says which
        // way it went; after a text change the old offsets no longer line up.
        val from = if (changes.changeCount == 0) originalSelection else null
        val snapped = snapOutOfChips(mentionSpans(asCharSequence(), current), selection, from)
        if (snapped != selection) selection = snapped
    }
}

/** Draws the composer's mention chips ([mentions]) in [style]. Styling only: the text and offsets are untouched. */
class MentionChipStyle(
    private val mentions: () -> List<Mention>,
    private val style: SpanStyle,
) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        for (span in mentionSpans(asCharSequence(), mentions())) addStyle(style, span.start, span.end)
    }
}

/** A URL found in a message body: its display [start]/[end] in the text and the resolved [url] to open. */
data class UrlSpan(
    val start: Int,
    val end: Int,
    val url: String,
)

// http(s):// or a bare www. link, running to the next control character (tab, line break, …), Unicode space or
// line/paragraph separator, format character (the invisible separators U+200B, U+2060, U+FEFF, bidi overrides and
// isolates), letter that draws as blank (the Hangul fillers U+115F, U+1160, U+3164, U+FFA0 and the blank braille
// pattern U+2800) or angle bracket. General categories rather than `\s`, which is ASCII whitespace on the desktop JDK
// the unit tests run on and ICU's `[\t\n\f\r\p{Z}]` on ART, so both end a link at the same characters. The prefix is
// spelled in both ASCII cases rather than under `(?i)`, which on ICU also folds letters such as U+017F (long s) to `s`.
private val URL_PATTERN =
    Regex("""(?:[hH][tT][tT][pP][sS]?://|[wW][wW][wW]\.)[^\p{Cc}\p{Z}\p{Cf}\u115F\u1160\u3164\uFFA0\u2800<>]+""")

/** The printable ASCII range a link's authority must stay in ([readsAsItOpens]). */
private const val FIRST_PRINTABLE = '!'
private const val LAST_PRINTABLE = '~'

/** What ends a URL's authority: the path, the query or the fragment. */
private val AUTHORITY_ENDS = charArrayOf('/', '?', '#')

/** The explicit directional embeddings, overrides and their pop (LRE, RLE, PDF, LRO, RLO). */
private val BIDI_EMBEDDINGS = '\u202A'..'\u202E'

/** The directional isolates and their pop (LRI, RLI, FSI, PDI). */
private val BIDI_ISOLATES = '\u2066'..'\u2069'

/**
 * What ends the paragraph Android lays out, and with it every embedding, override and isolate: a line feed only.
 * StaticLayout splits at it alone, so the bidi algorithm's other paragraph separators are not trusted to.
 */
private const val BIDI_PARAGRAPH_END = '\n'

// Punctuation that commonly trails a URL in prose ("see https://x.com.") and isn't part of the link.
private const val TRAILING_PUNCT = ".,;:!?\"'”’»"

/**
 * Detects http(s) and bare "www." URLs in [text], returning each as a [UrlSpan]. Trailing sentence
 * punctuation and unbalanced closing brackets (e.g. the ')' in "(https://x.com)") are excluded from
 * the span; a "www." link is resolved to an absolute "https://" [UrlSpan.url] for opening while the
 * displayed range stays as written. Pure: no Android dependencies, so it is JVM-unit-testable.
 *
 * The text is a peer's, so a link's drawn words must name the place a tap opens (GitLab #385). A link ends at any
 * Unicode space, invisible separator or blank-drawing letter. A link stays plain text when its authority (between
 * the scheme and the first `/`, `?` or `#`) holds `@`, `\` or anything outside printable ASCII, or when an explicit
 * directional embedding, override or isolate appears earlier in its paragraph, where it can change how the link is
 * drawn. The cost is that a link with user-info or an internationalised host is not tappable (nor previewed, since
 * `LinkPreviewPolicy.firstEligible` picks from these spans). Every surface that links a peer's words reads this
 * function, never a pattern of its own.
 */
fun findUrls(text: String): List<UrlSpan> {
    val spans = mutableListOf<UrlSpan>()
    val directional = DirectionalScan(text)
    for (match in URL_PATTERN.findAll(text)) {
        val start = match.range.first
        val end = trimTrailing(text, start, match.range.last + 1)
        val raw = text.substring(start, end)
        val schemeLen =
            when {
                raw.startsWith("https://", ignoreCase = true) -> "https://".length
                raw.startsWith("http://", ignoreCase = true) -> "http://".length
                else -> "www.".length
            }
        if (raw.length <= schemeLen) continue // only the scheme/prefix survived trimming
        val url = if (raw.startsWith("www.", ignoreCase = true)) "https://$raw" else raw
        if (!directional.openedBefore(start) && readsAsItOpens(url)) spans += UrlSpan(start, end, url)
    }
    return spans
}

/**
 * Whether an explicit directional embedding, override or isolate (or a pop of one) appears earlier in a position's
 * paragraph of [text]. Any of them counts, closed or not: a reader trusts the drawn order, and an honest message has
 * no reason to carry one. Asked at rising positions, so the whole of [text] is read once.
 */
private class DirectionalScan(
    private val text: String,
) {
    private var cursor = 0
    private var opened = false

    fun openedBefore(index: Int): Boolean {
        while (cursor < index) {
            val c = text[cursor++]
            if (c == BIDI_PARAGRAPH_END) {
                opened = false
            } else if (c in BIDI_EMBEDDINGS || c in BIDI_ISOLATES) {
                opened = true
            }
        }
        return opened
    }
}

/**
 * Whether the host a reader takes in from [url] is the one a browser opens: its authority holds no `@` (what comes
 * before it is user-info, not the host), no `\` (a path separator to a browser) and nothing outside printable ASCII
 * (a lookalike or right-to-left letter).
 */
private fun readsAsItOpens(url: String): Boolean {
    val rest = url.substringAfter("://")
    val authority = rest.substring(0, rest.indexOfAny(AUTHORITY_ENDS).takeIf { it >= 0 } ?: rest.length)
    return authority.none { it == '@' || it == '\\' || it !in FIRST_PRINTABLE..LAST_PRINTABLE }
}

/** Shrinks [end] past trailing punctuation and unbalanced closing brackets, never below [start]. */
private fun trimTrailing(
    text: String,
    start: Int,
    end: Int,
): Int {
    var e = end
    while (e > start) {
        val c = text[e - 1]
        val shrink =
            when (c) {
                in TRAILING_PUNCT -> {
                    true
                }

                ')', ']', '}' -> {
                    val open =
                        when (c) {
                            ')' -> '('
                            ']' -> '['
                            else -> '{'
                        }
                    val sub = text.substring(start, e)
                    sub.count { it == open } < sub.count { it == c }
                }

                else -> {
                    false
                }
            }
        if (!shrink) break
        e--
    }
    return e
}

/**
 * Builds the chat-bubble text: @-mentions highlighted with [mentionStyle] (see [highlightMentions]), the
 * message's formatting [styles] drawn over them ([bubbleSpanStyle], monospace on [codeBackground]; ADR
 * 2026-10.p95v), and detected URLs (see [findUrls]) turned into links styled with [linkStyle]. A link inside
 * struck words keeps [linkStyle]'s decoration and adds the line through ([linkPieces]). Tapping a link calls
 * [onLinkClick] with the resolved target; when it is null the link opens via the ambient UriHandler.
 */
fun annotateMessageBody(
    body: String,
    mentions: List<Mention>,
    mentionStyle: SpanStyle,
    linkStyle: SpanStyle,
    onLinkClick: ((String) -> Unit)? = null,
    styles: List<StyleSpan> = emptyList(),
    codeBackground: Color = Color.Unspecified,
): AnnotatedString =
    buildAnnotatedString {
        append(highlightMentions(body, mentions, mentionStyle))
        // After the mentions, so a bold span over a mention is bold rather than the mention's semibold.
        for (span in styles) addStyle(bubbleSpanStyle(span.style, codeBackground), span.start, span.end)
        val struck = styles.filter { it.style == BodyStyle.STRIKETHROUGH }
        val plain = TextLinkStyles(style = linkStyle)
        val crossed =
            TextLinkStyles(
                style =
                    linkStyle.copy(
                        textDecoration =
                            linkStyle.textDecoration?.let { TextDecoration.combine(listOf(it, TextDecoration.LineThrough)) }
                                ?: TextDecoration.LineThrough,
                    ),
            )
        for (span in findUrls(body)) {
            val listener = onLinkClick?.let { cb -> LinkInteractionListener { cb(span.url) } }
            for (piece in linkPieces(span.start, span.end, struck)) {
                addLink(LinkAnnotation.Url(span.url, if (piece.struck) crossed else plain, listener), piece.start, piece.end)
            }
        }
    }
