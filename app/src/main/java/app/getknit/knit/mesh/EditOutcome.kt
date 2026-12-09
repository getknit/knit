package app.getknit.knit.mesh

/** What [MeshController.editMessage] did with an edit of our own message (ADR 2026-12.awwd). */
enum class EditOutcome {
    /** The row shows the new words and the edit frame went out (or waits on the paths that re-send an unacked edit). */
    Sent,

    /** The message had not left this phone yet, so its words were rewritten in place: no edit, no mark, no frame. */
    Rewritten,

    /** Not an edit this message takes: not ours, not words, past the window or the count, or the words were refused. */
    Refused,

    /** The new words are the ones it already shows: nothing to do. */
    Unchanged,
}
