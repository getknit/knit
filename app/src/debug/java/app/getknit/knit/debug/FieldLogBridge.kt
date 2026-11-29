package app.getknit.knit.debug

import android.content.Context
import android.content.Intent
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.fieldlog.FIELD_LOG_SHARE_DIR
import app.getknit.knit.fieldlog.FieldLine
import app.getknit.knit.fieldlog.FieldLog
import app.getknit.knit.fieldlog.FieldLogExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.io.File

/**
 * `…debug.FIELDLOG`: the field log (ADR 2026-10.a239, `docs/FIELD_LOG.md`) with no Diagnostics screen, so a trial can read
 * the lines only it keeps (a spool push or pull, a link's try and end, a relay's session) beside logcat.
 *
 * - `state` (the default): the switch, the bytes kept, the line count, the first and last line's time, and the lines per
 *   kind. Reading the lines writes what is queued first, as the minute tick would.
 * - `on` / `off`: Diagnostics' switch ([FieldLog.setEnabled]). Off deletes what was kept, and the salt with it.
 * - `flush`: writes what is queued now instead of at the next minute tick.
 * - `tail [--es kinds spool,link_try] [--el since <epoch ms> | --ei minutes N] [--ei last 50]`: the newest kept lines, oldest
 *   first, each as the journal holds it (wall-clock `t`, per-log pseudonyms), at most [MAX_LINES].
 * - `export`: renders the file Diagnostics shares ([FieldLogExport.render]) into the share's own staging folder, where a
 *   Clear or an off deletes it with the rest. Pull it with
 *   `adb exec-out run-as app.getknit.knit cat cache/fieldlog/bridge-export.log`, then `scripts/fieldlog.py`.
 * - `clear`: Diagnostics' Clear ([FieldLog.clear]).
 */
internal object FieldLogBridge : KoinComponent {
    private const val EXTRA_OP = "op"
    private const val DEFAULT_LINES = 50
    private const val MAX_LINES = 500
    private const val MS_PER_MINUTE = 60_000L
    private const val EXPORT_NAME = "bridge-export.log"
    private const val KIND_OPEN = "\"e\":\""

    suspend fun handle(
        context: Context,
        intent: Intent,
    ): JSONObject {
        val log = get<FieldLog>()
        val settings = get<SettingsStore>()
        return when (val op = intent.getStringExtra(EXTRA_OP) ?: "state") {
            "state" -> {
                state(log, settings, "field log")
            }

            "on", "off" -> {
                log.setEnabled(op == "on", settings::setFieldLogEnabled)
                state(log, settings, "field log $op")
            }

            "flush" -> {
                log.flush()
                state(log, settings, "flushed")
            }

            "tail" -> {
                tail(log, intent)
            }

            "export" -> {
                export(context)
            }

            "clear" -> {
                log.clear()
                state(log, settings, "cleared")
            }

            else -> {
                reply("error", "unknown op: $op (state|on|off|flush|tail|export|clear)")
            }
        }
    }

    private suspend fun state(
        log: FieldLog,
        settings: SettingsStore,
        message: String,
    ): JSONObject {
        val lines = log.lines()
        val kinds = JSONObject()
        lines
            .groupingBy { kindOf(it) ?: "?" }
            .eachCount()
            .toSortedMap()
            .forEach { (kind, n) -> kinds.put(kind, n) }
        return reply("ok", message)
            .put("enabled", settings.fieldLogEnabled.first())
            .put("bytes", log.size())
            .put("lines", lines.size)
            .put("firstAt", lines.firstNotNullOfOrNull(FieldLine::timeOf) ?: JSONObject.NULL)
            .put("lastAt", lines.asReversed().firstNotNullOfOrNull(FieldLine::timeOf) ?: JSONObject.NULL)
            .put("kinds", kinds)
    }

    private suspend fun tail(
        log: FieldLog,
        intent: Intent,
    ): JSONObject {
        val kinds =
            intent
                .getStringExtra("kinds")
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
        val since =
            when {
                intent.hasExtra("since") -> intent.getLongExtra("since", 0L)
                intent.hasExtra("minutes") -> System.currentTimeMillis() - intent.getIntExtra("minutes", 0) * MS_PER_MINUTE
                else -> null
            }
        val last = intent.getIntExtra("last", DEFAULT_LINES).coerceIn(1, MAX_LINES)
        val matched =
            log.lines().filter { line ->
                (kinds == null || kindOf(line) in kinds) && (since == null || (FieldLine.timeOf(line) ?: 0L) >= since)
            }
        val out = JSONArray()
        matched.takeLast(last).forEach { line ->
            out.put(
                try {
                    JSONObject(line)
                } catch (_: JSONException) {
                    line
                },
            )
        }
        return reply("ok", "${out.length()} of ${matched.size}")
            .put("matched", matched.size)
            .put("returned", out.length())
            .put("since", since ?: JSONObject.NULL)
            .put("lines", out)
    }

    // The share's own staging folder (`FieldLog.staged`), so a Clear or the switch going off deletes this copy too.
    private suspend fun export(context: Context): JSONObject {
        val doc = get<FieldLogExport>().render()
        val file =
            withContext(Dispatchers.IO) {
                File(File(context.cacheDir, FIELD_LOG_SHARE_DIR).apply { mkdirs() }, EXPORT_NAME).apply { writeText(doc.text) }
            }
        return reply("ok", "exported")
            .put("path", file.absolutePath)
            .put("pull", "adb exec-out run-as ${context.packageName} cat cache/$FIELD_LOG_SHARE_DIR/$EXPORT_NAME")
            .put("events", doc.events)
            .put("withheld", doc.dropped)
            .put("bytes", file.length())
    }

    // A journal line's kind: the `e` that [FieldLine.render] writes second, after `t`.
    private fun kindOf(line: String): String? {
        val start = line.indexOf(KIND_OPEN).takeIf { it >= 0 }?.plus(KIND_OPEN.length) ?: return null
        val end = line.indexOf('"', start).takeIf { it > start } ?: return null
        return line.substring(start, end)
    }

    private fun reply(
        status: String,
        message: String,
    ): JSONObject = JSONObject().put("status", status).put("message", message)
}
